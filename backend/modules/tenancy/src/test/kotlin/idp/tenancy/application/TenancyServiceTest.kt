package idp.tenancy.application

import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.crypto.FieldCipher
import idp.sharedkernel.crypto.FieldDecryptionException
import idp.sharedkernel.crypto.adapter.OpenBaoKeyManagementService
import idp.sharedkernel.migration.TenantSchemaFactory
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.persistence.VersionConflictException
import idp.sharedkernel.tenant.Entitlements
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.Limit
import idp.sharedkernel.tenant.Plan
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.tenant.TenantStatus
import idp.sharedkernel.tenant.TenantTransaction
import idp.sharedkernel.testing.MovableClock
import idp.sharedkernel.testing.TestDatabase
import idp.sharedkernel.testing.TestOpenBao
import idp.tenancy.adapters.persistence.Tenants
import idp.tenancy.domain.ForbiddenTenantChange
import idp.tenancy.domain.InvalidApplication
import idp.tenancy.domain.InvalidSubdomain
import idp.tenancy.domain.SubdomainTaken
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.date.shouldBeBetween
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.jooq.exception.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import java.sql.Timestamp
import java.time.Duration
import java.util.UUID

private const val BASE_DOMAIN = "idp.test"
private const val CONTACT = "admin@acme.example"
private const val MASK = "a***@acme.example"
private const val KEK = "hcvault://tenant-key"
private const val IP = "198.51.100.7"
private val OPERATOR = Actor.Operator("alice")
private val GRACE: Duration = Duration.ofDays(30)

private class RecordingAudit : AuditLog {
    val changes = mutableListOf<AuditRecord>()
    var failing = false

    override fun recordChange(record: AuditRecord) {
        check(!failing) { "audit is down" }
        changes += record
    }

    override fun recordDenial(record: AuditRecord) = throw UnsupportedOperationException()
}

private class Platform {
    val database = TestDatabase.migrated()
    val owner = database.owner()
    val sql = JdbcTemplate(owner)
    val audit = RecordingAudit()

    private val name = "contacts-${UUID.randomUUID()}"
    private val root = OpenBaoKeyManagementService(TestOpenBao.address, TestOpenBao.TOKEN)
    private val kekUri = root.createKey(name)

    private val encryptOnly =
        TestOpenBao.tokenWithPolicy(
            "encrypt-$name",
            """
            path "transit/keys/$name" { capabilities = ["read"] }
            path "transit/encrypt/$name" { capabilities = ["update"] }
            """,
        )
    private val decryptOnly =
        TestOpenBao.tokenWithPolicy("decrypt-$name", """path "transit/decrypt/$name" { capabilities = ["update"] }""")

    val clock = MovableClock()
    val opsTransaction = PlatformTransaction(database.pooled("ops_runtime"))
    val ops = service(opsTransaction, encryptOnly)
    val worker = service(PlatformTransaction(database.pooled("worker_runtime")), decryptOnly)

    private fun service(
        transaction: PlatformTransaction,
        token: String,
    ): TenancyService {
        val contacts = FieldCipher.platform(OpenBaoKeyManagementService(TestOpenBao.address, token), kekUri)
        return TenancyService(transaction, audit, OutboxPublisher(), contacts, BASE_DOMAIN, clock, GRACE)
    }

    fun submit(
        subdomain: String = "acme",
        contact: String = CONTACT,
    ): UUID = ops.submit(NewApplication("Acme", subdomain, contact), OPERATOR)

    fun tenantOf(application: UUID): UUID = ops.application(application).shouldNotBeNull().tenantId

    fun approved(subdomain: String = "acme"): UUID {
        val application = submit(subdomain)
        ops.approve(application, OPERATOR)
        return tenantOf(application)
    }

    fun active(): UUID {
        val tenant = approved()
        worker.startProvisioning(tenant)
        worker.recordProvisioningStep(tenant, "keys", KEK)
        worker.activate(tenant)
        return tenant
    }

    fun serviceTenant(): UUID {
        val tenant = tenantOf(ops.bootstrapServiceTenant("Platform", CONTACT, OPERATOR))
        worker.startProvisioning(tenant)
        worker.recordProvisioningStep(tenant, "keys", KEK)
        worker.activate(tenant)
        return tenant
    }

    fun planOf(tenant: UUID): String? = sql.queryForObject("SELECT plan FROM platform.tenants WHERE id = ?", String::class.java, tenant)

    fun statusOf(tenant: UUID) = ops.tenant(tenant).shouldNotBeNull().status

    fun domainsOf(tenant: UUID): List<String?> =
        sql.queryForList("SELECT domain FROM platform.tenant_domains WHERE tenant_id = ?", String::class.java, tenant)

    fun events(tenant: UUID): List<String?> =
        sql.queryForList(
            "SELECT event_type FROM platform.outbox WHERE aggregate_id = ? ORDER BY aggregate_version",
            String::class.java,
            tenant,
        )

    fun actions(): List<String> = audit.changes.map { it.action }

    fun ciphertext(application: UUID): ByteArray? =
        sql.queryForObject("SELECT contact_ciphertext FROM platform.tenant_applications WHERE id = ?", ByteArray::class.java, application)
}

class TenancyServiceTest :
    FunSpec({
        context("the site of a tenant") {
            test("names the tenant and its host") {
                Platform().run {
                    val tenant = approved()

                    worker.site(tenant) shouldBe TenantSite("Acme", "acme.$BASE_DOMAIN")
                }
            }

            test("is null for an unknown tenant") {
                Platform().run {
                    worker.site(UUID.randomUUID()).shouldBeNull()
                }
            }

            test("reads from inside a tenant transaction, whose role cannot see platform") {
                Platform().run {
                    val tenant = approved()
                    TenantSchemaFactory(owner).create(tenant)
                    val transaction = TenantTransaction(database.pooled("worker_runtime"))

                    TenantContext.with(TenantContext(tenant, KEK)) {
                        transaction.execute { worker.site(tenant) }
                    } shouldBe TenantSite("Acme", "acme.$BASE_DOMAIN")
                }
            }
        }

        context("application") {
            test("a submitted application holds a requested tenant") {
                Platform().run {
                    val application = submit()

                    val view = ops.application(application).shouldNotBeNull()
                    view.companyName shouldBe "Acme"
                    view.subdomain shouldBe "acme"
                    view.status shouldBe "SUBMITTED"
                    statusOf(view.tenantId) shouldBe TenantStatus.REQUESTED
                    ops.tenant(view.tenantId).shouldNotBeNull().name shouldBe "Acme"
                    domainsOf(view.tenantId).shouldBeEmpty()
                }
            }

            test("submitting is audited with the operator and the tenant") {
                Platform().run {
                    val tenant = tenantOf(submit())

                    val record = audit.changes.single()
                    record.actor shouldBe OPERATOR
                    record.action shouldBe "tenant.application.submitted"
                    record.target shouldBe AuditTarget.tenant(tenant)
                }
            }

            test("the audit record does not carry the contact") {
                Platform().run {
                    submit()

                    audit.changes
                        .single()
                        .details
                        .toString() shouldNotContain "admin"
                    audit.changes
                        .single()
                        .details
                        .toString() shouldNotContain "acme.example"
                }
            }

            test("a blank company name stores nothing") {
                Platform().run {
                    shouldThrow<InvalidApplication> { ops.submit(NewApplication(" ", "acme", CONTACT), OPERATOR) }

                    sql.queryForObject("SELECT count(*) FROM platform.tenants", Int::class.java) shouldBe 0
                    sql.queryForObject("SELECT count(*) FROM platform.tenant_applications", Int::class.java) shouldBe 0
                }
            }

            test("a reserved subdomain is rejected") {
                Platform().run {
                    shouldThrow<InvalidSubdomain> { submit("ops-sso") }

                    audit.changes.shouldBeEmpty()
                }
            }

            test("the service tenant takes its reserved subdomain, is approved and asks worker to make it the IdP of ops") {
                Platform().run {
                    val application = ops.bootstrapServiceTenant("Platform", CONTACT, OPERATOR)

                    ops.application(application).shouldNotBeNull().subdomain shouldBe "ops-sso"
                    val tenant = tenantOf(application)
                    statusOf(tenant) shouldBe TenantStatus.APPROVED
                    domainsOf(tenant).shouldContainExactly("ops-sso.idp.test")
                    events(tenant).shouldContainExactlyInAnyOrder(TenancyEvents.APPROVED, TenancyEvents.SERVICE_TENANT_BOOTSTRAPPED)
                    sql.queryForObject(
                        "SELECT tenant_id FROM platform.outbox WHERE event_type = ?",
                        UUID::class.java,
                        TenancyEvents.SERVICE_TENANT_BOOTSTRAPPED,
                    ) shouldBe tenant
                    actions().shouldContainExactly("tenant.application.submitted", "tenant.approved")
                }
            }

            test("the service tenant cannot be bootstrapped twice, and the second run leaves nothing behind") {
                Platform().run {
                    ops.bootstrapServiceTenant("Platform", CONTACT, OPERATOR)

                    shouldThrow<SubdomainTaken> { ops.bootstrapServiceTenant("Platform", CONTACT, OPERATOR) }

                    sql.queryForObject("SELECT count(*) FROM platform.tenants", Int::class.java) shouldBe 1
                    sql.queryForObject(
                        "SELECT count(*) FROM platform.outbox WHERE event_type = ?",
                        Int::class.java,
                        TenancyEvents.SERVICE_TENANT_BOOTSTRAPPED,
                    ) shouldBe 1
                }
            }

            test("a failed bootstrap leaves the reserved name free") {
                Platform().run {
                    audit.failing = true
                    shouldThrow<IllegalStateException> { ops.bootstrapServiceTenant("Platform", CONTACT, OPERATOR) }
                    audit.failing = false

                    val tenant = tenantOf(ops.bootstrapServiceTenant("Platform", CONTACT, OPERATOR))

                    statusOf(tenant) shouldBe TenantStatus.APPROVED
                }
            }

            test("a subdomain in an open application is taken") {
                Platform().run {
                    submit("acme")

                    shouldThrow<SubdomainTaken> { submit("acme") }
                }
            }

            test("a subdomain of an approved tenant is taken") {
                Platform().run {
                    approved("acme")

                    shouldThrow<SubdomainTaken> { submit("acme") }
                }
            }
        }

        context("contact") {
            test("is stored encrypted, and worker reads it with the platform key") {
                Platform().run {
                    val application = submit()

                    ciphertext(application).shouldNotBeNull().decodeToString() shouldNotContain CONTACT
                    worker.contact(tenantOf(application)) shouldBe CONTACT
                }
            }

            test("is masked at input, because ops cannot read it back") {
                Platform().run {
                    val application = submit()

                    ops.application(application).shouldNotBeNull().contactMask shouldBe MASK
                    shouldThrow<DataAccessException> { ops.contact(tenantOf(application)) }.message shouldContain "permission denied"
                }
            }

            test("survives an approval by ops, which cannot read the ciphertext it writes back") {
                Platform().run {
                    val application = submit()
                    val stored = ciphertext(application)

                    ops.approve(application, OPERATOR)

                    ciphertext(application) shouldBe stored
                    worker.contact(tenantOf(application)) shouldBe CONTACT
                }
            }

            test("keeps no plaintext beside the mask") {
                Platform().run {
                    val application = submit()

                    val columns = "company_name, requested_subdomain, contact_mask, status"
                    sql
                        .queryForMap("SELECT $columns FROM platform.tenant_applications WHERE id = ?", application)
                        .toString() shouldNotContain CONTACT
                }
            }

            test("the mask keeps one letter of the local part") {
                Platform().run {
                    ops.application(submit(contact = "x@acme.example")).shouldNotBeNull().contactMask shouldBe "x***@acme.example"
                }
            }

            test("the mask does not depend on the length of the local part") {
                Platform().run {
                    val short = ops.application(submit("short", "ab@acme.example")).shouldNotBeNull()
                    val long = ops.application(submit("long", "abcdefgh@acme.example")).shouldNotBeNull()

                    short.contactMask shouldBe long.contactMask
                }
            }

            listOf(
                "",
                "admin",
                "@acme.example",
                "admin@",
                "a@b@c",
                "ad min@acme.example",
                "a@acme.example\n",
                "a".repeat(255) + "@acme.example",
            ).forEach { contact ->
                test("'${contact.take(20).replace("\n", "\\n")}' is rejected") {
                    Platform().run {
                        shouldThrow<InvalidApplication> { submit(contact = contact) }
                    }
                }
            }

            test("a rejected contact does not appear in the error") {
                Platform().run {
                    shouldThrow<InvalidApplication> { submit(contact = "secret-person") }.message shouldNotContain "secret-person"
                }
            }

            test("a ciphertext moved to another application does not decrypt") {
                Platform().run {
                    val first = submit("first")
                    val second = submit("second")
                    sql.update(
                        "UPDATE platform.tenant_applications SET contact_ciphertext = ? WHERE id = ?",
                        ciphertext(first),
                        second,
                    )

                    shouldThrow<FieldDecryptionException> { worker.contact(tenantOf(second)) }
                }
            }

            test("is erased after activation, together with the mask") {
                Platform().run {
                    val application = submit()
                    val tenant = tenantOf(application)
                    ops.approve(application, OPERATOR)
                    worker.startProvisioning(tenant)
                    worker.recordProvisioningStep(tenant, "keys", KEK)

                    worker.activate(tenant)

                    sql
                        .queryForObject(
                            "SELECT contact_ciphertext IS NULL AND contact_mask IS NULL FROM platform.tenant_applications WHERE id = ?",
                            Boolean::class.java,
                            application,
                        ) shouldBe true
                    worker.contact(tenant).shouldBeNull()
                    ops
                        .application(application)
                        .shouldNotBeNull()
                        .contactMask
                        .shouldBeNull()
                }
            }

            test("stays until activation") {
                Platform().run {
                    val tenant = approved()
                    worker.startProvisioning(tenant)
                    worker.recordProvisioningStep(tenant, "keys", KEK)

                    worker.contact(tenant) shouldBe CONTACT
                }
            }

            test("stays when activation is refused") {
                Platform().run {
                    val tenant = approved()
                    worker.startProvisioning(tenant)

                    shouldThrow<ForbiddenTenantChange> { worker.activate(tenant) }

                    worker.contact(tenant) shouldBe CONTACT
                }
            }
        }

        context("approval") {
            test("approves the tenant and the application and registers the domain") {
                Platform().run {
                    val application = submit()
                    val tenant = tenantOf(application)

                    ops.approve(application, OPERATOR)

                    statusOf(tenant) shouldBe TenantStatus.APPROVED
                    ops.application(application).shouldNotBeNull().status shouldBe "APPROVED"
                    domainsOf(tenant).shouldContainExactly("acme.idp.test")
                }
            }

            test("publishes one event with the tenant and its version") {
                Platform().run {
                    val tenant = approved()

                    val event = sql.queryForMap("SELECT * FROM platform.outbox WHERE aggregate_id = ?", tenant)
                    event["event_type"] shouldBe TenancyEvents.APPROVED
                    event["aggregate_type"] shouldBe TenancyEvents.AGGREGATE
                    event["aggregate_version"] shouldBe 1L
                    event["tenant_id"] shouldBe tenant
                    event["payload"].toString() shouldBe "{}"
                }
            }

            test("is audited") {
                Platform().run {
                    val tenant = approved()

                    actions().shouldContainExactly("tenant.application.submitted", "tenant.approved")
                    audit.changes.last().actor shouldBe OPERATOR
                    audit.changes.last().target shouldBe AuditTarget.tenant(tenant)
                }
            }

            test("cannot repeat") {
                Platform().run {
                    val application = submit()
                    ops.approve(application, OPERATOR)

                    shouldThrow<ForbiddenTenantChange> { ops.approve(application, OPERATOR) }

                    events(tenantOf(application)).shouldHaveSize(1)
                }
            }

            test("of a missing application is an error") {
                Platform().run {
                    shouldThrow<TenancyNotFound> { ops.approve(UUID.randomUUID(), OPERATOR) }
                }
            }

            test("rolls back everything when the domain went to another tenant") {
                Platform().run {
                    val application = submit()
                    val tenant = tenantOf(application)
                    val other = UUID.randomUUID()
                    sql.update("INSERT INTO platform.tenants (id, name, status) VALUES (?, 'other', 'ACTIVE')", other)
                    sql.update("INSERT INTO platform.tenant_domains (domain, tenant_id) VALUES ('acme.idp.test', ?)", other)

                    shouldThrow<SubdomainTaken> { ops.approve(application, OPERATOR) }

                    statusOf(tenant) shouldBe TenantStatus.REQUESTED
                    ops.application(application).shouldNotBeNull().status shouldBe "SUBMITTED"
                    events(tenant).shouldBeEmpty()
                }
            }

            test("rolls back when the audit fails") {
                Platform().run {
                    val application = submit()
                    val tenant = tenantOf(application)
                    audit.failing = true

                    shouldThrow<IllegalStateException> { ops.approve(application, OPERATOR) }

                    statusOf(tenant) shouldBe TenantStatus.REQUESTED
                    domainsOf(tenant).shouldBeEmpty()
                    events(tenant).shouldBeEmpty()
                }
            }
        }

        context("provisioning") {
            test("runs under worker_runtime from approved to active") {
                Platform().run {
                    val tenant = approved()

                    worker.startProvisioning(tenant)
                    statusOf(tenant) shouldBe TenantStatus.PROVISIONING

                    worker.recordProvisioningStep(tenant, "schema")
                    worker.recordProvisioningStep(tenant, "keys", KEK)
                    worker.tenant(tenant).shouldNotBeNull().provisioningStep shouldBe "keys"
                    worker.tenant(tenant).shouldNotBeNull().kekUri shouldBe KEK

                    worker.activate(tenant)
                    statusOf(tenant) shouldBe TenantStatus.ACTIVE
                }
            }

            test("every change moves the version") {
                Platform().run {
                    val tenant = approved()

                    worker.startProvisioning(tenant)
                    worker.recordProvisioningStep(tenant, "keys", KEK)

                    worker.tenant(tenant).shouldNotBeNull().version shouldBe 3
                }
            }

            test("a tenant that is not approved cannot start") {
                Platform().run {
                    val tenant = tenantOf(submit())

                    shouldThrow<ForbiddenTenantChange> { worker.startProvisioning(tenant) }
                }
            }

            test("a missing tenant is an error") {
                Platform().run {
                    shouldThrow<TenancyNotFound> { worker.startProvisioning(UUID.randomUUID()) }
                }
            }
        }

        context("suspension") {
            test("suspends and resumes an active tenant") {
                Platform().run {
                    val tenant = active()

                    ops.suspend(tenant, OPERATOR)
                    statusOf(tenant) shouldBe TenantStatus.SUSPENDED

                    ops.resume(tenant, OPERATOR)
                    statusOf(tenant) shouldBe TenantStatus.ACTIVE
                }
            }

            test("is audited in both directions") {
                Platform().run {
                    val tenant = active()

                    ops.suspend(tenant, OPERATOR)
                    ops.resume(tenant, OPERATOR)

                    actions().takeLast(2).shouldContainExactly("tenant.suspended", "tenant.resumed")
                    audit.changes.takeLast(2).forEach {
                        it.actor shouldBe OPERATOR
                        it.target shouldBe AuditTarget.tenant(tenant)
                    }
                }
            }

            test("publishes an event with the tenant, because its sessions are revoked in the tenant schema") {
                Platform().run {
                    val tenant = active()

                    ops.suspend(tenant, OPERATOR)

                    events(tenant).shouldContainExactly(TenancyEvents.APPROVED, TenancyEvents.SUSPENDED)
                    sql.queryForObject(
                        "SELECT tenant_id FROM platform.outbox WHERE event_type = ?",
                        UUID::class.java,
                        TenancyEvents.SUSPENDED,
                    ) shouldBe tenant
                }
            }

            test("of a tenant in provisioning is forbidden and leaves no trace") {
                Platform().run {
                    val tenant = approved()
                    val before = actions()

                    shouldThrow<ForbiddenTenantChange> { ops.suspend(tenant, OPERATOR) }

                    actions() shouldBe before
                    events(tenant).shouldContainExactly(TenancyEvents.APPROVED)
                }
            }
        }

        context("a new invitation for an admin") {
            fun Platform.request(tenant: UUID): UUID {
                ops.requestAdminReinvite(tenant, CONTACT, OPERATOR, IP)
                return sql.queryForObject("SELECT id FROM platform.admin_reinvites WHERE tenant_id = ?", UUID::class.java, tenant)!!
            }

            test("seals the address with the KEK of the platform, and only worker opens it") {
                Platform().run {
                    val tenant = active()

                    val reinvite = request(tenant)

                    val stored =
                        sql.queryForObject(
                            "SELECT contact_ciphertext FROM platform.admin_reinvites WHERE id = ?",
                            ByteArray::class.java,
                            reinvite,
                        )!!
                    String(stored, Charsets.ISO_8859_1) shouldNotContain CONTACT
                    worker.reinviteContact(reinvite) shouldBe CONTACT
                    shouldThrow<RuntimeException> { ops.reinviteContact(reinvite) }
                }
            }

            test("publishes an event with IDs alone") {
                Platform().run {
                    val tenant = active()

                    val reinvite = request(tenant)

                    val event =
                        sql.queryForMap(
                            "SELECT aggregate_id, tenant_id, payload::text AS payload FROM platform.outbox WHERE event_type = ?",
                            TenancyEvents.ADMIN_REINVITE_REQUESTED,
                        )
                    event["aggregate_id"] shouldBe reinvite
                    event["tenant_id"] shouldBe tenant
                    event["payload"].toString() shouldNotContain CONTACT
                }
            }

            test("is audited under the operator, without the address") {
                Platform().run {
                    val tenant = active()
                    audit.changes.clear()

                    request(tenant)

                    val record = audit.changes.single()
                    record.action shouldBe "tenant.admin_reinvite_requested"
                    record.actor shouldBe OPERATOR
                    record.target shouldBe AuditTarget.tenant(tenant)
                    record.ip shouldBe IP
                    record.details.shouldBe(emptyMap())
                }
            }

            test("is refused for a tenant that is not active") {
                Platform().run {
                    val tenant = active()
                    ops.suspend(tenant, OPERATOR)

                    shouldThrow<ForbiddenTenantChange> { ops.requestAdminReinvite(tenant, CONTACT, OPERATOR) }
                }
            }

            test("is refused for a missing tenant and for a contact that is no address") {
                Platform().run {
                    val tenant = active()

                    shouldThrow<TenancyNotFound> { ops.requestAdminReinvite(UUID.randomUUID(), CONTACT, OPERATOR) }
                    shouldThrow<InvalidApplication> { ops.requestAdminReinvite(tenant, "not an address", OPERATOR) }
                }
            }

            test("is gone once worker erases it") {
                Platform().run {
                    val reinvite = request(active())

                    worker.eraseReinvite(reinvite)

                    worker.reinviteContact(reinvite).shouldBeNull()
                }
            }
        }

        context("operator address") {
            test("reaches the record of every action") {
                Platform().run {
                    val service = ops.bootstrapServiceTenant("Platform", CONTACT, OPERATOR, IP)
                    val application = ops.submit(NewApplication("Acme", "acme", CONTACT), OPERATOR, IP)
                    ops.approve(application, OPERATOR, IP)
                    val tenant = tenantOf(application)
                    worker.startProvisioning(tenant)
                    worker.recordProvisioningStep(tenant, "keys", KEK)
                    worker.activate(tenant)
                    ops.suspend(tenant, OPERATOR, IP)
                    ops.resume(tenant, OPERATOR, IP)

                    tenantOf(service).shouldNotBeNull()
                    audit.changes.map { it.ip }.shouldContainExactly(List(6) { IP })
                }
            }

            test("is absent when the action came from no address") {
                Platform().run {
                    submit()

                    audit.changes
                        .single()
                        .ip
                        .shouldBeNull()
                }
            }
        }

        context("offboarding") {
            fun Platform.suspended(): UUID = active().also { ops.suspend(it, OPERATOR) }

            fun Platform.offboarding(): UUID = suspended().also { ops.startOffboarding(it, OPERATOR) }

            test("starts for a suspended tenant and ends the waiting period after the grace") {
                Platform().run {
                    val tenant = suspended()

                    val after = ops.startOffboarding(tenant, OPERATOR)

                    after shouldBe ops.tenant(tenant).shouldNotBeNull().offboardingAfter
                    Duration.between(clock.instant(), after).toDays() shouldBe GRACE.toDays() - 1
                    statusOf(tenant) shouldBe TenantStatus.OFFBOARDING
                }
            }

            test("an active tenant is suspended first, because suspension revokes its sessions") {
                Platform().run {
                    val tenant = active()

                    shouldThrow<ForbiddenTenantChange> { ops.startOffboarding(tenant, OPERATOR) }

                    statusOf(tenant) shouldBe TenantStatus.ACTIVE
                }
            }

            test("publishes an event that waits for the end of the period and carries the version it set") {
                Platform().run {
                    val tenant = suspended()

                    val after = ops.startOffboarding(tenant, OPERATOR)

                    val row =
                        sql.queryForMap(
                            "SELECT aggregate_version, available_at, tenant_id FROM platform.outbox WHERE event_type = ?",
                            TenancyEvents.OFFBOARDING_STARTED,
                        )
                    row["aggregate_version"] shouldBe ops.tenant(tenant).shouldNotBeNull().version
                    (row["available_at"] as Timestamp).toInstant() shouldBe after
                    row["tenant_id"] shouldBe tenant
                }
            }

            test("starting and cancelling are audited under the operator") {
                Platform().run {
                    val tenant = suspended()

                    val after = ops.startOffboarding(tenant, OPERATOR, IP)
                    ops.cancelOffboarding(tenant, OPERATOR, IP)

                    audit.changes.takeLast(2).map { it.action } shouldBe
                        listOf(TenancyEvents.OFFBOARDING_STARTED, "tenant.offboarding_cancelled")
                    audit.changes.takeLast(2).forEach {
                        it.actor shouldBe OPERATOR
                        it.target shouldBe AuditTarget.tenant(tenant)
                        it.ip shouldBe IP
                    }
                    audit.changes[audit.changes.size - 2].details shouldBe mapOf("after" to after.toString())
                }
            }

            test("cancelling leaves the tenant suspended and forgets the period") {
                Platform().run {
                    val tenant = offboarding()

                    ops.cancelOffboarding(tenant, OPERATOR)

                    ops.tenant(tenant).shouldNotBeNull().run {
                        status shouldBe TenantStatus.SUSPENDED
                        offboardingAfter.shouldBeNull()
                    }
                }
            }

            test("a tenant that is not offboarding cannot be cancelled") {
                Platform().run {
                    val tenant = suspended()

                    shouldThrow<ForbiddenTenantChange> { ops.cancelOffboarding(tenant, OPERATOR) }
                }
            }

            test("worker cannot delete before the end of the period") {
                Platform().run {
                    val tenant = offboarding()

                    shouldThrow<ForbiddenTenantChange> { worker.ensureOffboardingDue(tenant) }
                    shouldThrow<ForbiddenTenantChange> { worker.delete(tenant) }

                    statusOf(tenant) shouldBe TenantStatus.OFFBOARDING
                }
            }

            test("worker deletes after the end of the period, and the KEK URI stays for the record") {
                Platform().run {
                    val tenant = offboarding()
                    clock.offset = GRACE

                    worker.ensureOffboardingDue(tenant)
                    worker.delete(tenant)

                    ops.tenant(tenant).shouldNotBeNull().run {
                        status shouldBe TenantStatus.DELETED
                        kekUri shouldBe KEK
                    }
                }
            }

            test("the subdomain stays taken by the deleted tenant") {
                Platform().run {
                    val tenant = offboarding()
                    clock.offset = GRACE
                    worker.delete(tenant)

                    shouldThrow<SubdomainTaken> { submit("acme") }

                    domainsOf(tenant).shouldContainExactly("acme.idp.test")
                }
            }

            test("a deletion applied again turns a restored tenant of any status into DELETED") {
                Platform().run {
                    val tenant = active()

                    worker.deleteAgain(tenant) shouldBe true

                    statusOf(tenant) shouldBe TenantStatus.DELETED
                }
            }

            test("a deletion applied again does nothing to a deleted or unknown tenant") {
                Platform().run {
                    val tenant = offboarding()
                    clock.offset = GRACE
                    worker.delete(tenant)
                    val version = ops.tenant(tenant).shouldNotBeNull().version

                    worker.deleteAgain(tenant) shouldBe false
                    worker.deleteAgain(UUID.randomUUID()) shouldBe false

                    ops.tenant(tenant).shouldNotBeNull().version shouldBe version
                }
            }
        }

        context("KEK move") {
            val next = "aws-kms://next"
            val keep = Duration.ofDays(35)

            test("stores the new KEK, the previous one and its destruction time, then forgets the previous one") {
                Platform().run {
                    val tenant = active()

                    worker.replaceKek(tenant, next)
                    worker.tenant(tenant).shouldNotBeNull().run {
                        kekUri shouldBe next
                        previousKekUri shouldBe KEK
                        previousKekDestroyAfter.shouldBeNull()
                        keks shouldContainExactly listOf(next, KEK)
                    }

                    val before = clock.instant().plus(keep)
                    worker.recordKekRewrapped(tenant, keep)
                    val destroyAfter = worker.tenant(tenant)?.previousKekDestroyAfter.shouldNotBeNull()
                    destroyAfter.shouldBeBetween(before.minusSeconds(1), clock.instant().plus(keep).plusSeconds(1))
                    shouldThrow<ForbiddenTenantChange> { worker.forgetPreviousKek(tenant) }

                    clock.offset = keep
                    worker.forgetPreviousKek(tenant)
                    worker.tenant(tenant).shouldNotBeNull().keks shouldContainExactly listOf(next)
                }
            }

            test("lists active and suspended tenants with a KEK, and nobody else") {
                Platform().run {
                    val active = active()
                    val suspended = approved("globex")
                    worker.startProvisioning(suspended)
                    worker.recordProvisioningStep(suspended, "keys", next)
                    worker.activate(suspended)
                    ops.suspend(suspended, OPERATOR)
                    approved("initech")

                    worker.tenantsWithKek().map { it.id }.toSet() shouldBe setOf(active, suspended)
                }
            }

            test("is not audited in the platform, because worker records it in the tenant's journal") {
                Platform().run {
                    val tenant = active()
                    audit.changes.clear()

                    worker.replaceKek(tenant, next)
                    worker.recordKekRewrapped(tenant, keep)

                    audit.changes.shouldBeEmpty()
                }
            }
        }

        context("entitlements") {
            val changes =
                mapOf<String, TenancyService.(UUID) -> Unit>(
                    "change the plan" to { changePlan(it, Plan.HUB, OPERATOR) },
                    "grant a feature" to { grantFeature(it, Feature.GROUPS, OPERATOR) },
                    "revoke a grant" to { revokeFeature(it, Feature.GROUPS, OPERATOR) },
                    "override a limit" to { overrideLimit(it, Limit.MAX_USERS, 500, OPERATOR) },
                    "clear a limit override" to { clearLimitOverride(it, Limit.MAX_USERS, OPERATOR) },
                )

            test("a new tenant starts on FREE") {
                Platform().run {
                    val tenant = tenantOf(submit())

                    planOf(tenant) shouldBe "FREE"
                    worker.entitlements(tenant) shouldBe Entitlements(Plan.FREE)
                }
            }

            test("the service tenant starts on HUB") {
                Platform().run {
                    val tenant = tenantOf(ops.bootstrapServiceTenant("Platform", CONTACT, OPERATOR))

                    planOf(tenant) shouldBe "HUB"
                    worker.entitlements(tenant) shouldBe Entitlements(Plan.HUB)
                }
            }

            test("a plan change is stored, audited and published inside the tenant") {
                Platform().run {
                    val tenant = active()
                    audit.changes.clear()

                    ops.changePlan(tenant, Plan.HUB, OPERATOR, IP)

                    planOf(tenant) shouldBe "HUB"
                    worker.entitlements(tenant) shouldBe Entitlements(Plan.HUB)
                    audit.changes.single() shouldBe
                        AuditRecord(OPERATOR, "tenant.plan_changed", AuditTarget.tenant(tenant), IP, mapOf("from" to "FREE", "to" to "HUB"))
                    events(tenant).last() shouldBe TenancyEvents.ENTITLEMENTS_CHANGED
                    sql.queryForObject(
                        "SELECT tenant_id FROM platform.outbox WHERE event_type = ?",
                        UUID::class.java,
                        TenancyEvents.ENTITLEMENTS_CHANGED,
                    ) shouldBe tenant
                }
            }

            test("the view of a tenant carries its entitlements") {
                Platform().run {
                    val tenant = active()
                    ops.changePlan(tenant, Plan.HUB, OPERATOR)
                    ops.grantFeature(tenant, Feature.GROUPS, OPERATOR)
                    ops.overrideLimit(tenant, Limit.MAX_USERS, 500, OPERATOR)

                    ops.tenant(tenant).shouldNotBeNull().entitlements shouldBe
                        Entitlements(Plan.HUB, setOf(Feature.GROUPS), mapOf(Limit.MAX_USERS to 500L))
                }
            }

            test("a downgrade goes back to FREE") {
                Platform().run {
                    val tenant = active()
                    ops.changePlan(tenant, Plan.HUB, OPERATOR)

                    ops.changePlan(tenant, Plan.FREE, OPERATOR)
                    worker.entitlements(tenant) shouldBe Entitlements(Plan.FREE)

                    planOf(tenant) shouldBe "FREE"
                }
            }

            test("a grant and its revocation are stored, audited and published") {
                Platform().run {
                    val tenant = active()
                    audit.changes.clear()

                    ops.grantFeature(tenant, Feature.GROUPS, OPERATOR, IP)
                    worker.entitlements(tenant) shouldBe Entitlements(Plan.FREE, setOf(Feature.GROUPS))
                    worker.entitlements(tenant).has(Feature.GROUPS) shouldBe true

                    ops.revokeFeature(tenant, Feature.GROUPS, OPERATOR, IP)
                    worker.entitlements(tenant) shouldBe Entitlements(Plan.FREE)
                    worker.entitlements(tenant).has(Feature.GROUPS) shouldBe false

                    audit.changes.map { it.action to it.details }.shouldContainExactly(
                        "tenant.feature_granted" to mapOf("feature" to "GROUPS"),
                        "tenant.feature_grant_revoked" to mapOf("feature" to "GROUPS"),
                    )
                    events(tenant).takeLast(2).shouldContainExactly(TenancyEvents.ENTITLEMENTS_CHANGED, TenancyEvents.ENTITLEMENTS_CHANGED)
                }
            }

            test("an override up, down and cleared is stored and audited") {
                Platform().run {
                    val tenant = active()
                    audit.changes.clear()

                    ops.overrideLimit(tenant, Limit.MAX_USERS, 500, OPERATOR)
                    worker.entitlements(tenant).limit(Limit.MAX_USERS) shouldBe 500
                    ops.overrideLimit(tenant, Limit.MAX_USERS, 20, OPERATOR)
                    worker.entitlements(tenant).limit(Limit.MAX_USERS) shouldBe 20

                    ops.clearLimitOverride(tenant, Limit.MAX_USERS, OPERATOR)
                    worker.entitlements(tenant) shouldBe Entitlements(Plan.FREE)
                    worker.entitlements(tenant).limit(Limit.MAX_USERS) shouldBe 100

                    audit.changes.map { it.action to it.details }.shouldContainExactly(
                        "tenant.limit_overridden" to mapOf("limit" to "MAX_USERS", "from" to "100", "to" to "500"),
                        "tenant.limit_overridden" to mapOf("limit" to "MAX_USERS", "from" to "500", "to" to "20"),
                        "tenant.limit_override_cleared" to mapOf("limit" to "MAX_USERS"),
                    )
                }
            }

            test("an override of an unlimited plan records where it came from") {
                Platform().run {
                    val tenant = active()
                    ops.changePlan(tenant, Plan.HUB, OPERATOR)

                    ops.overrideLimit(tenant, Limit.MAX_USERS, 1_000, OPERATOR)

                    audit.changes.last().details shouldBe mapOf("limit" to "MAX_USERS", "from" to "unlimited", "to" to "1000")
                }
            }

            test("a negative override is refused and stores nothing") {
                Platform().run {
                    val tenant = active()
                    audit.changes.clear()

                    shouldThrow<ForbiddenTenantChange> { ops.overrideLimit(tenant, Limit.MAX_USERS, -1, OPERATOR) }

                    worker.entitlements(tenant) shouldBe Entitlements(Plan.FREE)
                    audit.changes.shouldBeEmpty()
                }
            }

            test("a suspended tenant can change its plan") {
                Platform().run {
                    val tenant = active()
                    ops.suspend(tenant, OPERATOR)

                    ops.changePlan(tenant, Plan.HUB, OPERATOR)
                    worker.entitlements(tenant) shouldBe Entitlements(Plan.HUB)
                }
            }

            test("each change bumps the version of the tenant and of its event") {
                Platform().run {
                    val tenant = active()
                    val version = ops.tenant(tenant).shouldNotBeNull().version

                    ops.grantFeature(tenant, Feature.GROUPS, OPERATOR)
                    ops.changePlan(tenant, Plan.HUB, OPERATOR)

                    ops.tenant(tenant).shouldNotBeNull().version shouldBe version + 2
                    sql.queryForList(
                        "SELECT aggregate_version FROM platform.outbox WHERE event_type = ? ORDER BY aggregate_version",
                        Long::class.java,
                        TenancyEvents.ENTITLEMENTS_CHANGED,
                    ) shouldBe listOf(version + 1, version + 2)
                }
            }

            test("a change that changes nothing leaves the version, the outbox and the journal alone") {
                Platform().run {
                    val tenant = active()
                    ops.overrideLimit(tenant, Limit.MAX_USERS, 7, OPERATOR)
                    ops.grantFeature(tenant, Feature.GROUPS, OPERATOR)
                    val version = ops.tenant(tenant).shouldNotBeNull().version
                    val published = events(tenant)
                    audit.changes.clear()

                    ops.changePlan(tenant, Plan.FREE, OPERATOR)
                    ops.grantFeature(tenant, Feature.GROUPS, OPERATOR)
                    ops.revokeFeature(tenant, Feature.OUTBOUND_SCIM, OPERATOR)
                    ops.overrideLimit(tenant, Limit.MAX_USERS, 7, OPERATOR)
                    worker.entitlements(tenant).limit(Limit.MAX_USERS) shouldBe 7
                    ops.clearLimitOverride(tenant, Limit.MAX_USERS, OPERATOR)
                    ops.clearLimitOverride(tenant, Limit.MAX_USERS, OPERATOR)
                    worker.entitlements(tenant) shouldBe Entitlements(Plan.FREE, setOf(Feature.GROUPS))

                    ops.tenant(tenant).shouldNotBeNull().version shouldBe version + 1
                    events(tenant) shouldBe published + TenancyEvents.ENTITLEMENTS_CHANGED
                    audit.changes.map { it.action }.shouldContainExactly("tenant.limit_override_cleared")
                }
            }

            test("a change that changes nothing is still refused for the service tenant") {
                Platform().run {
                    val tenant = tenantOf(ops.bootstrapServiceTenant("Platform", CONTACT, OPERATOR))

                    shouldThrow<ForbiddenTenantChange> { ops.changePlan(tenant, Plan.HUB, OPERATOR) }
                }
            }

            test("a failing audit stores nothing") {
                Platform().run {
                    val tenant = active()
                    audit.failing = true

                    shouldThrow<IllegalStateException> { ops.grantFeature(tenant, Feature.GROUPS, OPERATOR) }

                    audit.failing = false
                    worker.entitlements(tenant) shouldBe Entitlements(Plan.FREE)
                    events(tenant) shouldNotContain TenancyEvents.ENTITLEMENTS_CHANGED
                }
            }

            test("a name only a newer release knows survives a change of this one") {
                Platform().run {
                    val tenant = active()
                    sql.update("INSERT INTO platform.tenant_feature_grants (tenant_id, feature) VALUES ('$tenant', 'TELEPATHY')")
                    sql.update(
                        "INSERT INTO platform.tenant_limit_overrides (tenant_id, limit_name, value) VALUES ('$tenant', 'MAX_PLANETS', 3)",
                    )

                    ops.grantFeature(tenant, Feature.GROUPS, OPERATOR)
                    worker.entitlements(tenant) shouldBe Entitlements(Plan.FREE, setOf(Feature.GROUPS))
                    ops.revokeFeature(tenant, Feature.GROUPS, OPERATOR)
                    ops.overrideLimit(tenant, Limit.MAX_USERS, 7, OPERATOR)
                    ops.clearLimitOverride(tenant, Limit.MAX_USERS, OPERATOR)

                    sql.queryForList("SELECT feature FROM platform.tenant_feature_grants", String::class.java) shouldBe listOf("TELEPATHY")
                    sql.queryForList("SELECT limit_name FROM platform.tenant_limit_overrides", String::class.java) shouldBe
                        listOf("MAX_PLANETS")
                }
            }

            changes.forEach { (name, change) ->
                test("$name is refused before the tenant is active, and leaves no trace") {
                    Platform().run {
                        val tenant = approved()
                        audit.changes.clear()
                        val before = events(tenant)

                        shouldThrow<ForbiddenTenantChange> { ops.change(tenant) }

                        worker.entitlements(tenant) shouldBe Entitlements(Plan.FREE)
                        audit.changes.shouldBeEmpty()
                        events(tenant) shouldBe before
                    }
                }

                test("$name is refused for the service tenant") {
                    Platform().run {
                        val tenant = serviceTenant()
                        audit.changes.clear()

                        shouldThrow<ForbiddenTenantChange> { ops.change(tenant) }

                        planOf(tenant) shouldBe "HUB"
                        audit.changes.shouldBeEmpty()
                    }
                }

                test("$name of an unknown tenant is not found") {
                    Platform().run {
                        shouldThrow<TenancyNotFound> { ops.change(UUID.randomUUID()) }
                    }
                }
            }

            test("are read from inside a tenant transaction, whose role cannot see platform") {
                Platform().run {
                    val tenant = active()
                    ops.grantFeature(tenant, Feature.GROUPS, OPERATOR)
                    TenantSchemaFactory(owner).create(tenant)
                    val transaction = TenantTransaction(database.pooled("worker_runtime"))

                    TenantContext.with(TenantContext(tenant, KEK)) {
                        transaction.execute { worker.entitlements(tenant) }
                    } shouldBe Entitlements(Plan.FREE, setOf(Feature.GROUPS))
                }
            }

            test("of an unknown tenant are not found") {
                Platform().run {
                    shouldThrow<TenancyNotFound> { worker.entitlements(UUID.randomUUID()) }
                }
            }
        }

        context("optimistic lock") {
            test("a tenant read before a concurrent change cannot overwrite it") {
                Platform().run {
                    val tenant = active()
                    val tenants = Tenants()
                    val stale = opsTransaction.execute { dsl -> tenants.find(dsl, tenant) }.shouldNotBeNull()
                    ops.suspend(tenant, OPERATOR)
                    stale.suspend()

                    shouldThrow<VersionConflictException> { opsTransaction.execute { dsl -> tenants.save(dsl, stale) } }

                    ops.tenant(tenant).shouldNotBeNull().version shouldBe stale.version + 1
                }
            }

            test("entitlements read before a concurrent change cannot overwrite it") {
                Platform().run {
                    val tenant = active()
                    val tenants = Tenants()
                    val stale = opsTransaction.execute { dsl -> tenants.find(dsl, tenant) }.shouldNotBeNull()
                    ops.changePlan(tenant, Plan.HUB, OPERATOR)
                    val before = stale.entitlements
                    stale.grantFeature(Feature.GROUPS)

                    shouldThrow<VersionConflictException> {
                        opsTransaction.execute { dsl -> tenants.saveEntitlements(dsl, stale, before) }
                    }

                    worker.entitlements(tenant) shouldBe Entitlements(Plan.HUB)
                }
            }
        }

        test("reads return nothing for an unknown id") {
            Platform().run {
                ops.tenant(UUID.randomUUID()).shouldBeNull()
                ops.application(UUID.randomUUID()).shouldBeNull()
                worker.contact(UUID.randomUUID()).shouldBeNull()
            }
        }
    })

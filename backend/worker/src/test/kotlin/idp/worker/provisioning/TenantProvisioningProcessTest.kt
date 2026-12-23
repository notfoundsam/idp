package idp.worker.provisioning

import idp.audit.application.AuditService
import idp.audit.application.OperatorAuditService
import idp.federation.application.FederationService
import idp.identity.application.IdentityEvents
import idp.identity.application.IdentityService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.crypto.FieldCipher
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.crypto.KeyManagementService
import idp.sharedkernel.crypto.KeyManagementUnavailableException
import idp.sharedkernel.crypto.adapter.OpenBaoKeyManagementService
import idp.sharedkernel.migration.SchemaDrift
import idp.sharedkernel.migration.TenantMigrationRunner
import idp.sharedkernel.migration.TenantSchema
import idp.sharedkernel.migration.TenantSchemaFactory
import idp.sharedkernel.outbox.EventScope
import idp.sharedkernel.outbox.IdempotentHandler
import idp.sharedkernel.outbox.OutboxDispatcher
import idp.sharedkernel.outbox.OutboxEvent
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.security.UserStatus
import idp.sharedkernel.tenant.Entitlements
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.Plan
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.tenant.TenantStatus
import idp.sharedkernel.tenant.TenantTransaction
import idp.sharedkernel.testing.Plaintext
import idp.sharedkernel.testing.TestDatabase
import idp.sharedkernel.testing.TestMailpit
import idp.sharedkernel.testing.TestOpenBao
import idp.sharedkernel.testing.scan
import idp.tenancy.application.RequestChannel
import idp.tenancy.application.TenancyEvents
import idp.tenancy.application.TenancyNotFound
import idp.tenancy.application.TenancyService
import idp.tenancy.application.TenantCreation
import idp.tenancy.application.TenantView
import idp.worker.SwitchableDataSource
import idp.worker.handlers.InvitationMailHandler
import idp.worker.mail.MailDispatcher
import idp.worker.mail.MailRecipients
import idp.worker.mail.MailTemplates
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.postgresql.util.PSQLException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mail.javamail.JavaMailSenderImpl
import java.net.URI
import java.nio.file.Path
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.listDirectoryEntries

private const val BASE_DOMAIN = "idp.test"
private const val CONTACT = "admin@acme.example"
private const val FROM = "no-reply@idp.test"
private const val NEXT_RELEASE = "classpath:fixtures/migrations/next"
private const val CURRENT_RELEASE = "classpath:db/tenant"
private val OPERATOR = Actor.Operator("alice")
private val APPROVER = Actor.Operator("bob")

private class ObservedKms(
    private val delegate: KeyManagementService,
) : KeyManagementService by delegate {
    val created = CopyOnWriteArrayList<String>()

    @Volatile var creationDown = false

    @Volatile var wrappingDown = false

    @Volatile var afterWrap: () -> Unit = {}

    override fun createKey(alias: String): String {
        if (creationDown) throw KeyManagementUnavailableException("down")
        return delegate.createKey(alias).also { created += it }
    }

    override fun wrap(
        kekUri: String,
        plaintext: ByteArray,
    ): ByteArray {
        if (wrappingDown) throw KeyManagementUnavailableException("down")
        return delegate.wrap(kekUri, plaintext).also { afterWrap() }
    }
}

private object UnusedAudit : AuditLog {
    override fun recordChange(record: AuditRecord) = throw UnsupportedOperationException()

    override fun recordDenial(record: AuditRecord) = throw UnsupportedOperationException()
}

private class FailingAudit(
    private val delegate: AuditLog,
) : AuditLog by delegate {
    @Volatile var down = false

    @Volatile var afterChange: () -> Unit = {}

    override fun recordChange(record: AuditRecord) {
        check(!down) { "audit is down" }
        delegate.recordChange(record)
        afterChange()
    }
}

private class Provisioning {
    val database = TestDatabase.migrated()
    val owner = database.owner()
    val sql = JdbcTemplate(owner)
    val worker = database.pooled("worker_runtime")
    val kms = ObservedKms(OpenBaoKeyManagementService(TestOpenBao.address, TestOpenBao.TOKEN))
    val provisioner = database.role("provisioner", options = "-c role=idp_owner")
    val schemas = SwitchableDataSource(provisioner)
    val migrations = SwitchableDataSource(provisioner)
    val platform = SwitchableDataSource(worker)
    private val contacts = FieldCipher.platform(kms, kms.createKey("contacts-${UUID.randomUUID()}").also { kms.created.clear() })
    private val publisher = OutboxPublisher()
    val tenancy = TenancyService(PlatformTransaction(platform), UnusedAudit, publisher, contacts, BASE_DOMAIN)
    private val opsTransaction = PlatformTransaction(database.pooled("ops_runtime"))
    val ops = TenancyService(opsTransaction, OperatorAuditService(opsTransaction), publisher, contacts, BASE_DOMAIN)
    private val tenantTransaction = TenantTransaction(worker)
    private val keys = KeyHierarchy(kms, tenantTransaction, PlatformTransaction(worker), Duration.ofMinutes(1))
    private val audit = FailingAudit(AuditService(tenantTransaction, keys))
    val identity = IdentityService(tenantTransaction, keys, audit, publisher)

    /** Its own audit, so a test can fail the SAML step and the invitation apart. */
    private val samlAudit = FailingAudit(AuditService(tenantTransaction, keys))
    val federation = FederationService(tenantTransaction, keys, samlAudit, identity)

    fun process(runner: TenantMigrationRunner = TenantMigrationRunner(migrations)) =
        TenantProvisioningProcess(tenancy, TenantSchemaFactory(schemas), runner, kms, keys, identity, federation)

    /** A tenant from a creation request that another operator approved, on the subdomain [subdomain]. */
    fun approved(subdomain: String = "acme"): UUID {
        val target = Entitlements(Plan.FREE, setOf(Feature.CUSTOM_SUBDOMAIN))
        val request = ops.submitCreation(TenantCreation("Acme", null, subdomain, CONTACT, target), OPERATOR, RequestChannel.API)
        ops.approveRequest(request, APPROVER, 1)
        return ops
            .request(request)
            .shouldNotBeNull()
            .tenantId
            .shouldNotBeNull()
    }

    fun bootstrapped(): UUID = ops.bootstrapServiceTenant("Platform", CONTACT, OPERATOR, RequestChannel.API).tenantId

    /** The ciphertext and the domain of the contact in the creation request of [tenant]. */
    fun storedContact(tenant: UUID): Map<String, Any?> =
        sql.queryForMap(
            "SELECT contact_ciphertext, contact_domain FROM platform.tenant_requests WHERE tenant_id = ? AND kind = 'CREATE'",
            tenant,
        )

    fun event(tenant: UUID) =
        OutboxEvent(
            UUID.randomUUID(),
            tenant,
            TenancyEvents.AGGREGATE,
            tenant,
            aggregateVersion = 1,
            TenancyEvents.APPROVED,
            correlationId = UUID.randomUUID(),
            causationId = null,
            attempts = 1,
            json = "{}",
        )

    fun deliver(tenant: UUID) = process().handle(event(tenant))

    fun view(tenant: UUID): TenantView = ops.tenant(tenant).shouldNotBeNull()

    fun heal() {
        listOf(schemas, migrations, platform).forEach { it.down = false }
        kms.creationDown = false
        kms.wrappingDown = false
        kms.afterWrap = {}
        audit.afterChange = {}
        audit.down = false
        samlAudit.afterChange = {}
        samlAudit.down = false
    }

    fun failSamlKeys() {
        samlAudit.down = true
    }

    fun failAfterSamlKeys() {
        samlAudit.afterChange = { platform.down = true }
    }

    fun failInvitation() {
        audit.down = true
    }

    fun failAfterInvitation() {
        audit.afterChange = { platform.down = true }
    }

    fun <T> inTenant(
        tenant: UUID,
        block: IdentityService.() -> T,
    ): T = TenantContext.with(TenantContext(tenant, view(tenant).kekUri)) { identity.block() }

    fun users(tenant: UUID): Int? = sql.queryForObject("""SELECT count(*) FROM "${TenantSchema(tenant).name}".users""", Int::class.java)

    fun samlKeys(tenant: UUID): List<ByteArray> =
        sql
            .queryForList("""SELECT certificate FROM "${TenantSchema(tenant).name}".saml_signing_keys""", ByteArray::class.java)
            .filterNotNull()

    fun entityId(tenant: UUID): String? = TenantContext.with(TenantContext(tenant, view(tenant).kekUri)) { federation.entityId() }

    fun invitations(tenant: UUID): Int? =
        sql.queryForObject("""SELECT count(*) FROM "${TenantSchema(tenant).name}".invitations""", Int::class.java)

    fun invitedEvents(tenant: UUID): List<UUID?> =
        sql.queryForList(
            "SELECT aggregate_id FROM platform.outbox WHERE tenant_id = ? AND event_type = ?",
            UUID::class.java,
            tenant,
            IdentityEvents.INVITED,
        )

    fun wrappedKeys(tenant: UUID): List<ByteArray> =
        sql.queryForList("""SELECT wrapped_key FROM "${TenantSchema(tenant).name}".tenant_keys""", ByteArray::class.java).filterNotNull()

    fun appliedMigrations(tenant: UUID): Int? =
        sql.queryForObject(
            """SELECT count(*) FROM "${TenantSchema(tenant).name}".flyway_schema_history WHERE success AND version IS NOT NULL""",
            Int::class.java,
        )

    fun approvalStatus(): String? =
        sql.queryForObject("SELECT status FROM platform.outbox WHERE event_type = ?", String::class.java, TenancyEvents.APPROVED)

    /** The rule protects a tenant from its people, and here nobody else exists to keep it. */
    fun eraseSoleAdmin(
        tenant: UUID,
        admin: UUID,
    ) {
        sql.update("""DELETE FROM "${TenantSchema(tenant).name}".users WHERE id = ?""", admin)
    }

    fun processedEvents(tenant: UUID): Int? =
        sql.queryForObject("""SELECT count(*) FROM "${TenantSchema(tenant).name}".processed_events""", Int::class.java)

    fun enter(
        role: String,
        tenant: UUID,
    ) {
        database.role(role).connection.use { connection ->
            connection.createStatement().use { it.execute("""SET ROLE "${TenantSchema(tenant).name}"""") }
        }
    }
}

private class Failure(
    val place: String,
    val lastStep: String?,
    val inject: Provisioning.() -> Unit,
)

private val FAILURES =
    listOf(
        Failure("creating the schema", null) { schemas.down = true },
        Failure("running the migrations", "schema") { migrations.down = true },
        Failure("creating the KEK", "migrations") { kms.creationDown = true },
        Failure("creating the tenant key", "migrations") { kms.wrappingDown = true },
        Failure("recording the keys step", "migrations") { kms.afterWrap = { platform.down = true } },
        Failure("creating the SAML keys", "keys") { failSamlKeys() },
        Failure("recording the SAML keys step", "keys") { failAfterSamlKeys() },
        Failure("inviting the first admin", "saml-keys") { failInvitation() },
        Failure("recording the invitation step", "saml-keys") { failAfterInvitation() },
    )

private fun tenantMigrationFiles(): Int = Path.of("../db/src/main/resources/db/tenant").listDirectoryEntries("V*.sql").size

class TenantProvisioningProcessTest :
    FunSpec({
        val mailpit = TestMailpit.start()
        afterSpec { mailpit.close() }

        context("the steps") {
            test("a full run takes an approved tenant through every step to ACTIVE") {
                Provisioning().run {
                    val tenant = approved()
                    view(tenant).status shouldBe TenantStatus.APPROVED

                    deliver(tenant)

                    view(tenant).run {
                        status shouldBe TenantStatus.ACTIVE
                        provisioningStep shouldBe "admin-invitation"
                        kekUri shouldBe "hcvault://transit/tenant-$tenant"
                    }
                    appliedMigrations(tenant) shouldBe tenantMigrationFiles()
                    wrappedKeys(tenant) shouldHaveSize 1
                    entityId(tenant) shouldBe "https://acme.$BASE_DOMAIN/saml/metadata"
                    samlKeys(tenant) shouldHaveSize 1
                    inTenant(tenant) { findByEmail(CONTACT) }.shouldNotBeNull().role shouldBe UserRole.TENANT_ADMIN
                    tenancy.contact(tenant).shouldBeNull()
                }
            }

            test("the first step creates the schema and the role of the tenant") {
                Provisioning().run {
                    val tenant = approved()
                    val name = TenantSchema(tenant).name

                    deliver(tenant)

                    sql.queryForObject("SELECT count(*) FROM pg_namespace WHERE nspname = ?", Int::class.java, name) shouldBe 1
                    sql.queryForObject("SELECT count(*) FROM pg_roles WHERE rolname = ?", Int::class.java, name) shouldBe 1
                }
            }

            test("the second step brings the schema to the latest migration") {
                Provisioning().run {
                    val tenant = approved()

                    deliver(tenant)

                    appliedMigrations(tenant) shouldBe tenantMigrationFiles()
                }
            }

            test("the third step creates a KEK and a tenant key under it") {
                Provisioning().run {
                    val tenant = approved()

                    deliver(tenant)

                    val kekUri = view(tenant).kekUri.shouldNotBeNull()
                    kekUri shouldBe "hcvault://transit/tenant-$tenant"
                    kms.unwrap(kekUri, wrappedKeys(tenant).single()).size shouldBe 32
                }
            }

            test("the fourth step fixes the EntityID from the tenant host and creates one SAML signing key") {
                Provisioning().run {
                    val tenant = approved()

                    deliver(tenant)

                    entityId(tenant) shouldBe "https://acme.$BASE_DOMAIN/saml/metadata"
                    samlKeys(tenant) shouldHaveSize 1
                }
            }

            test("the tenant becomes active after the last step, which is stored by name") {
                Provisioning().run {
                    val tenant = approved()

                    deliver(tenant)

                    view(tenant).status shouldBe TenantStatus.ACTIVE
                    view(tenant).provisioningStep shouldBe "admin-invitation"
                }
            }

            test("the last step invites the contact as a tenant admin") {
                Provisioning().run {
                    val tenant = approved()

                    deliver(tenant)

                    val admin = inTenant(tenant) { findByEmail(CONTACT) }.shouldNotBeNull()
                    admin.role shouldBe UserRole.TENANT_ADMIN
                    admin.status shouldBe UserStatus.INVITED
                    invitedEvents(tenant).shouldContainExactly(admin.id)
                }
            }

            test("the events of a provisioned tenant carry no address") {
                Provisioning().run {
                    val tenant = approved()

                    deliver(tenant)

                    sql
                        .queryForList(
                            "SELECT payload::text FROM platform.outbox",
                            String::class.java,
                        ).forEach { it shouldNotContain CONTACT }
                }
            }

            test("no table of the platform or of the new tenant keeps the contact in clear, before the run or after it") {
                Provisioning().run {
                    val contact = Plaintext.text("contact", CONTACT)
                    val tenant = approved()
                    database.scan(listOf(contact)).findings.shouldBeEmpty()

                    deliver(tenant)

                    val stored = database.scan(listOf(contact))
                    stored.findings.shouldBeEmpty()
                    stored.rows.getValue("${TenantSchema(tenant).name}.users") shouldBe 1
                    stored.rows.getValue("platform.tenant_requests") shouldBe 1
                }
            }

            test("two tenants get their own KEK and role") {
                Provisioning().run {
                    val first = approved("acme")
                    val second = approved("globex")

                    deliver(first)
                    deliver(second)

                    view(first).kekUri shouldNotBe view(second).kekUri
                    TenantSchema(first).name shouldNotBe TenantSchema(second).name
                }
            }
        }

        context("resuming") {
            FAILURES.forEach { failure ->
                test("a failure while ${failure.place} leaves the tenant at the last finished step") {
                    Provisioning().run {
                        val tenant = approved()
                        failure.inject(this)

                        shouldThrowAny { deliver(tenant) }

                        heal()
                        view(tenant).status shouldBe TenantStatus.PROVISIONING
                        view(tenant).provisioningStep shouldBe failure.lastStep
                    }
                }

                test("a failure while ${failure.place} is finished by the next delivery") {
                    Provisioning().run {
                        val tenant = approved()
                        failure.inject(this)
                        shouldThrowAny { deliver(tenant) }
                        heal()

                        deliver(tenant)

                        view(tenant).status shouldBe TenantStatus.ACTIVE
                        appliedMigrations(tenant) shouldBe tenantMigrationFiles()
                        wrappedKeys(tenant) shouldHaveSize 1
                        samlKeys(tenant) shouldHaveSize 1
                        users(tenant) shouldBe 1
                        invitedEvents(tenant) shouldHaveSize 1
                    }
                }
            }

            test("a finished step does not run again") {
                Provisioning().run {
                    val tenant = approved()
                    kms.creationDown = true
                    shouldThrowAny { deliver(tenant) }
                    heal()
                    schemas.down = true
                    migrations.down = true

                    deliver(tenant)

                    view(tenant).status shouldBe TenantStatus.ACTIVE
                }
            }

            test("a tenant stopped between the last step and activation only activates") {
                Provisioning().run {
                    val tenant = approved()
                    kms.creationDown = true
                    shouldThrowAny { deliver(tenant) }
                    heal()
                    val kekUri = "hcvault://transit/tenant-$tenant"
                    tenancy.recordProvisioningStep(tenant, "admin-invitation", kekUri)
                    kms.creationDown = true

                    deliver(tenant)

                    view(tenant).status shouldBe TenantStatus.ACTIVE
                }
            }

            test("a tenant stopped by the previous release on the keys step gets SAML keys and goes on to the invitation") {
                Provisioning().run {
                    val tenant = approved()
                    failSamlKeys()
                    shouldThrowAny { deliver(tenant) }
                    heal()
                    view(tenant).provisioningStep shouldBe "keys"
                    kms.creationDown = true

                    deliver(tenant)

                    view(tenant).status shouldBe TenantStatus.ACTIVE
                    samlKeys(tenant) shouldHaveSize 1
                    users(tenant) shouldBe 1
                }
            }

            test("a step written by a newer release stops the older one") {
                Provisioning().run {
                    val tenant = approved()
                    tenancy.startProvisioning(tenant)
                    tenancy.recordProvisioningStep(tenant, "next-release-step")

                    shouldThrow<IllegalStateException> { deliver(tenant) }.message shouldContain "next-release-step"

                    view(tenant).status shouldBe TenantStatus.PROVISIONING
                }
            }
        }

        context("repeating a step") {
            test("the KEK alias is deterministic, so a repeat finds the same KEK") {
                Provisioning().run {
                    val tenant = approved()
                    kms.afterWrap = { platform.down = true }
                    shouldThrowAny { deliver(tenant) }
                    heal()

                    deliver(tenant)

                    kms.created shouldContainExactly List(2) { "hcvault://transit/tenant-$tenant" }
                    view(tenant).kekUri shouldBe kms.created.first()
                }
            }

            test("a repeat of the SAML step keeps the first signing key") {
                Provisioning().run {
                    val tenant = approved()
                    failAfterSamlKeys()
                    shouldThrowAny { deliver(tenant) }
                    heal()
                    val first = samlKeys(tenant).single()

                    deliver(tenant)

                    samlKeys(tenant).single() shouldBe first
                }
            }

            test("a repeat keeps the first tenant key") {
                Provisioning().run {
                    val tenant = approved()
                    kms.afterWrap = { platform.down = true }
                    shouldThrowAny { deliver(tenant) }
                    heal()
                    val first = wrappedKeys(tenant).single()

                    deliver(tenant)

                    wrappedKeys(tenant).single() shouldBe first
                }
            }

            test("another delivery of a finished tenant changes nothing") {
                Provisioning().run {
                    val tenant = approved()
                    deliver(tenant)
                    val finished = view(tenant)

                    deliver(tenant)

                    view(tenant) shouldBe finished
                    kms.created shouldHaveSize 1
                }
            }

            test("a late delivery does not touch a tenant that moved on") {
                Provisioning().run {
                    val tenant = approved()
                    deliver(tenant)
                    ops.suspend(tenant, OPERATOR)

                    deliver(tenant)

                    view(tenant).status shouldBe TenantStatus.SUSPENDED
                }
            }

            test("an event of a missing tenant fails instead of finishing silently") {
                Provisioning().run {
                    shouldThrow<TenancyNotFound> { deliver(UUID.randomUUID()) }
                }
            }
        }

        context("database roles") {
            listOf("app_runtime", "worker_runtime", "idp_owner").forEach { role ->
                test("$role can enter the new tenant role") {
                    Provisioning().run {
                        val tenant = approved()

                        deliver(tenant)

                        enter(role, tenant)
                    }
                }
            }

            test("ops_runtime cannot enter the new tenant role") {
                Provisioning().run {
                    val tenant = approved()

                    deliver(tenant)

                    shouldThrow<PSQLException> { enter("ops_runtime", tenant) }.message shouldContain "permission denied"
                }
            }
        }

        context("delivery through the outbox") {
            fun Provisioning.dispatcher() =
                OutboxDispatcher(PlatformTransaction(worker), IdempotentHandler(TenantTransaction(worker)), listOf(process()))

            test("the handler declares the platform scope and listens to the approval") {
                Provisioning().run {
                    process().scope shouldBe EventScope.PLATFORM
                    process().eventType shouldBe TenancyEvents.APPROVED
                }
            }

            test("the event of an approval provisions the tenant") {
                Provisioning().run {
                    val tenant = approved()

                    dispatcher().dispatch()

                    view(tenant).status shouldBe TenantStatus.ACTIVE
                    approvalStatus() shouldBe "DONE"
                }
            }

            test("idempotency comes from the step in platform.tenants and not from processed_events") {
                Provisioning().run {
                    val tenant = approved()
                    dispatcher().dispatch()
                    sql.update(
                        "UPDATE platform.outbox SET status = 'PENDING', attempts = 0, available_at = now() WHERE event_type = ?",
                        TenancyEvents.APPROVED,
                    )

                    dispatcher().dispatch()

                    processedEvents(tenant) shouldBe 0
                    kms.created shouldHaveSize 1
                    approvalStatus() shouldBe "DONE"
                }
            }
        }

        context("the invitation mail") {
            beforeEach {
                mailpit.acceptRecipients()
                mailpit.clear()
            }

            fun Provisioning.mailing(): OutboxDispatcher {
                val sender =
                    JavaMailSenderImpl().apply {
                        host = mailpit.host
                        port = mailpit.smtpPort
                    }
                val mail = MailDispatcher(sender, MailRecipients { userId, _ -> identity.emailOf(userId) }, MailTemplates(), FROM)
                return OutboxDispatcher(
                    PlatformTransaction(worker),
                    IdempotentHandler(TenantTransaction(worker)),
                    listOf(process(), InvitationMailHandler(identity, tenancy, mail)),
                )
            }

            fun OutboxDispatcher.drain() {
                do {
                    val ran = dispatch()
                } while (ran > 0)
            }

            test("reaches the contact through the real recipients") {
                Provisioning().run {
                    val tenant = approved()

                    mailing().drain()

                    val mail = mailpit.messages().single()
                    mail.from shouldBe FROM
                    mail.to.shouldContainExactly(CONTACT)
                    mail.subject shouldBe "You are invited to Acme"
                    invitations(tenant) shouldBe 1
                }
            }

            test("carries the token in the fragment of a link to the tenant host") {
                Provisioning().run {
                    val tenant = approved()

                    mailing().drain()

                    val text = mailpit.messages().single().text
                    val link = URI(text.lineSequence().first { it.startsWith("https://") })
                    link.host shouldBe "acme.$BASE_DOMAIN"
                    link.path shouldBe "/invite"
                    link.query.shouldBeNull()
                    val token = link.fragment.removePrefix("token=")
                    val admin = inTenant(tenant) { acceptInvitation(token, Actor.Anonymous) }
                    inTenant(tenant) { user(admin) }.shouldNotBeNull().status shouldBe UserStatus.ACTIVE
                }
            }

            test("a redelivered event sends no second mail") {
                Provisioning().run {
                    approved()
                    mailing().drain()
                    sql.update("UPDATE platform.outbox SET status = 'PENDING', attempts = 0, available_at = now()")

                    mailing().drain()

                    mailpit.messages() shouldHaveSize 1
                }
            }

            test("a rejected mail keeps no invitation, and the retry sends a working link") {
                Provisioning().run {
                    val tenant = approved()
                    mailpit.rejectRecipients()
                    mailing().drain()
                    invitations(tenant) shouldBe 0

                    mailpit.acceptRecipients()
                    sql.update("UPDATE platform.outbox SET status = 'PENDING', attempts = 0, available_at = now()")
                    mailing().drain()

                    mailpit.messages() shouldHaveSize 1
                    invitations(tenant) shouldBe 1
                }
            }

            test("is sent after the contact is erased, from the encrypted address") {
                Provisioning().run {
                    val tenant = approved()
                    deliver(tenant)
                    tenancy.contact(tenant).shouldBeNull()

                    mailing().drain()

                    mailpit
                        .messages()
                        .single()
                        .to
                        .shouldContainExactly(CONTACT)
                }
            }

            test("an admin erased before delivery gets nothing and the event finishes") {
                Provisioning().run {
                    val tenant = approved()
                    deliver(tenant)
                    val admin = inTenant(tenant) { findByEmail(CONTACT) }.shouldNotBeNull()
                    eraseSoleAdmin(tenant, admin.id)

                    mailing().drain()

                    mailpit.messages().shouldBeEmpty()
                    sql.queryForList("SELECT status FROM platform.outbox", String::class.java).toSet().shouldContainExactly("DONE")
                }
            }
        }

        context("a release in progress") {
            test("a tenant created by the old jar is caught up by another run of the migrator") {
                Provisioning().run {
                    val tenant = approved()
                    val oldJar = TenantMigrationRunner(provisioner, tenantLocations = listOf(CURRENT_RELEASE))
                    val newMigrator = TenantMigrationRunner(owner, tenantLocations = listOf(CURRENT_RELEASE, NEXT_RELEASE))
                    process(oldJar).handle(event(tenant))
                    newMigrator.drift() shouldHaveSize 1

                    newMigrator.migrateAll()

                    newMigrator.drift().shouldBeEmpty()
                    newMigrator.verify()
                    appliedMigrations(tenant) shouldBe tenantMigrationFiles() + 1
                }
            }

            test("the drift names the tenant the old jar left behind") {
                Provisioning().run {
                    val tenant = approved()
                    val oldJar = TenantMigrationRunner(provisioner, tenantLocations = listOf(CURRENT_RELEASE))
                    val newMigrator = TenantMigrationRunner(owner, tenantLocations = listOf(CURRENT_RELEASE, NEXT_RELEASE))

                    process(oldJar).handle(event(tenant))

                    val drift: SchemaDrift = newMigrator.drift().single()
                    drift.schema shouldBe TenantSchema(tenant).name
                    drift.current.shouldNotBeNull() shouldNotBe drift.expected
                }
            }
        }

        test("the contact is gone from the creation request once the tenant is active, and the request stays") {
            Provisioning().run {
                val tenant = approved()

                deliver(tenant)

                tenancy.contact(tenant).shouldBeNull()
                storedContact(tenant) shouldBe mapOf("contact_ciphertext" to null, "contact_domain" to null)
            }
        }

        context("the contact of the creation request") {
            test("the service tenant from the bootstrap is provisioned the same way, with its first operator invited") {
                Provisioning().run {
                    val tenant = bootstrapped()

                    deliver(tenant)

                    view(tenant).status shouldBe TenantStatus.ACTIVE
                    entityId(tenant) shouldBe "https://ops-sso.$BASE_DOMAIN/saml/metadata"
                    inTenant(tenant) { findByEmail(CONTACT) }.shouldNotBeNull().role shouldBe UserRole.TENANT_ADMIN
                    tenancy.contact(tenant).shouldBeNull()
                    storedContact(tenant) shouldBe mapOf("contact_ciphertext" to null, "contact_domain" to null)
                }
            }

            test("a contact erased before the invitation stops the run before it, and the tenant waits") {
                Provisioning().run {
                    val tenant = approved()
                    sql.update("UPDATE platform.tenant_requests SET contact_ciphertext = NULL WHERE tenant_id = ?", tenant)

                    shouldThrow<IllegalStateException> { deliver(tenant) }.message shouldContain "no contact"

                    view(tenant).status shouldBe TenantStatus.PROVISIONING
                    view(tenant).provisioningStep shouldBe "saml-keys"
                    users(tenant) shouldBe 0
                }
            }

            test("a tenant without a creation request is not provisioned past the invitation") {
                Provisioning().run {
                    val tenant = UUID.randomUUID()
                    sql.update("INSERT INTO platform.tenants (id, name, status) VALUES (?, 'Acme', 'APPROVED')", tenant)
                    sql.update("INSERT INTO platform.tenant_domains (domain, tenant_id) VALUES (?, ?)", "legacy.$BASE_DOMAIN", tenant)

                    shouldThrow<IllegalStateException> { deliver(tenant) }

                    view(tenant).status shouldBe TenantStatus.PROVISIONING
                    view(tenant).provisioningStep shouldBe "saml-keys"
                }
            }
        }
    })

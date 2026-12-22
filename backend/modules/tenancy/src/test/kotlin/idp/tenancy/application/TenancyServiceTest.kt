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
import idp.tenancy.domain.ForbiddenRequestChange
import idp.tenancy.domain.ForbiddenTenantChange
import idp.tenancy.domain.InvalidApplication
import idp.tenancy.domain.InvalidRequest
import idp.tenancy.domain.InvalidSubdomain
import idp.tenancy.domain.PendingRequestExists
import idp.tenancy.domain.StaleEntitlements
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
import io.kotest.matchers.string.shouldMatch
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.jooq.exception.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import java.security.SecureRandom
import java.sql.Timestamp
import java.time.Duration
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

private const val BASE_DOMAIN = "idp.test"
private const val CONTACT = "admin@acme.example"
private const val MASK = "a***@acme.example"
private const val KEK = "hcvault://tenant-key"
private const val IP = "198.51.100.7"
private val OPERATOR = Actor.Operator("alice")
private val BOB = Actor.Operator("bob")
private val CAROL = Actor.Operator("carol")
private val GENERATED = Regex("t-[a-km-np-z2-9]{8}")
private const val GENERATED_ALPHABET = "abcdefghijkmnpqrstuvwxyz23456789"
private const val WAIT_SECONDS = 30L
private const val POLL_MILLIS = 20L
private val GRACE: Duration = Duration.ofDays(30)

private class RecordingAudit : AuditLog {
    val changes: MutableList<AuditRecord> = Collections.synchronizedList(mutableListOf())
    var failing = false

    @Volatile
    var onChange: () -> Unit = {}

    override fun recordChange(record: AuditRecord) {
        check(!failing) { "audit is down" }
        onChange()
        changes += record
    }

    override fun recordDenial(record: AuditRecord) = throw UnsupportedOperationException()
}

/** Draws the letters of [names] one after the other, so a test knows which subdomains the service generates. */
private class ScriptedRandom(
    vararg names: String,
) : SecureRandom() {
    private val draws = ArrayDeque(names.flatMap { name -> name.removePrefix("t-").map(GENERATED_ALPHABET::indexOf) })

    override fun nextInt(bound: Int): Int = draws.removeFirst()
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
        random: SecureRandom = SecureRandom(),
    ): TenancyService {
        val contacts = FieldCipher.platform(OpenBaoKeyManagementService(TestOpenBao.address, token), kekUri)
        return TenancyService(transaction, audit, OutboxPublisher(), contacts, BASE_DOMAIN, clock, GRACE, random)
    }

    /** An `ops` whose generated subdomains are [names], in this order. */
    fun opsGenerating(vararg names: String) = service(opsTransaction, encryptOnly, ScriptedRandom(*names))

    fun requestCreation(
        subdomain: String? = null,
        target: Entitlements = Entitlements(Plan.FREE),
        service: TenancyService = ops,
    ): UUID = service.submitCreation(TenantCreation("Acme", "CRM-1", subdomain, CONTACT, target), OPERATOR, IP)

    fun requestOf(
        id: UUID,
        required: Int = 1,
    ) = ops.request(id, required).shouldNotBeNull()

    fun count(table: String): Int? = sql.queryForObject("SELECT count(*) FROM platform.$table", Int::class.java)

    fun requestsOf(kind: String): Int? =
        sql.queryForObject("SELECT count(*) FROM platform.tenant_requests WHERE kind = ?", Int::class.java, kind)

    /** The creation request of [tenant], which links it once approved. */
    fun creationOf(tenant: UUID): UUID =
        sql.queryForObject("SELECT id FROM platform.tenant_requests WHERE tenant_id = ? AND kind = 'CREATE'", UUID::class.java, tenant)!!

    fun requestCiphertext(id: UUID): ByteArray? =
        sql.queryForObject("SELECT contact_ciphertext FROM platform.tenant_requests WHERE id = ?", ByteArray::class.java, id)

    fun waitingForLock(): Boolean =
        sql.queryForObject(
            "SELECT exists (SELECT FROM pg_locks l JOIN pg_stat_activity a ON a.pid = l.pid " +
                "WHERE NOT l.granted AND a.datname = current_database())",
            Boolean::class.java,
        ) == true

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

    /** A tenant from a creation request, approved by another operator, on FREE with a generated subdomain. */
    fun created(): UUID {
        val request = requestCreation()
        ops.approveRequest(request, BOB, 1)
        return requestOf(request).tenantId.shouldNotBeNull()
    }

    fun provisioned(tenant: UUID): UUID {
        worker.startProvisioning(tenant)
        worker.recordProvisioningStep(tenant, "keys", KEK)
        worker.activate(tenant)
        return tenant
    }

    fun active(): UUID = provisioned(created())

    fun serviceTenant(): UUID = provisioned(ops.bootstrapServiceTenant("Platform", CONTACT, OPERATOR).tenantId)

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

            test("the service tenant takes its reserved subdomain on HUB, is approved and asks worker to make it the IdP of ops") {
                Platform().run {
                    val tenant = ops.bootstrapServiceTenant("Platform", CONTACT, OPERATOR).tenantId

                    statusOf(tenant) shouldBe TenantStatus.APPROVED
                    ops.tenant(tenant).shouldNotBeNull().entitlements shouldBe Entitlements(Plan.HUB)
                    domainsOf(tenant).shouldContainExactly("ops-sso.idp.test")
                    events(tenant).shouldContainExactlyInAnyOrder(TenancyEvents.APPROVED, TenancyEvents.SERVICE_TENANT_BOOTSTRAPPED)
                    sql.queryForObject(
                        "SELECT tenant_id FROM platform.outbox WHERE event_type = ?",
                        UUID::class.java,
                        TenancyEvents.SERVICE_TENANT_BOOTSTRAPPED,
                    ) shouldBe tenant
                }
            }

            test("the bootstrap leaves a creation request approved by the CLI actor alone, without approvals") {
                Platform().run {
                    val bootstrapped = ops.bootstrapServiceTenant("Platform", CONTACT, OPERATOR)

                    requestOf(bootstrapped.requestId).run {
                        kind shouldBe "CREATE"
                        status shouldBe "APPROVED"
                        author shouldBe "alice"
                        decidedBy shouldBe "alice"
                        approvals.shouldBeEmpty()
                        tenantId shouldBe bootstrapped.tenantId
                        subdomain shouldBe "ops-sso"
                        contactDomain shouldBe "acme.example"
                        to shouldBe Entitlements(Plan.HUB)
                    }
                    count("tenant_request_approvals") shouldBe 0
                    worker.contact(bootstrapped.tenantId) shouldBe CONTACT
                }
            }

            test("the bootstrap is audited as a submitted request and an approved tenant, without the contact") {
                Platform().run {
                    val bootstrapped = ops.bootstrapServiceTenant("Platform", CONTACT, OPERATOR, IP)

                    audit.changes.shouldContainExactly(
                        AuditRecord(
                            OPERATOR,
                            "tenant.request_submitted",
                            AuditTarget.tenantRequest(bootstrapped.requestId, null),
                            IP,
                            mapOf("kind" to "CREATE"),
                        ),
                        AuditRecord(
                            OPERATOR,
                            "tenant.approved",
                            AuditTarget.tenant(bootstrapped.tenantId),
                            IP,
                            mapOf("request_id" to "${bootstrapped.requestId}", "author" to "alice"),
                        ),
                    )
                    audit.changes.toString() shouldNotContain CONTACT
                }
            }

            test("the service tenant cannot be bootstrapped twice, and the second run leaves nothing behind") {
                Platform().run {
                    ops.bootstrapServiceTenant("Platform", CONTACT, OPERATOR)

                    shouldThrow<SubdomainTaken> { ops.bootstrapServiceTenant("Platform", CONTACT, OPERATOR) }

                    count("tenants") shouldBe 1
                    count("tenant_requests") shouldBe 1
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
                    count("tenant_requests") shouldBe 0
                    count("tenants") shouldBe 0

                    val tenant = ops.bootstrapServiceTenant("Platform", CONTACT, OPERATOR).tenantId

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

        context("creation request") {
            val custom = Entitlements(Plan.FREE, setOf(Feature.CUSTOM_SUBDOMAIN, Feature.GROUPS), mapOf(Limit.MAX_USERS to 500L))

            test("without CUSTOM_SUBDOMAIN gets a generated address and creates nothing yet") {
                Platform().run {
                    val id = requestCreation()

                    val view = requestOf(id)
                    view.kind shouldBe "CREATE"
                    view.status shouldBe "PENDING"
                    view.author shouldBe "alice"
                    view.tenantId.shouldBeNull()
                    view.companyName shouldBe "Acme"
                    view.customerRef shouldBe "CRM-1"
                    view.subdomain.shouldNotBeNull() shouldMatch GENERATED
                    view.contactDomain shouldBe "acme.example"
                    view.from.shouldBeNull()
                    view.to shouldBe Entitlements(Plan.FREE)
                    view.approvals.shouldBeEmpty()
                    view.requiredApprovals shouldBe 1
                    count("tenants") shouldBe 0
                    count("tenant_domains") shouldBe 0
                }
            }

            test("without CUSTOM_SUBDOMAIN refuses a given subdomain and stores nothing") {
                Platform().run {
                    shouldThrow<InvalidRequest> { requestCreation("acme") }

                    count("tenant_requests") shouldBe 0
                    audit.changes.shouldBeEmpty()
                }
            }

            test("with CUSTOM_SUBDOMAIN in the plan or as a grant keeps the chosen subdomain") {
                Platform().run {
                    requestOf(requestCreation("acme", Entitlements(Plan.HUB))).subdomain shouldBe "acme"
                    requestOf(requestCreation("globex", custom)).subdomain shouldBe "globex"
                }
            }

            test("with CUSTOM_SUBDOMAIN refuses a missing subdomain and one outside the rules") {
                Platform().run {
                    shouldThrow<InvalidRequest> { requestCreation(null, custom) }
                    shouldThrow<InvalidSubdomain> { requestCreation("t-acme", custom) }
                    shouldThrow<InvalidSubdomain> { requestCreation("admin", custom) }

                    count("tenant_requests") shouldBe 0
                }
            }

            test("refuses a target with a grant its plan already has") {
                Platform().run {
                    shouldThrow<InvalidRequest> {
                        requestCreation("acme", Entitlements(Plan.HUB, setOf(Feature.CUSTOM_SUBDOMAIN)))
                    }

                    count("tenant_requests") shouldBe 0
                }
            }

            test("refuses the subdomain of an existing tenant") {
                Platform().run {
                    approved("acme")

                    shouldThrow<SubdomainTaken> { requestCreation("acme", custom) }
                }
            }

            test("refuses the subdomain of a pending creation, until that one is decided") {
                Platform().run {
                    val first = requestCreation("acme", custom)

                    shouldThrow<SubdomainTaken> { requestCreation("acme", custom) }

                    ops.cancelRequest(first, OPERATOR)
                    requestOf(requestCreation("acme", custom)).status shouldBe "PENDING"
                }
            }

            test("a generated address skips names that are pending or belong to a tenant") {
                Platform().run {
                    requestCreation(service = opsGenerating("t-aaaaaaaa"))
                    sql.update(
                        "INSERT INTO platform.tenant_domains (domain, tenant_id) VALUES (?, ?)",
                        "t-bbbbbbbb.$BASE_DOMAIN",
                        approved(),
                    )

                    val id = requestCreation(service = opsGenerating("t-aaaaaaaa", "t-bbbbbbbb", "t-cccccccc"))

                    requestOf(id).subdomain shouldBe "t-cccccccc"
                }
            }

            test("a generated address gives up after five taken names") {
                Platform().run {
                    requestCreation(service = opsGenerating("t-aaaaaaaa"))

                    shouldThrow<IllegalStateException> {
                        requestCreation(service = opsGenerating(*Array(5) { "t-aaaaaaaa" }, "t-bbbbbbbb"))
                    }

                    count("tenant_requests") shouldBe 1
                }
            }

            test("submitting is audited under the request, without the contact") {
                Platform().run {
                    val id = requestCreation()

                    val record = audit.changes.single()
                    record shouldBe
                        AuditRecord(
                            OPERATOR,
                            "tenant.request_submitted",
                            AuditTarget.tenantRequest(id, null),
                            IP,
                            mapOf("kind" to "CREATE"),
                        )
                    record.toString() shouldNotContain "admin@"
                }
            }

            test("seals the contact and keeps only its domain in the clear") {
                Platform().run {
                    val id = requestCreation()

                    requestCiphertext(id).shouldNotBeNull().decodeToString() shouldNotContain CONTACT
                    sql
                        .queryForMap("SELECT company_name, subdomain, contact_domain FROM platform.tenant_requests WHERE id = ?", id)
                        .toString() shouldNotContain CONTACT
                }
            }

            test("the author cannot approve it, whatever the case of the name") {
                Platform().run {
                    val id = requestCreation()

                    shouldThrow<ForbiddenRequestChange> { ops.approveRequest(id, OPERATOR, 1) }
                    shouldThrow<ForbiddenRequestChange> { ops.approveRequest(id, Actor.Operator("ALICE"), 1) }

                    requestOf(id).approvals.shouldBeEmpty()
                    count("tenants") shouldBe 0
                    actions().shouldContainExactly("tenant.request_submitted")
                }
            }

            test("an unknown request is not found") {
                Platform().run {
                    val unknown = UUID.randomUUID()

                    shouldThrow<TenantRequestNotFound> { ops.approveRequest(unknown, BOB, 1) }
                    shouldThrow<TenantRequestNotFound> { ops.rejectRequest(unknown, "no", BOB) }
                    shouldThrow<TenantRequestNotFound> { ops.cancelRequest(unknown, OPERATOR) }
                    ops.request(unknown, 1).shouldBeNull()
                }
            }

            test("one approval by another operator creates the approved tenant with its domain and entitlements") {
                Platform().run {
                    val id = requestCreation("globex", custom)

                    ops.approveRequest(id, BOB, 1, IP)

                    val view = requestOf(id)
                    view.status shouldBe "APPROVED"
                    view.decidedBy shouldBe "bob"
                    view.decidedAt.shouldNotBeNull()
                    view.approvals.map { it.operator }.shouldContainExactly("bob")
                    val tenant = view.tenantId.shouldNotBeNull()
                    val created = ops.tenant(tenant).shouldNotBeNull()
                    created.name shouldBe "Acme"
                    created.status shouldBe TenantStatus.APPROVED
                    created.entitlements shouldBe custom
                    planOf(tenant) shouldBe "FREE"
                    domainsOf(tenant).shouldContainExactly("globex.$BASE_DOMAIN")
                    events(tenant).shouldContainExactly(TenancyEvents.APPROVED)
                    sql.queryForObject(
                        "SELECT tenant_id FROM platform.outbox WHERE event_type = ?",
                        UUID::class.java,
                        TenancyEvents.APPROVED,
                    ) shouldBe tenant
                }
            }

            test("the approval and the creation are audited, the creation under the last approver with the request and its author") {
                Platform().run {
                    val id = requestCreation()
                    audit.changes.clear()

                    ops.approveRequest(id, BOB, 1, IP)

                    val tenant = requestOf(id).tenantId.shouldNotBeNull()
                    audit.changes.shouldContainExactly(
                        AuditRecord(
                            BOB,
                            "tenant.request_approved",
                            AuditTarget.tenantRequest(id, null),
                            IP,
                            mapOf("kind" to "CREATE", "approvals" to "1", "required" to "1"),
                        ),
                        AuditRecord(
                            BOB,
                            "tenant.approved",
                            AuditTarget.tenant(tenant),
                            IP,
                            mapOf("request_id" to "$id", "author" to "alice"),
                        ),
                    )
                }
            }

            test("with N = 2 the first approval creates nothing, the same operator cannot approve twice, and a second one applies it") {
                Platform().run {
                    val id = requestCreation("globex", custom)

                    ops.approveRequest(id, BOB, 2)

                    requestOf(id, 2).status shouldBe "PENDING"
                    requestOf(id, 2).requiredApprovals shouldBe 2
                    count("tenants") shouldBe 0
                    count("tenant_domains") shouldBe 0
                    count("tenant_feature_grants") shouldBe 0
                    count("tenant_limit_overrides") shouldBe 0
                    count("outbox") shouldBe 0
                    shouldThrow<ForbiddenRequestChange> { ops.approveRequest(id, Actor.Operator("Bob"), 2) }

                    ops.approveRequest(id, CAROL, 2)

                    val view = requestOf(id, 2)
                    view.status shouldBe "APPROVED"
                    view.decidedBy shouldBe "carol"
                    view.approvals.map { it.operator }.shouldContainExactly("bob", "carol")
                    ops.tenant(view.tenantId.shouldNotBeNull()).shouldNotBeNull().entitlements shouldBe custom
                    audit.changes.filter { it.action == "tenant.request_approved" }.map { it.details["approvals"] } shouldBe
                        listOf("1", "2")
                    audit.changes.last().actor shouldBe CAROL
                }
            }

            test("an approved request takes no further approval") {
                Platform().run {
                    val id = requestCreation()
                    ops.approveRequest(id, BOB, 1)

                    shouldThrow<ForbiddenRequestChange> { ops.approveRequest(id, CAROL, 1) }

                    count("tenants") shouldBe 1
                }
            }

            test("a rejection keeps its reason in the request, out of the journal, and leaves no tenant") {
                Platform().run {
                    val id = requestCreation("acme", custom)
                    ops.approveRequest(id, BOB, 2)

                    ops.rejectRequest(id, " No signed contract ", CAROL, IP)

                    val view = requestOf(id)
                    view.status shouldBe "REJECTED"
                    view.reason shouldBe "No signed contract"
                    view.decidedBy shouldBe "carol"
                    count("tenants") shouldBe 0
                    audit.changes.last() shouldBe
                        AuditRecord(CAROL, "tenant.request_rejected", AuditTarget.tenantRequest(id, null), IP, mapOf("kind" to "CREATE"))
                    shouldThrow<ForbiddenRequestChange> { ops.approveRequest(id, Actor.Operator("dave"), 2) }
                    requestOf(requestCreation("acme", custom)).status shouldBe "PENDING"
                }
            }

            test("a rejection needs a reason and another operator than the author") {
                Platform().run {
                    val id = requestCreation()

                    shouldThrow<InvalidRequest> { ops.rejectRequest(id, "  ", BOB) }
                    shouldThrow<ForbiddenRequestChange> { ops.rejectRequest(id, "Changed my mind", OPERATOR) }

                    requestOf(id).status shouldBe "PENDING"
                    actions().shouldContainExactly("tenant.request_submitted")
                }
            }

            test("only the author cancels, and a cancelled request leaves no tenant") {
                Platform().run {
                    val id = requestCreation()

                    shouldThrow<ForbiddenRequestChange> { ops.cancelRequest(id, BOB) }
                    ops.cancelRequest(id, OPERATOR, IP)

                    requestOf(id).status shouldBe "CANCELLED"
                    count("tenants") shouldBe 0
                    audit.changes.last() shouldBe
                        AuditRecord(
                            OPERATOR,
                            "tenant.request_cancelled",
                            AuditTarget.tenantRequest(id, null),
                            IP,
                            mapOf("kind" to "CREATE"),
                        )
                    shouldThrow<ForbiddenRequestChange> { ops.cancelRequest(id, OPERATOR) }
                }
            }

            test("a subdomain claimed between submit and the last approval rolls the whole approval back") {
                Platform().run {
                    val id = requestCreation("acme", custom)
                    val claimed = approved("acme")
                    audit.changes.clear()

                    shouldThrow<SubdomainTaken> { ops.approveRequest(id, BOB, 1) }

                    val view = requestOf(id)
                    view.status shouldBe "PENDING"
                    view.approvals.shouldBeEmpty()
                    view.tenantId.shouldBeNull()
                    sql.queryForObject("SELECT version FROM platform.tenant_requests WHERE id = ?", Long::class.java, id) shouldBe 0
                    sql.queryForList("SELECT id FROM platform.tenants", UUID::class.java).shouldContainExactly(claimed)
                    count("tenant_feature_grants") shouldBe 0
                    actions() shouldNotContain "tenant.approved"
                }
            }

            test("a failing audit stores neither the approval nor the tenant") {
                Platform().run {
                    val id = requestCreation()
                    audit.failing = true

                    shouldThrow<IllegalStateException> { ops.approveRequest(id, BOB, 1) }

                    audit.failing = false
                    requestOf(id).approvals.shouldBeEmpty()
                    count("tenants") shouldBe 0
                }
            }

            test("of two concurrent approvals with N = 2 one fails with a conflict, and its retry applies the request") {
                Platform().run {
                    val id = requestCreation()
                    // The first approval waits before its commit until the other waits for the row lock, so both read the same version.
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS)
                    audit.onChange = { while (!waitingForLock() && System.nanoTime() < deadline) Thread.sleep(POLL_MILLIS) }

                    val outcomes =
                        listOf(BOB, CAROL)
                            .map { operator -> CompletableFuture.supplyAsync { runCatching { ops.approveRequest(id, operator, 2) } } }
                            .map { it.get(WAIT_SECONDS, TimeUnit.SECONDS) }
                    audit.onChange = {}

                    outcomes.count { it.isSuccess } shouldBe 1
                    outcomes.mapNotNull { it.exceptionOrNull() }.single().shouldBeInstanceOf<VersionConflictException>()
                    requestOf(id, 2).status shouldBe "PENDING"
                    count("tenants") shouldBe 0

                    val loser = if (outcomes[0].isSuccess) CAROL else BOB
                    ops.approveRequest(id, loser, 2)

                    requestOf(id, 2).status shouldBe "APPROVED"
                    requestOf(id, 2).approvals.map { it.operator }.shouldContainExactlyInAnyOrder("bob", "carol")
                    count("tenants") shouldBe 1
                }
            }

            test("lists requests newest first, filtered by status") {
                Platform().run {
                    val first = requestCreation()
                    clock.offset = Duration.ofSeconds(1)
                    val second = requestCreation()
                    ops.cancelRequest(first, OPERATOR)

                    ops.requests(null, 2).map { it.id }.shouldContainExactly(second, first)
                    ops.requests("PENDING", 2).map { it.id }.shouldContainExactly(second)
                    ops.requests("CANCELLED", 2).single().requiredApprovals shouldBe 2
                    ops.requests("APPROVED", 2).shouldBeEmpty()
                    shouldThrow<InvalidRequest> { ops.requests("pending", 2) }
                }
            }
        }

        context("entitlement request") {
            val hub = Entitlements(Plan.HUB, overrides = mapOf(Limit.MAX_USERS to 1_000L))

            fun Platform.requestEntitlements(
                tenant: UUID,
                target: Entitlements = hub,
            ): UUID = ops.requestEntitlements(tenant, target, OPERATOR, IP)

            test("keeps the entitlements of now as its origin and changes nothing yet") {
                Platform().run {
                    val tenant = active()
                    val version = ops.tenant(tenant).shouldNotBeNull().version

                    val id = requestEntitlements(tenant)

                    val view = requestOf(id)
                    view.kind shouldBe "ENTITLEMENTS"
                    view.status shouldBe "PENDING"
                    view.tenantId shouldBe tenant
                    view.from shouldBe Entitlements(Plan.FREE)
                    view.to shouldBe hub
                    view.contactDomain.shouldBeNull()
                    view.subdomain.shouldBeNull()
                    worker.entitlements(tenant) shouldBe Entitlements(Plan.FREE)
                    ops.tenant(tenant).shouldNotBeNull().version shouldBe version
                    audit.changes.last() shouldBe
                        AuditRecord(
                            OPERATOR,
                            "tenant.request_submitted",
                            AuditTarget.tenantRequest(id, tenant),
                            IP,
                            mapOf("kind" to "ENTITLEMENTS"),
                        )
                }
            }

            test("one approval applies it with one version bump, one event and a record per changed item") {
                Platform().run {
                    val tenant = active()
                    ops.grantFeature(tenant, Feature.GROUPS, OPERATOR)
                    ops.overrideLimit(tenant, Limit.MAX_USERS, 7, OPERATOR)
                    val version = ops.tenant(tenant).shouldNotBeNull().version
                    val published = events(tenant)
                    val target = Entitlements(Plan.FREE, setOf(Feature.CUSTOM_SUBDOMAIN, Feature.OUTBOUND_SCIM))
                    val id = requestEntitlements(tenant, target)
                    audit.changes.clear()

                    ops.approveRequest(id, BOB, 1, IP)

                    worker.entitlements(tenant) shouldBe target
                    ops.tenant(tenant).shouldNotBeNull().version shouldBe version + 1
                    events(tenant) shouldBe published + TenancyEvents.ENTITLEMENTS_CHANGED
                    requestOf(id).status shouldBe "APPROVED"
                    val origin = mapOf("request_id" to "$id", "author" to "alice")
                    audit.changes.shouldContainExactly(
                        AuditRecord(
                            BOB,
                            "tenant.request_approved",
                            AuditTarget.tenantRequest(id, tenant),
                            IP,
                            mapOf("kind" to "ENTITLEMENTS", "approvals" to "1", "required" to "1"),
                        ),
                        AuditRecord(
                            BOB,
                            "tenant.feature_granted",
                            AuditTarget.tenant(tenant),
                            IP,
                            mapOf("feature" to "OUTBOUND_SCIM") + origin,
                        ),
                        AuditRecord(
                            BOB,
                            "tenant.feature_granted",
                            AuditTarget.tenant(tenant),
                            IP,
                            mapOf("feature" to "CUSTOM_SUBDOMAIN") + origin,
                        ),
                        AuditRecord(
                            BOB,
                            "tenant.feature_grant_revoked",
                            AuditTarget.tenant(tenant),
                            IP,
                            mapOf("feature" to "GROUPS") + origin,
                        ),
                        AuditRecord(
                            BOB,
                            "tenant.limit_override_cleared",
                            AuditTarget.tenant(tenant),
                            IP,
                            mapOf("limit" to "MAX_USERS") + origin,
                        ),
                    )
                }
            }

            test("a plan change and an override are recorded with where they came from") {
                Platform().run {
                    val tenant = active()
                    val id = requestEntitlements(tenant)
                    audit.changes.clear()

                    ops.approveRequest(id, BOB, 1)

                    planOf(tenant) shouldBe "HUB"
                    worker.entitlements(tenant) shouldBe hub
                    audit.changes.drop(1).map { it.action to it.details - "request_id" - "author" }.shouldContainExactly(
                        "tenant.plan_changed" to mapOf("from" to "FREE", "to" to "HUB"),
                        "tenant.limit_overridden" to mapOf("limit" to "MAX_USERS", "from" to "100", "to" to "1000"),
                    )
                }
            }

            test("with N = 2 the first approval changes nothing and the second applies it") {
                Platform().run {
                    val tenant = active()
                    val id = requestEntitlements(tenant)
                    val published = events(tenant)

                    ops.approveRequest(id, BOB, 2)

                    requestOf(id, 2).status shouldBe "PENDING"
                    worker.entitlements(tenant) shouldBe Entitlements(Plan.FREE)
                    events(tenant) shouldBe published

                    ops.approveRequest(id, CAROL, 2)

                    requestOf(id, 2).status shouldBe "APPROVED"
                    worker.entitlements(tenant) shouldBe hub
                    events(tenant) shouldBe published + TenancyEvents.ENTITLEMENTS_CHANGED
                    audit.changes
                        .filter { it.action == "tenant.plan_changed" }
                        .single()
                        .actor shouldBe CAROL
                }
            }

            test("entitlements changed since the submit refuse the approval as a conflict and keep it pending") {
                Platform().run {
                    val tenant = active()
                    val id = requestEntitlements(tenant)
                    ops.grantFeature(tenant, Feature.GROUPS, OPERATOR)
                    val version = ops.tenant(tenant).shouldNotBeNull().version
                    audit.changes.clear()

                    shouldThrow<StaleEntitlements> { ops.approveRequest(id, BOB, 1) }

                    val view = requestOf(id)
                    view.status shouldBe "PENDING"
                    view.approvals.shouldBeEmpty()
                    worker.entitlements(tenant) shouldBe Entitlements(Plan.FREE, setOf(Feature.GROUPS))
                    ops.tenant(tenant).shouldNotBeNull().version shouldBe version
                    actions() shouldNotContain "tenant.plan_changed"
                }
            }

            test("a target equal to the current state is refused") {
                Platform().run {
                    val tenant = active()
                    ops.grantFeature(tenant, Feature.GROUPS, OPERATOR)

                    shouldThrow<InvalidRequest> { requestEntitlements(tenant, Entitlements(Plan.FREE, setOf(Feature.GROUPS))) }

                    requestsOf("ENTITLEMENTS") shouldBe 0
                }
            }

            test("a grant its target plan already has is refused") {
                Platform().run {
                    val tenant = active()

                    shouldThrow<InvalidRequest> { requestEntitlements(tenant, Entitlements(Plan.HUB, setOf(Feature.GROUPS))) }

                    requestsOf("ENTITLEMENTS") shouldBe 0
                }
            }

            test("a second pending request of the same tenant is refused, until the first is decided") {
                Platform().run {
                    val tenant = active()
                    val first = requestEntitlements(tenant)

                    shouldThrow<PendingRequestExists> { requestEntitlements(tenant, Entitlements(Plan.FREE, setOf(Feature.GROUPS))) }

                    ops.rejectRequest(first, "Wrong plan", BOB)
                    requestOf(requestEntitlements(tenant)).status shouldBe "PENDING"
                    requestOf(requestEntitlements(active())).status shouldBe "PENDING"
                }
            }

            test("a suspended tenant may ask for a change") {
                Platform().run {
                    val tenant = active().also { ops.suspend(it, OPERATOR) }

                    ops.approveRequest(requestEntitlements(tenant), BOB, 1)

                    worker.entitlements(tenant) shouldBe hub
                }
            }

            test("the service tenant, a tenant not yet active and an offboarding tenant are refused at submit") {
                Platform().run {
                    val offboarding = active().also { ops.suspend(it, OPERATOR) }
                    ops.startOffboarding(offboarding, OPERATOR)

                    shouldThrow<ForbiddenTenantChange> { requestEntitlements(serviceTenant(), Entitlements(Plan.FREE)) }
                    shouldThrow<ForbiddenTenantChange> { requestEntitlements(approved("globex")) }
                    shouldThrow<ForbiddenTenantChange> { requestEntitlements(offboarding) }
                    shouldThrow<TenancyNotFound> { requestEntitlements(UUID.randomUUID()) }

                    requestsOf("ENTITLEMENTS") shouldBe 0
                }
            }

            test("a tenant that started offboarding after the submit refuses the approval") {
                Platform().run {
                    val tenant = active()
                    val id = requestEntitlements(tenant)
                    ops.suspend(tenant, OPERATOR)
                    ops.startOffboarding(tenant, OPERATOR)

                    shouldThrow<ForbiddenTenantChange> { ops.approveRequest(id, BOB, 1) }

                    requestOf(id).status shouldBe "PENDING"
                }
            }
        }

        context("re-invite request") {
            fun Platform.requestReinvite(
                tenant: UUID,
                contact: String = CONTACT,
            ): UUID = ops.requestReinvite(tenant, contact, OPERATOR, IP)

            fun Platform.reinviteEvents(): List<Map<String, Any?>> =
                sql.queryForList(
                    "SELECT aggregate_type, aggregate_id, tenant_id, payload::text AS payload FROM platform.outbox WHERE event_type = ?",
                    TenancyEvents.ADMIN_REINVITE_REQUESTED,
                )

            test("seals the contact, keeps its domain and publishes nothing yet") {
                Platform().run {
                    val tenant = active()

                    val id = requestReinvite(tenant)

                    val view = requestOf(id)
                    view.kind shouldBe "REINVITE"
                    view.tenantId shouldBe tenant
                    view.contactDomain shouldBe "acme.example"
                    view.from.shouldBeNull()
                    view.to.shouldBeNull()
                    requestCiphertext(id).shouldNotBeNull().decodeToString() shouldNotContain CONTACT
                    reinviteEvents().shouldBeEmpty()
                    audit.changes.last() shouldBe
                        AuditRecord(
                            OPERATOR,
                            "tenant.request_submitted",
                            AuditTarget.tenantRequest(id, tenant),
                            IP,
                            mapOf(
                                "kind" to "REINVITE",
                            ),
                        )
                }
            }

            test("one approval publishes the event under the request and audits it as a direct re-invite, with the request") {
                Platform().run {
                    val tenant = active()
                    val id = requestReinvite(tenant)
                    audit.changes.clear()

                    ops.approveRequest(id, BOB, 1, IP)

                    val event = reinviteEvents().single()
                    event["aggregate_type"] shouldBe TenancyEvents.REINVITE_AGGREGATE
                    event["aggregate_id"] shouldBe id
                    event["tenant_id"] shouldBe tenant
                    event["payload"].toString() shouldNotContain CONTACT
                    requestOf(id).status shouldBe "APPROVED"
                    audit.changes.last() shouldBe
                        AuditRecord(
                            BOB,
                            "tenant.admin_reinvite_requested",
                            AuditTarget.tenant(tenant),
                            IP,
                            mapOf("request_id" to "$id", "author" to "alice"),
                        )
                    audit.changes.toString() shouldNotContain CONTACT
                }
            }

            test("with N = 2 only the second approval publishes the event") {
                Platform().run {
                    val id = requestReinvite(active())

                    ops.approveRequest(id, BOB, 2)
                    reinviteEvents().shouldBeEmpty()

                    ops.approveRequest(id, CAROL, 2)
                    reinviteEvents().single()["aggregate_id"] shouldBe id
                }
            }

            test("two may wait for one tenant at once, and each publishes its own event") {
                Platform().run {
                    val tenant = active()
                    val first = requestReinvite(tenant)
                    val second = requestReinvite(tenant, "other@acme.example")

                    ops.approveRequest(first, BOB, 1)
                    ops.approveRequest(second, BOB, 1)

                    reinviteEvents().map { it["aggregate_id"] }.shouldContainExactlyInAnyOrder(first, second)
                }
            }

            test("a tenant that is not active, a missing tenant and a contact that is no address are refused at submit") {
                Platform().run {
                    val suspended = active().also { ops.suspend(it, OPERATOR) }

                    shouldThrow<ForbiddenTenantChange> { requestReinvite(suspended) }
                    shouldThrow<ForbiddenTenantChange> { requestReinvite(approved("globex")) }
                    shouldThrow<TenancyNotFound> { requestReinvite(UUID.randomUUID()) }
                    shouldThrow<InvalidApplication> { requestReinvite(active(), "not an address") }

                    requestsOf("REINVITE") shouldBe 0
                }
            }

            test("worker reads the contact of an approved request with the platform key, and ops cannot") {
                Platform().run {
                    val id = requestReinvite(active())

                    ops.approveRequest(id, BOB, 1)

                    worker.reinviteContact(id) shouldBe CONTACT
                    shouldThrow<DataAccessException> { ops.reinviteContact(id) }.message shouldContain "permission denied"
                }
            }

            test("a pending or rejected request, a creation request and an unknown id give worker no contact") {
                Platform().run {
                    val tenant = active()
                    val pending = requestReinvite(tenant)
                    val rejected = requestReinvite(tenant).also { ops.rejectRequest(it, "Not the customer", BOB) }

                    worker.reinviteContact(pending).shouldBeNull()
                    worker.reinviteContact(rejected).shouldBeNull()
                    worker.reinviteContact(creationOf(created())).shouldBeNull()
                    worker.reinviteContact(UUID.randomUUID()).shouldBeNull()
                }
            }

            test("once worker erases the contact, a repeated read finds none and the request stays as history") {
                Platform().run {
                    val tenant = active()
                    val id = requestReinvite(tenant)
                    ops.approveRequest(id, BOB, 1)

                    worker.eraseReinvite(id)
                    worker.eraseReinvite(id)

                    worker.reinviteContact(id).shouldBeNull()
                    requestCiphertext(id).shouldBeNull()
                    requestOf(id).run {
                        status shouldBe "APPROVED"
                        tenantId shouldBe tenant
                        contactDomain.shouldBeNull()
                    }
                }
            }

            test("a tenant suspended after the submit refuses the approval and publishes nothing") {
                Platform().run {
                    val tenant = active()
                    val id = requestReinvite(tenant)
                    ops.suspend(tenant, OPERATOR)
                    audit.changes.clear()

                    shouldThrow<ForbiddenTenantChange> { ops.approveRequest(id, BOB, 1) }

                    requestOf(id).status shouldBe "PENDING"
                    requestOf(id).approvals.shouldBeEmpty()
                    reinviteEvents().shouldBeEmpty()
                    actions() shouldNotContain "tenant.admin_reinvite_requested"
                }
            }
        }

        context("break-glass re-invite of a service tenant admin") {
            fun Platform.reinviteEvents(): List<Map<String, Any?>> =
                sql.queryForList(
                    "SELECT aggregate_type, aggregate_id, tenant_id, payload::text AS payload FROM platform.outbox WHERE event_type = ?",
                    TenancyEvents.ADMIN_REINVITE_REQUESTED,
                )

            test("leaves a re-invite approved by its author alone, publishes its event and audits it under its own action") {
                Platform().run {
                    val service = serviceTenant()
                    audit.changes.clear()

                    val id = ops.reinviteServiceTenantAdmin(CONTACT, OPERATOR, IP)

                    requestOf(id).run {
                        kind shouldBe "REINVITE"
                        status shouldBe "APPROVED"
                        author shouldBe "alice"
                        decidedBy shouldBe "alice"
                        tenantId shouldBe service
                        approvals.shouldBeEmpty()
                        contactDomain shouldBe "acme.example"
                    }
                    val event = reinviteEvents().single()
                    event["aggregate_type"] shouldBe TenancyEvents.REINVITE_AGGREGATE
                    event["aggregate_id"] shouldBe id
                    event["tenant_id"] shouldBe service
                    event["payload"].toString() shouldNotContain CONTACT
                    audit.changes.single() shouldBe
                        AuditRecord(
                            OPERATOR,
                            "tenant.service_admin_reinvited",
                            AuditTarget.tenant(service),
                            IP,
                            mapOf("request_id" to "$id"),
                        )
                    audit.changes.toString() shouldNotContain CONTACT
                    requestCiphertext(id).shouldNotBeNull().decodeToString() shouldNotContain CONTACT
                    worker.reinviteContact(id) shouldBe CONTACT
                }
            }

            test("reaches no customer tenant: without the service tenant it is refused and leaves nothing behind") {
                Platform().run {
                    active()
                    val requests = count("tenant_requests")
                    audit.changes.clear()

                    shouldThrow<ServiceTenantNotFound> { ops.reinviteServiceTenantAdmin(CONTACT, OPERATOR) }

                    count("tenant_requests") shouldBe requests
                    reinviteEvents().shouldBeEmpty()
                    audit.changes.shouldBeEmpty()
                }
            }

            test("a service tenant that is not active yet and a contact that is no address are refused") {
                Platform().run {
                    ops.bootstrapServiceTenant("Platform", CONTACT, OPERATOR)
                    audit.changes.clear()

                    shouldThrow<ForbiddenTenantChange> { ops.reinviteServiceTenantAdmin(CONTACT, OPERATOR) }
                    provisioned(sql.queryForObject("SELECT id FROM platform.tenants", UUID::class.java)!!)
                    shouldThrow<InvalidApplication> { ops.reinviteServiceTenantAdmin("not an address", OPERATOR) }

                    requestsOf("REINVITE") shouldBe 0
                    reinviteEvents().shouldBeEmpty()
                    audit.changes.shouldBeEmpty()
                }
            }
        }

        context("contact") {
            test("of an application is stored encrypted") {
                Platform().run {
                    val application = submit()

                    ciphertext(application).shouldNotBeNull().decodeToString() shouldNotContain CONTACT
                }
            }

            test("is read by worker from the creation request of the tenant, with the platform key") {
                Platform().run {
                    val tenant = created()

                    requestCiphertext(creationOf(tenant)).shouldNotBeNull().decodeToString() shouldNotContain CONTACT
                    worker.contact(tenant) shouldBe CONTACT
                }
            }

            test("of an application is masked at input, and ops cannot read the contact of a request back") {
                Platform().run {
                    val application = submit()

                    ops.application(application).shouldNotBeNull().contactMask shouldBe MASK
                    shouldThrow<DataAccessException> { ops.contact(created()) }.message shouldContain "permission denied"
                }
            }

            test("survives the approval by ops, which cannot read the ciphertext") {
                Platform().run {
                    val request = requestCreation()
                    val stored = requestCiphertext(request)

                    ops.approveRequest(request, BOB, 1)

                    val tenant = requestOf(request).tenantId.shouldNotBeNull()
                    requestCiphertext(request) shouldBe stored
                    worker.contact(tenant) shouldBe CONTACT
                }
            }

            test("is none for a tenant without an approved creation request") {
                Platform().run {
                    worker.contact(approved()).shouldBeNull()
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

            test("a ciphertext moved to another request does not decrypt") {
                Platform().run {
                    val first = created()
                    val second = created()
                    sql.update(
                        "UPDATE platform.tenant_requests SET contact_ciphertext = ? WHERE id = ?",
                        requestCiphertext(creationOf(first)),
                        creationOf(second),
                    )

                    shouldThrow<FieldDecryptionException> { worker.contact(second) }
                }
            }

            test("is erased after activation together with its domain, and the request stays as history") {
                Platform().run {
                    val tenant = active()
                    val request = creationOf(tenant)

                    sql
                        .queryForObject(
                            "SELECT contact_ciphertext IS NULL AND contact_domain IS NULL FROM platform.tenant_requests WHERE id = ?",
                            Boolean::class.java,
                            request,
                        ) shouldBe true
                    worker.contact(tenant).shouldBeNull()
                    requestOf(request).run {
                        status shouldBe "APPROVED"
                        contactDomain.shouldBeNull()
                        tenantId shouldBe tenant
                    }
                }
            }

            test("of the service tenant is read and erased the same way") {
                Platform().run {
                    val bootstrapped = ops.bootstrapServiceTenant("Platform", CONTACT, OPERATOR)
                    worker.contact(bootstrapped.tenantId) shouldBe CONTACT

                    provisioned(bootstrapped.tenantId)

                    worker.contact(bootstrapped.tenantId).shouldBeNull()
                    requestCiphertext(bootstrapped.requestId).shouldBeNull()
                }
            }

            test("stays until activation") {
                Platform().run {
                    val tenant = created()
                    worker.startProvisioning(tenant)
                    worker.recordProvisioningStep(tenant, "keys", KEK)

                    worker.contact(tenant) shouldBe CONTACT
                }
            }

            test("stays when activation is refused") {
                Platform().run {
                    val tenant = created()
                    worker.startProvisioning(tenant)

                    shouldThrow<ForbiddenTenantChange> { worker.activate(tenant) }

                    worker.contact(tenant) shouldBe CONTACT
                }
            }

            test("a tenant without a creation request is not activated") {
                Platform().run {
                    val tenant = approved()
                    worker.startProvisioning(tenant)
                    worker.recordProvisioningStep(tenant, "keys", KEK)

                    shouldThrow<TenancyNotFound> { worker.activate(tenant) }

                    statusOf(tenant) shouldBe TenantStatus.PROVISIONING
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
                    val tenant = created()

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

            test("seals the address with the KEK of the platform") {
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
        }

        context("operator address") {
            test("reaches the record of every action") {
                Platform().run {
                    ops.bootstrapServiceTenant("Platform", CONTACT, OPERATOR, IP)
                    val request = requestCreation()
                    ops.approveRequest(request, BOB, 1, IP)
                    val tenant = provisioned(requestOf(request).tenantId.shouldNotBeNull())
                    ops.suspend(tenant, OPERATOR, IP)
                    ops.resume(tenant, OPERATOR, IP)

                    audit.changes.map { it.ip }.shouldContainExactly(List(7) { IP })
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

                    val taken = domainsOf(tenant).single().shouldNotBeNull()

                    val next = requestCreation(service = opsGenerating(taken.substringBefore('.'), "t-freename"))

                    requestOf(next).subdomain shouldBe "t-freename"
                    domainsOf(tenant).shouldContainExactly(taken)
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
                    val suspended = created()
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
                    val tenant = ops.bootstrapServiceTenant("Platform", CONTACT, OPERATOR).tenantId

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
                    val tenant = ops.bootstrapServiceTenant("Platform", CONTACT, OPERATOR).tenantId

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

        context("the service marker") {
            fun Platform.isService(tenant: UUID): Boolean =
                opsTransaction.execute { dsl -> Tenants().find(dsl, tenant) }.shouldNotBeNull().service

            /** As the bootstrap before requests left it: an application of the reserved name and its domain, no request. */
            fun Platform.legacyTenant(subdomain: String): UUID {
                val id = UUID.randomUUID()
                sql.update("INSERT INTO platform.tenants (id, name, status, plan) VALUES (?, 'Platform', 'ACTIVE', 'HUB')", id)
                sql.update(
                    """
                    INSERT INTO platform.tenant_applications (id, company_name, requested_subdomain, status, tenant_id)
                    VALUES (?, 'Platform', ?, 'APPROVED', ?)
                    """,
                    UUID.randomUUID(),
                    subdomain,
                    id,
                )
                sql.update("INSERT INTO platform.tenant_domains (domain, tenant_id) VALUES (?, ?)", "$subdomain.$BASE_DOMAIN", id)
                return id
            }

            test("marks the service tenant bootstrapped through a request") {
                Platform().run {
                    isService(ops.bootstrapServiceTenant("Platform", CONTACT, OPERATOR).tenantId) shouldBe true
                }
            }

            test("marks the service tenant bootstrapped before requests, which keeps its plan") {
                Platform().run {
                    val tenant = legacyTenant("ops-sso")

                    isService(tenant) shouldBe true
                    shouldThrow<ForbiddenTenantChange> { ops.requestEntitlements(tenant, Entitlements(Plan.FREE), OPERATOR) }
                    shouldThrow<ForbiddenTenantChange> { ops.changePlan(tenant, Plan.FREE, OPERATOR) }
                }
            }

            test("does not mark a customer tenant, whatever its name starts with") {
                Platform().run {
                    isService(created()) shouldBe false
                    isService(approved()) shouldBe false
                    isService(legacyTenant("ops-ssoa")) shouldBe false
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

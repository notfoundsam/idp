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
import idp.sharedkernel.scheduling.ScheduledOutcome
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
import idp.tenancy.domain.InvalidRequest
import idp.tenancy.domain.InvalidSubdomain
import idp.tenancy.domain.PendingRequestExists
import idp.tenancy.domain.RequestNotDue
import idp.tenancy.domain.RequestNotScheduled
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
import java.time.Instant
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

private val ALL: (String, Instant) -> Boolean = { _, _ -> true }

private const val BASE_DOMAIN = "idp.test"
private const val CONTACT = "admin@acme.example"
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
private val DELAY: Duration = Duration.ofHours(24)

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
    val opsTransaction = PlatformTransaction(database.role("ops_runtime"))
    val ops = service(opsTransaction, encryptOnly)
    val worker = service(PlatformTransaction(database.role("worker_runtime")), decryptOnly)

    private fun service(
        transaction: PlatformTransaction,
        token: String,
        random: SecureRandom = SecureRandom(),
    ): TenancyService {
        val contacts = FieldCipher.platform(OpenBaoKeyManagementService(TestOpenBao.address, token), kekUri)
        return TenancyService(transaction, audit, OutboxPublisher(), contacts, BASE_DOMAIN, clock, GRACE, random, DELAY)
    }

    /** An `ops` whose generated subdomains are [names], in this order. */
    fun opsGenerating(vararg names: String) = service(opsTransaction, encryptOnly, ScriptedRandom(*names))

    fun requestCreation(
        subdomain: String? = null,
        target: Entitlements = Entitlements(Plan.FREE),
        service: TenancyService = ops,
        contact: String = CONTACT,
    ): UUID = service.submitCreation(TenantCreation("Acme", "CRM-1", subdomain, contact, target), OPERATOR, RequestChannel.API, IP)

    fun requestOf(id: UUID) = ops.request(id).shouldNotBeNull()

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

    /** A tenant from a creation request approved by another operator, with the chosen [subdomain]. */
    fun approved(subdomain: String = "acme"): UUID {
        val request = requestCreation(subdomain, Entitlements(Plan.FREE, setOf(Feature.CUSTOM_SUBDOMAIN)))
        ops.approveRequest(request, BOB, 1, counts = ALL)
        return requestOf(request).tenantId.shouldNotBeNull()
    }

    /** A tenant as the path before requests left it: a row of its own, without a creation request. */
    fun withoutRequest(
        status: TenantStatus = TenantStatus.APPROVED,
        subdomain: String? = null,
    ): UUID {
        val id = UUID.randomUUID()
        sql.update("INSERT INTO platform.tenants (id, name, status) VALUES (?, 'Other', ?)", id, status.name)
        subdomain?.let { sql.update("INSERT INTO platform.tenant_domains (domain, tenant_id) VALUES (?, ?)", "$it.$BASE_DOMAIN", id) }
        return id
    }

    /** Moves the entitlements of [tenant] through a request approved by another operator. */
    fun entitle(
        tenant: UUID,
        target: Entitlements,
    ) = ops.approveRequest(ops.requestEntitlements(tenant, target, OPERATOR, RequestChannel.API), BOB, 1, counts = ALL)

    /** A tenant from a creation request, approved by another operator, on FREE with a generated subdomain. */
    fun created(): UUID {
        val request = requestCreation()
        ops.approveRequest(request, BOB, 1, counts = ALL)
        return requestOf(request).tenantId.shouldNotBeNull()
    }

    fun provisioned(tenant: UUID): UUID {
        worker.startProvisioning(tenant)
        worker.recordProvisioningStep(tenant, "keys", KEK)
        worker.activate(tenant)
        return tenant
    }

    fun active(): UUID = provisioned(created())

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

    /** A product of the catalog, which `tenancy` knows by its id alone. */
    fun product(): UUID =
        UUID.randomUUID().also { id ->
            sql.update(
                """
                INSERT INTO platform.catalog_products (id, name, entity_id, acs_url, signing_certificates, authn_requests_signed,
                    released_attributes, signed_part, signature_algorithm, created_at)
                VALUES (?, ?, ?, 'https://wiki.test/acs', '{}', false, '{}', 'ASSERTION', 'RSA_PSS_SHA256', now())
                """,
                id,
                "Product $id",
                "https://$id.test",
            )
        }

    fun held(tenant: UUID): Map<UUID, String> =
        ops
            .tenant(tenant)
            .shouldNotBeNull()
            .products
            .associate { it.productId to it.state }

    /** Moves the products of [tenant] through a request approved by another operator, leaving its entitlements as they are. */
    fun give(
        tenant: UUID,
        products: Set<UUID>?,
        target: Entitlements = ops.tenant(tenant).shouldNotBeNull().entitlements,
    ) {
        val id = ops.requestEntitlements(tenant, target, OPERATOR, RequestChannel.API, products = products)
        ops.approveRequest(id, BOB, 1, counts = ALL)
    }
}

class TenancyServiceTest :
    FunSpec({
        context("the products of a tenant") {
            test("a tenant starts with those of its creation request, on their way") {
                Platform().run {
                    val wiki = product()
                    val creation = TenantCreation("Acme", null, null, CONTACT, Entitlements(Plan.FREE), setOf(wiki))
                    val id = ops.submitCreation(creation, OPERATOR, RequestChannel.API)
                    requestOf(id).products shouldBe setOf(wiki)
                    requestOf(id).fromProducts.shouldBeNull()
                    ops.approveRequest(id, BOB, 1, counts = ALL)

                    held(requestOf(id).tenantId.shouldNotBeNull()) shouldBe mapOf(wiki to "PENDING")
                }
            }

            test("a request about products alone adds and takes away, keeps the state of what stays, and names each in the journal") {
                Platform().run {
                    val tenant = active()
                    val (wiki, board, chat) = List(3) { product() }
                    give(tenant, setOf(wiki, board))
                    worker.recordProduct(tenant, wiki, ready = true)
                    worker.recordProduct(tenant, board, ready = false)
                    held(tenant) shouldBe mapOf(wiki to "READY", board to "CONFLICT")
                    audit.changes.clear()
                    val published = events(tenant)

                    give(tenant, setOf(wiki, chat))

                    held(tenant) shouldBe mapOf(wiki to "READY", chat to "PENDING")
                    events(tenant) shouldBe published + TenancyEvents.ENTITLEMENTS_CHANGED
                    audit.changes.filter { it.action.startsWith("tenant.product_") }.map { it.action to it.details["product"] } shouldBe
                        listOf("tenant.product_added" to "$chat", "tenant.product_removed" to "$board")
                }
            }

            test("a request that names no products keeps those the tenant holds") {
                Platform().run {
                    val tenant = active()
                    val wiki = product()
                    give(tenant, setOf(wiki))

                    give(tenant, products = null, target = Entitlements(Plan.HUB))

                    held(tenant).keys shouldBe setOf(wiki)
                    planOf(tenant) shouldBe "HUB"
                    give(tenant, emptySet())
                    held(tenant) shouldBe emptyMap()
                }
            }

            test("the same products and entitlements are no request") {
                Platform().run {
                    val tenant = active()
                    val wiki = product()
                    give(tenant, setOf(wiki))
                    shouldThrow<InvalidRequest> { give(tenant, setOf(wiki)) }
                    shouldThrow<InvalidRequest> { give(tenant, null) }
                }
            }

            test("a request goes stale when the products changed since") {
                Platform().run {
                    val tenant = active()
                    val wiki = product()
                    val id = ops.requestEntitlements(tenant, Entitlements(Plan.HUB), OPERATOR, RequestChannel.API)
                    sql.update("INSERT INTO platform.tenant_products (tenant_id, product_id) VALUES (?, ?)", tenant, wiki)

                    shouldThrow<StaleEntitlements> { ops.approveRequest(id, BOB, 1, counts = ALL) }

                    planOf(tenant) shouldBe "FREE"
                    held(tenant).keys shouldBe setOf(wiki)
                }
            }

            test("a change of a product reaches the tenants that hold it and have a schema") {
                Platform().run {
                    val wiki = product()
                    val holding = active().also { give(it, setOf(wiki)) }
                    val suspended = active().also { give(it, setOf(wiki)) }
                    ops.suspend(suspended, OPERATOR)
                    active()
                    val creation = TenantCreation("Acme", null, null, CONTACT, Entitlements(Plan.FREE), setOf(wiki))
                    ops.approveRequest(ops.submitCreation(creation, OPERATOR, RequestChannel.API), BOB, 1, counts = ALL)

                    fun announced() =
                        sql.queryForList(
                            "SELECT tenant_id FROM platform.outbox WHERE event_type = ? AND tenant_id = aggregate_id",
                            UUID::class.java,
                            TenancyEvents.PRODUCTS_CHANGED,
                        )

                    worker.announceProduct(UUID.randomUUID())
                    announced() shouldBe emptyList()
                    worker.announceProduct(wiki)
                    announced().toSet() shouldBe setOf(holding, suspended)
                    worker.heldProducts(holding) shouldBe setOf(wiki)
                }
            }

            test("a tenant that starts with products hears of them once it is active, and one without does not") {
                Platform().run {
                    val creation = TenantCreation("Acme", null, null, CONTACT, Entitlements(Plan.FREE), setOf(product()))
                    val id = ops.submitCreation(creation, OPERATOR, RequestChannel.API)
                    ops.approveRequest(id, BOB, 1, counts = ALL)
                    val tenant = requestOf(id).tenantId.shouldNotBeNull()
                    events(tenant) shouldNotContain TenancyEvents.PRODUCTS_CHANGED

                    provisioned(tenant)

                    events(tenant).last() shouldBe TenancyEvents.PRODUCTS_CHANGED
                    events(active()) shouldNotContain TenancyEvents.PRODUCTS_CHANGED
                }
            }

            test("the state of a product the tenant no longer holds is written nowhere") {
                Platform().run {
                    val tenant = active()
                    worker.recordProduct(tenant, product(), ready = true)
                    held(tenant) shouldBe emptyMap()
                }
            }
        }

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
                    val transaction = TenantTransaction(database.role("worker_runtime"))

                    TenantContext.with(TenantContext(tenant, KEK)) {
                        transaction.execute { worker.site(tenant) }
                    } shouldBe TenantSite("Acme", "acme.$BASE_DOMAIN")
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
                    view.contactMask shouldBe "***@acme.example"
                    view.from.shouldBeNull()
                    view.to shouldBe Entitlements(Plan.FREE)
                    view.approvals.shouldBeEmpty()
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

            test("refuses a blank company name and stores nothing") {
                Platform().run {
                    shouldThrow<InvalidRequest> {
                        ops.submitCreation(TenantCreation(" ", null, null, CONTACT, Entitlements(Plan.FREE)), OPERATOR, RequestChannel.API)
                    }

                    count("tenant_requests") shouldBe 0
                    audit.changes.shouldBeEmpty()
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

                    ops.cancelRequest(first, OPERATOR, RequestChannel.API)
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

                    shouldThrow<ForbiddenRequestChange> { ops.approveRequest(id, OPERATOR, 1, counts = ALL) }
                    shouldThrow<ForbiddenRequestChange> { ops.approveRequest(id, Actor.Operator("ALICE"), 1, counts = ALL) }

                    requestOf(id).approvals.shouldBeEmpty()
                    count("tenants") shouldBe 0
                    actions().shouldContainExactly("tenant.request_submitted")
                }
            }

            test("an unknown request is not found") {
                Platform().run {
                    val unknown = UUID.randomUUID()

                    shouldThrow<TenantRequestNotFound> { ops.approveRequest(unknown, BOB, 1, counts = ALL) }
                    shouldThrow<TenantRequestNotFound> { ops.rejectRequest(unknown, "no", BOB) }
                    shouldThrow<TenantRequestNotFound> { ops.cancelRequest(unknown, OPERATOR, RequestChannel.API) }
                    ops.request(unknown).shouldBeNull()
                }
            }

            test("one approval by another operator creates the approved tenant with its domain and entitlements") {
                Platform().run {
                    val id = requestCreation("globex", custom)

                    ops.approveRequest(id, BOB, 1, IP, counts = ALL)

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

            test("its approval publishes one event with the tenant and its first version") {
                Platform().run {
                    val tenant = created()

                    val event = sql.queryForMap("SELECT * FROM platform.outbox WHERE aggregate_id = ?", tenant)
                    event["event_type"] shouldBe TenancyEvents.APPROVED
                    event["aggregate_type"] shouldBe TenancyEvents.AGGREGATE
                    event["aggregate_version"] shouldBe 0L
                    event["tenant_id"] shouldBe tenant
                    event["payload"].toString() shouldBe "{}"
                }
            }

            test("the approval and the creation are audited, the creation under the last approver with the request and its author") {
                Platform().run {
                    val id = requestCreation()
                    audit.changes.clear()

                    ops.approveRequest(id, BOB, 1, IP, counts = ALL)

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

                    ops.approveRequest(id, BOB, 2, counts = ALL)

                    requestOf(id).status shouldBe "PENDING"
                    count("tenants") shouldBe 0
                    count("tenant_domains") shouldBe 0
                    count("tenant_feature_grants") shouldBe 0
                    count("tenant_limit_overrides") shouldBe 0
                    count("outbox") shouldBe 0
                    shouldThrow<ForbiddenRequestChange> { ops.approveRequest(id, Actor.Operator("Bob"), 2, counts = ALL) }

                    ops.approveRequest(id, CAROL, 2, counts = ALL)

                    val view = requestOf(id)
                    view.status shouldBe "APPROVED"
                    view.decidedBy shouldBe "carol"
                    view.approvals.map { it.operator }.shouldContainExactly("bob", "carol")
                    ops.tenant(view.tenantId.shouldNotBeNull()).shouldNotBeNull().entitlements shouldBe custom
                    audit.changes.filter { it.action == "tenant.request_approved" }.map { it.details["approvals"] } shouldBe
                        listOf("1", "2")
                    audit.changes.last().actor shouldBe CAROL
                }
            }

            test("only approvals the caller still counts apply it, so one of an operator who left is void") {
                Platform().run {
                    val id = requestCreation()
                    ops.approveRequest(id, BOB, 2, counts = ALL)
                    val bobLeft: (String, Instant) -> Boolean = { operator, _ -> operator != "bob" }

                    ops.approveRequest(id, CAROL, 2, counts = bobLeft)

                    requestOf(id).status shouldBe "PENDING"
                    count("tenants") shouldBe 0
                    audit.changes.last().details["approvals"] shouldBe "1"
                    ops.approveRequest(id, Actor.Operator("dave"), 2, counts = bobLeft)
                    requestOf(id).status shouldBe "APPROVED"
                }
            }

            test("an operator whose approval went void approves again, which renews the stored approval") {
                Platform().run {
                    val id = requestCreation()
                    ops.approveRequest(id, BOB, 2, counts = ALL)
                    val voidUntil = requestOf(id).approvals.single().approvedAt
                    val bobReenrolled: (String, Instant) -> Boolean = { _, approvedAt -> approvedAt.isAfter(voidUntil) }
                    clock.offset = Duration.ofMinutes(1)

                    ops.approveRequest(id, BOB, 2, counts = bobReenrolled)

                    requestOf(id).run {
                        status shouldBe "PENDING"
                        approvals.single().approvedAt.isAfter(voidUntil) shouldBe true
                    }
                    ops.approveRequest(id, CAROL, 2, counts = bobReenrolled)
                    requestOf(id).status shouldBe "APPROVED"
                }
            }

            test("a repeated approval applies the request once a lowered N finds it with enough approvals") {
                Platform().run {
                    val id = requestCreation()
                    ops.approveRequest(id, BOB, 2, counts = ALL)
                    audit.changes.clear()

                    ops.approveRequest(id, BOB, 1, IP, counts = ALL)

                    requestOf(id).run {
                        status shouldBe "APPROVED"
                        approvals.map { it.operator }.shouldContainExactly("bob")
                    }
                    count("tenants") shouldBe 1
                    audit.changes.first() shouldBe
                        AuditRecord(
                            BOB,
                            "tenant.request_approved",
                            AuditTarget.tenantRequest(id, null),
                            IP,
                            mapOf("kind" to "CREATE", "approvals" to "1", "required" to "1"),
                        )
                }
            }

            test("an approved request takes no further approval") {
                Platform().run {
                    val id = requestCreation()
                    ops.approveRequest(id, BOB, 1, counts = ALL)

                    shouldThrow<ForbiddenRequestChange> { ops.approveRequest(id, CAROL, 1, counts = ALL) }

                    count("tenants") shouldBe 1
                }
            }

            test("a rejection keeps its reason in the request, out of the journal, and leaves no tenant") {
                Platform().run {
                    val id = requestCreation("acme", custom)
                    ops.approveRequest(id, BOB, 2, counts = ALL)

                    ops.rejectRequest(id, " No signed contract ", CAROL, IP)

                    val view = requestOf(id)
                    view.status shouldBe "REJECTED"
                    view.reason shouldBe "No signed contract"
                    view.toString() shouldNotContain "signed contract"
                    view.decidedBy shouldBe "carol"
                    view.contactMask.shouldBeNull()
                    requestCiphertext(id).shouldBeNull()
                    count("tenants") shouldBe 0
                    audit.changes.last() shouldBe
                        AuditRecord(CAROL, "tenant.request_rejected", AuditTarget.tenantRequest(id, null), IP, mapOf("kind" to "CREATE"))
                    shouldThrow<ForbiddenRequestChange> { ops.approveRequest(id, Actor.Operator("dave"), 2, counts = ALL) }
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

                    shouldThrow<ForbiddenRequestChange> { ops.cancelRequest(id, BOB, RequestChannel.API) }
                    ops.cancelRequest(id, OPERATOR, RequestChannel.API, IP)

                    requestOf(id).status shouldBe "CANCELLED"
                    requestOf(id).contactMask.shouldBeNull()
                    requestCiphertext(id).shouldBeNull()
                    count("tenants") shouldBe 0
                    audit.changes.last() shouldBe
                        AuditRecord(
                            OPERATOR,
                            "tenant.request_cancelled",
                            AuditTarget.tenantRequest(id, null),
                            IP,
                            mapOf("kind" to "CREATE"),
                        )
                    shouldThrow<ForbiddenRequestChange> { ops.cancelRequest(id, OPERATOR, RequestChannel.API) }
                }
            }

            test("any run of the CLI cancels what another run submitted, and the journal names each run") {
                Platform().run {
                    val first = Actor.Operator("arn:aws:sts::123456789012:assumed-role/idp-cli/0123456789abcdef")
                    val later = Actor.Operator("arn:aws:sts::123456789012:assumed-role/idp-cli/fedcba9876543210")
                    val tenant = active()
                    val ofCli = ops.requestReinvite(tenant, CONTACT, first, RequestChannel.CLI)
                    val ofApi = ops.requestReinvite(tenant, CONTACT, OPERATOR, RequestChannel.API)

                    shouldThrow<ForbiddenRequestChange> { ops.cancelRequest(ofCli, BOB, RequestChannel.API) }
                    shouldThrow<ForbiddenRequestChange> { ops.cancelRequest(ofApi, later, RequestChannel.CLI) }
                    ops.cancelRequest(ofCli, later, RequestChannel.CLI)

                    requestOf(ofCli).status shouldBe "CANCELLED"
                    requestOf(ofCli).author shouldBe first.name
                    requestOf(ofCli).decidedBy shouldBe later.name
                    requestOf(ofApi).status shouldBe "PENDING"
                    audit.changes.filter { it.target == AuditTarget.tenantRequest(ofCli, tenant) }.map { it.action to it.actor } shouldBe
                        listOf("tenant.request_submitted" to first, "tenant.request_cancelled" to later)
                }
            }

            test("a subdomain claimed between submit and the last approval rolls the whole approval back") {
                Platform().run {
                    val id = requestCreation("acme", custom)
                    val claimed = withoutRequest(TenantStatus.ACTIVE, "acme")
                    audit.changes.clear()

                    shouldThrow<SubdomainTaken> { ops.approveRequest(id, BOB, 1, counts = ALL) }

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

                    shouldThrow<IllegalStateException> { ops.approveRequest(id, BOB, 1, counts = ALL) }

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
                            .map { operator ->
                                CompletableFuture.supplyAsync { runCatching { ops.approveRequest(id, operator, 2, counts = ALL) } }
                            }.map { it.get(WAIT_SECONDS, TimeUnit.SECONDS) }
                    audit.onChange = {}

                    outcomes.count { it.isSuccess } shouldBe 1
                    outcomes.mapNotNull { it.exceptionOrNull() }.single().shouldBeInstanceOf<VersionConflictException>()
                    requestOf(id).status shouldBe "PENDING"
                    count("tenants") shouldBe 0

                    val loser = if (outcomes[0].isSuccess) CAROL else BOB
                    ops.approveRequest(id, loser, 2, counts = ALL)

                    requestOf(id).status shouldBe "APPROVED"
                    requestOf(id).approvals.map { it.operator }.shouldContainExactlyInAnyOrder("bob", "carol")
                    count("tenants") shouldBe 1
                }
            }

            test("lists requests newest first, filtered by status") {
                Platform().run {
                    val first = requestCreation()
                    clock.offset = Duration.ofSeconds(1)
                    val second = requestCreation()
                    ops.cancelRequest(first, OPERATOR, RequestChannel.API)

                    fun listed(status: String?) = ops.requests(status, limit = 10).requests.map { it.id }
                    listed(null).shouldContainExactly(second, first)
                    listed("PENDING").shouldContainExactly(second)
                    listed("CANCELLED").shouldContainExactly(first)
                    listed("APPROVED").shouldBeEmpty()
                    shouldThrow<InvalidRequest> { listed("pending") }
                }
            }

            test("every request that waits is on the first page, and the decided ones go on page by page") {
                Platform().run {
                    fun at(seconds: Long): UUID {
                        clock.offset = Duration.ofSeconds(seconds)
                        return requestCreation()
                    }
                    val scheduled = at(0)
                    sql.update(
                        "UPDATE platform.tenant_requests SET kind = 'REINVITE', status = 'SCHEDULED', tenant_id = ?, " +
                            "effective_at = now() WHERE id = ?",
                        withoutRequest(),
                        scheduled,
                    )
                    val pending = listOf(at(1), at(2))
                    val decided = (3L..5L).map { at(it) }.onEach { ops.cancelRequest(it, OPERATOR, RequestChannel.API) }

                    val first = ops.requests(null, limit = 2)
                    first.requests.map { it.id } shouldBe listOf(decided[2], decided[1], pending[1], pending[0], scheduled)
                    val second = ops.requests(null, limit = 2, first.next.shouldNotBeNull())
                    second.requests.map { it.id } shouldBe listOf(decided[0])
                    second.next.shouldBeNull()
                    ops.requests("PENDING", limit = 1).run {
                        requests.map { it.id } shouldBe pending.reversed()
                        next.shouldBeNull()
                    }
                }
            }
        }

        context("the list of tenants") {
            fun Platform.listed(
                filter: TenantFilter = TenantFilter(),
                limit: Int = 50,
                before: ListedCursor? = null,
            ) = ops.tenants(filter, limit, before)

            fun Platform.tenant(
                name: String,
                subdomain: String?,
                status: TenantStatus = TenantStatus.ACTIVE,
                plan: Plan = Plan.FREE,
                age: Int = 0,
            ): UUID =
                withoutRequest(status, subdomain).also {
                    val set = "name = ?, plan = ?, created_at = '2026-12-01T10:00:00.123456Z'::timestamptz - make_interval(secs => ?)"
                    sql.update("UPDATE platform.tenants SET $set WHERE id = ?", name, plan.name, age, it)
                }

            test("shows each tenant with its address, plan and products, the newest first") {
                Platform().run {
                    val product = product()
                    val older = active().also { give(it, setOf(product), Entitlements(Plan.HUB)) }
                    sql.update("UPDATE platform.tenants SET created_at = now() - interval '1 day' WHERE id = ?", older)
                    val newer = withoutRequest()

                    val (first, second) = listed()

                    first.id shouldBe newer
                    first.address.shouldBeNull()
                    first.products.shouldBeEmpty()
                    second.id shouldBe older
                    second.name shouldBe "Acme"
                    second.address shouldBe domainsOf(older).single()
                    second.address shouldBe ops.address(older)
                    second.status shouldBe TenantStatus.ACTIVE
                    second.plan shouldBe Plan.HUB
                    second.products.map { it.productId } shouldBe listOf(product)
                }
            }

            test("goes on after the last tenant of a page, also when several are of one moment") {
                Platform().run {
                    val all = listOf(0, 1, 1, 1, 2).mapIndexed { index, age -> tenant("T$index", "t$index", age = age) }

                    val pages = mutableListOf(listed(limit = 2))
                    while (pages.last().isNotEmpty()) {
                        pages += listed(limit = 2, before = pages.last().last().let { ListedCursor(it.createdAt, it.id) })
                    }

                    pages.map { it.size } shouldBe listOf(2, 2, 1, 0)
                    pages.flatten().map { it.id }.run {
                        first() shouldBe all.first()
                        last() shouldBe all.last()
                        shouldContainExactlyInAnyOrder(all)
                    }
                }
            }

            test("finds a tenant by a part of its name or subdomain and by its address") {
                Platform().run {
                    val acme = tenant("Größe & Söhne 100%", "acme")
                    val globex = tenant("Globex", "t-5cqphrx2")
                    val nameless = tenant("A/S Under_score", null)

                    fun found(text: String) = listed(TenantFilter(text)).map { it.id }
                    found("größe") shouldBe listOf(acme)
                    found("CME") shouldBe listOf(acme)
                    found("  5CQ ") shouldBe listOf(globex)
                    found("t-5cqphrx2.$BASE_DOMAIN") shouldBe listOf(globex)
                    found("https://t-5cqphrx2.$BASE_DOMAIN/console/") shouldBe listOf(globex)
                    found("A/S") shouldBe listOf(nameless)
                    found("%") shouldBe listOf(acme)
                    found("_") shouldBe listOf(nameless)
                    found("https://").shouldBeEmpty()
                    found(BASE_DOMAIN).shouldBeEmpty()
                    found(" ") shouldHaveSize 3
                }
            }

            test("keeps those of the wanted statuses and plan") {
                Platform().run {
                    val active = tenant("Active", "active")
                    val hub = tenant("Hub", "hub", TenantStatus.SUSPENDED, Plan.HUB, age = 1)
                    tenant("Leaving", "leaving", TenantStatus.OFFBOARDING, age = 2)

                    fun kept(filter: TenantFilter) = listed(filter).map { it.id }
                    kept(TenantFilter(statuses = setOf(TenantStatus.ACTIVE, TenantStatus.SUSPENDED))) shouldBe listOf(active, hub)
                    kept(TenantFilter(plan = Plan.HUB)) shouldBe listOf(hub)
                    kept(TenantFilter("active", setOf(TenantStatus.SUSPENDED))).shouldBeEmpty()
                }
            }

            test("refuses a search that is too long or holds control characters") {
                Platform().run {
                    listOf("a".repeat(201), "a\u0000b").forEach { shouldThrow<InvalidRequest> { listed(TenantFilter(it)) } }
                    listed(TenantFilter("a".repeat(200))).shouldBeEmpty()
                }
            }
        }

        context("entitlement request") {
            val hub = Entitlements(Plan.HUB, overrides = mapOf(Limit.MAX_USERS to 1_000L))

            fun Platform.requestEntitlements(
                tenant: UUID,
                target: Entitlements = hub,
            ): UUID = ops.requestEntitlements(tenant, target, OPERATOR, RequestChannel.API, IP)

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
                    view.contactMask.shouldBeNull()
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
                    entitle(tenant, Entitlements(Plan.FREE, setOf(Feature.GROUPS), mapOf(Limit.MAX_USERS to 7L)))
                    val version = ops.tenant(tenant).shouldNotBeNull().version
                    val published = events(tenant)
                    val target = Entitlements(Plan.FREE, setOf(Feature.CUSTOM_SUBDOMAIN, Feature.OUTBOUND_SCIM))
                    val id = requestEntitlements(tenant, target)
                    audit.changes.clear()

                    ops.approveRequest(id, BOB, 1, IP, counts = ALL)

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

                    ops.approveRequest(id, BOB, 1, counts = ALL)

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

                    ops.approveRequest(id, BOB, 2, counts = ALL)

                    requestOf(id).status shouldBe "PENDING"
                    worker.entitlements(tenant) shouldBe Entitlements(Plan.FREE)
                    events(tenant) shouldBe published

                    ops.approveRequest(id, CAROL, 2, counts = ALL)

                    requestOf(id).status shouldBe "APPROVED"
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
                    sql.update("INSERT INTO platform.tenant_feature_grants (tenant_id, feature) VALUES (?, 'GROUPS')", tenant)
                    val version = ops.tenant(tenant).shouldNotBeNull().version
                    audit.changes.clear()

                    shouldThrow<StaleEntitlements> { ops.approveRequest(id, BOB, 1, counts = ALL) }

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
                    entitle(tenant, Entitlements(Plan.FREE, setOf(Feature.GROUPS)))

                    shouldThrow<InvalidRequest> { requestEntitlements(tenant, Entitlements(Plan.FREE, setOf(Feature.GROUPS))) }

                    requestsOf("ENTITLEMENTS") shouldBe 1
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

                    ops.approveRequest(requestEntitlements(tenant), BOB, 1, counts = ALL)

                    worker.entitlements(tenant) shouldBe hub
                }
            }

            test("a tenant not yet active and an offboarding tenant are refused at submit") {
                Platform().run {
                    val offboarding = active().also { ops.suspend(it, OPERATOR) }
                    ops.startOffboarding(offboarding, OPERATOR)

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

                    shouldThrow<ForbiddenTenantChange> { ops.approveRequest(id, BOB, 1, counts = ALL) }

                    requestOf(id).status shouldBe "PENDING"
                }
            }
        }

        context("re-invite request") {
            fun Platform.requestReinvite(
                tenant: UUID,
                contact: String = CONTACT,
            ): UUID = ops.requestReinvite(tenant, contact, OPERATOR, RequestChannel.API, IP)

            fun Platform.reinviteEvents(): List<Map<String, Any?>> =
                sql.queryForList(
                    "SELECT aggregate_type, aggregate_id, tenant_id, payload::text AS payload FROM platform.outbox WHERE event_type = ?",
                    TenancyEvents.ADMIN_REINVITE_REQUESTED,
                )

            fun Platform.dueEvent(id: UUID): Map<String, Any?> =
                sql.queryForMap(
                    "SELECT aggregate_type, aggregate_version, tenant_id, available_at FROM platform.outbox " +
                        "WHERE event_type = ? AND aggregate_id = ?",
                    TenancyEvents.REQUEST_DUE,
                    id,
                )

            /** What `worker` does once the due event of [id] arrives: the version is the one the last approval left. */
            fun Platform.applyDue(
                id: UUID,
                counts: (String, Instant) -> Boolean = ALL,
                required: Int = 1,
            ): ScheduledOutcome =
                worker.applyScheduledReinvite(id, (dueEvent(id)["aggregate_version"] as Number).toLong(), required, counts)

            fun Platform.due() {
                clock.offset = clock.offset.plus(DELAY).plusSeconds(1)
            }

            /** Submitted, approved by another operator and applied by `worker` once due. */
            fun Platform.applied(tenant: UUID): UUID =
                requestReinvite(tenant).also {
                    ops.approveRequest(it, BOB, 1, counts = ALL)
                    due()
                    applyDue(it) shouldBe ScheduledOutcome.APPLIED
                }

            fun Platform.scheduled(tenant: UUID): UUID = requestReinvite(tenant).also { ops.approveRequest(it, BOB, 1, counts = ALL) }

            test("seals the contact, keeps its domain and publishes nothing yet") {
                Platform().run {
                    val tenant = active()

                    val id = requestReinvite(tenant)

                    val view = requestOf(id)
                    view.kind shouldBe "REINVITE"
                    view.tenantId shouldBe tenant
                    view.contactMask shouldBe "***@acme.example"
                    view.from.shouldBeNull()
                    view.to.shouldBeNull()
                    view.effectiveAt.shouldBeNull()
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

            test("the last approval schedules it for the delay later and publishes its due event, and nothing reaches the tenant") {
                Platform().run {
                    val tenant = active()
                    val id = requestReinvite(tenant)
                    audit.changes.clear()

                    ops.approveRequest(id, BOB, 1, IP, counts = ALL)

                    val effectiveAt = requestOf(id).effectiveAt.shouldNotBeNull()
                    requestOf(id).run {
                        status shouldBe "SCHEDULED"
                        effectiveAt shouldBe decidedAt.shouldNotBeNull().plus(DELAY)
                        decidedBy shouldBe "bob"
                        contactMask shouldBe "***@acme.example"
                    }
                    requestCiphertext(id).shouldNotBeNull()
                    reinviteEvents().shouldBeEmpty()
                    dueEvent(id).run {
                        get("aggregate_type") shouldBe TenancyEvents.REQUEST_AGGREGATE
                        get("aggregate_version") shouldBe 1L
                        get("tenant_id").shouldBeNull()
                        (get("available_at") as Timestamp).toInstant() shouldBe effectiveAt
                    }
                    actions() shouldContainExactly listOf("tenant.request_approved", "tenant.request_scheduled")
                    audit.changes.last() shouldBe
                        AuditRecord(
                            BOB,
                            "tenant.request_scheduled",
                            AuditTarget.tenantRequest(id, tenant),
                            IP,
                            mapOf("kind" to "REINVITE", "effective_at" to "$effectiveAt"),
                        )
                }
            }

            test("worker applies it once due: the event under the request, and a direct re-invite in the journal, by worker") {
                Platform().run {
                    val tenant = active()
                    val id = scheduled(tenant)
                    audit.changes.clear()
                    due()

                    applyDue(id) shouldBe ScheduledOutcome.APPLIED

                    val event = reinviteEvents().single()
                    event["aggregate_type"] shouldBe TenancyEvents.REINVITE_AGGREGATE
                    event["aggregate_id"] shouldBe id
                    event["tenant_id"] shouldBe tenant
                    event["payload"].toString() shouldNotContain CONTACT
                    requestOf(id).status shouldBe "APPROVED"
                    requestOf(id).decidedBy shouldBe "bob"
                    audit.changes.single() shouldBe
                        AuditRecord(
                            BOB,
                            "tenant.admin_reinvite_requested",
                            AuditTarget.tenant(tenant),
                            null,
                            mapOf("request_id" to "$id", "author" to "alice", "applied_by" to "worker"),
                        )
                    audit.changes.toString() shouldNotContain CONTACT
                }
            }

            test("an event delivered before its time is refused, to be retried, and changes nothing") {
                Platform().run {
                    val id = scheduled(active())
                    clock.offset = clock.offset.plus(DELAY).minusSeconds(1)

                    shouldThrow<RequestNotDue> { applyDue(id) }

                    requestOf(id).status shouldBe "SCHEDULED"
                    reinviteEvents().shouldBeEmpty()
                    due()
                    applyDue(id) shouldBe ScheduledOutcome.APPLIED
                }
            }

            test("a redelivery after the apply does nothing") {
                Platform().run {
                    val id = applied(active())
                    audit.changes.clear()

                    applyDue(id) shouldBe ScheduledOutcome.SKIPPED

                    reinviteEvents() shouldHaveSize 1
                    audit.changes.shouldBeEmpty()
                }
            }

            test("approvals voided meanwhile fail it for good, erase the contact and record why under the last approver") {
                Platform().run {
                    val tenant = active()
                    val id = scheduled(tenant)
                    audit.changes.clear()
                    due()

                    applyDue(id, counts = { _, _ -> false }) shouldBe ScheduledOutcome.FAILED

                    val failure = "Request $id holds 0 of the 1 approvals it needs"
                    requestOf(id).run {
                        status shouldBe "FAILED"
                        this.failure shouldBe failure
                        contactMask.shouldBeNull()
                    }
                    requestCiphertext(id).shouldBeNull()
                    reinviteEvents().shouldBeEmpty()
                    audit.changes.single() shouldBe
                        AuditRecord(
                            BOB,
                            "tenant.request_failed",
                            AuditTarget.tenantRequest(id, tenant),
                            null,
                            mapOf("kind" to "REINVITE", "failure" to failure, "applied_by" to "worker"),
                        )
                    applyDue(id) shouldBe ScheduledOutcome.SKIPPED
                }
            }

            test("the number of approvals is the one of the apply, counted again") {
                Platform().run {
                    val id = scheduled(active())
                    due()

                    applyDue(id, required = 2) shouldBe ScheduledOutcome.FAILED

                    requestOf(id).failure shouldBe "Request $id holds 1 of the 2 approvals it needs"
                }
            }

            test("a tenant suspended meanwhile fails it, and nothing reaches the tenant") {
                Platform().run {
                    val tenant = active()
                    val id = scheduled(tenant)
                    ops.suspend(tenant, OPERATOR)
                    due()

                    applyDue(id) shouldBe ScheduledOutcome.FAILED

                    requestOf(id).failure shouldBe "A tenant in SUSPENDED takes no new admin"
                    requestCiphertext(id).shouldBeNull()
                    reinviteEvents().shouldBeEmpty()
                    worker.reinviteContact(id, tenant).shouldBeNull()
                }
            }

            test("any other error goes back to be retried and leaves it scheduled") {
                Platform().run {
                    val id = scheduled(active())
                    due()
                    audit.failing = true

                    shouldThrow<IllegalStateException> { applyDue(id) }

                    audit.failing = false
                    requestOf(id).status shouldBe "SCHEDULED"
                    reinviteEvents().shouldBeEmpty()
                    applyDue(id) shouldBe ScheduledOutcome.APPLIED
                }
            }

            test("worker asks for the approvals in the order of their operators' names, so a caller holding each row holds them in order") {
                Platform().run {
                    val id = requestReinvite(active())
                    listOf("zed", "amy", "max").forEach { ops.approveRequest(id, Actor.Operator(it), 3, counts = ALL) }
                    due()
                    val asked = mutableListOf<String>()

                    applyDue(id, { name, _ -> asked.add(name) }, required = 3) shouldBe ScheduledOutcome.APPLIED

                    asked shouldContainExactly listOf("amy", "max", "zed")
                }
            }

            test("an event of another version finds nothing to do") {
                Platform().run {
                    val id = scheduled(active())
                    due()

                    worker.applyScheduledReinvite(id, 0, 1, ALL) shouldBe ScheduledOutcome.SKIPPED
                    worker.applyScheduledReinvite(UUID.randomUUID(), 1, 1, ALL) shouldBe ScheduledOutcome.SKIPPED

                    requestOf(id).status shouldBe "SCHEDULED"
                }
            }

            test("with N = 2 only the second approval schedules it") {
                Platform().run {
                    val id = requestReinvite(active())

                    ops.approveRequest(id, BOB, 2, counts = ALL)
                    requestOf(id).status shouldBe "PENDING"

                    ops.approveRequest(id, CAROL, 2, counts = ALL)
                    requestOf(id).status shouldBe "SCHEDULED"
                    dueEvent(id)["aggregate_version"] shouldBe 2L
                }
            }

            test("two may wait for one tenant at once, and each publishes its own event") {
                Platform().run {
                    val tenant = active()
                    val first = scheduled(tenant)
                    val second = requestReinvite(tenant, "other@acme.example").also { ops.approveRequest(it, BOB, 1, counts = ALL) }
                    due()

                    applyDue(first)
                    applyDue(second)

                    reinviteEvents().map { it["aggregate_id"] }.shouldContainExactlyInAnyOrder(first, second)
                }
            }

            test("a tenant that is not active, a missing tenant and a contact that is no address are refused at submit") {
                Platform().run {
                    val suspended = active().also { ops.suspend(it, OPERATOR) }

                    shouldThrow<ForbiddenTenantChange> { requestReinvite(suspended) }
                    shouldThrow<ForbiddenTenantChange> { requestReinvite(approved("globex")) }
                    shouldThrow<TenancyNotFound> { requestReinvite(UUID.randomUUID()) }
                    shouldThrow<InvalidRequest> { requestReinvite(active(), "not an address") }

                    requestsOf("REINVITE") shouldBe 0
                }
            }

            test("worker reads the contact of an applied request with the platform key, and ops cannot") {
                Platform().run {
                    val tenant = active()
                    val id = applied(tenant)

                    worker.reinviteContact(id, tenant) shouldBe CONTACT
                    shouldThrow<DataAccessException> { ops.reinviteContact(id, tenant) }.message shouldContain "permission denied"
                }
            }

            test("an applied request read for another tenant is refused") {
                Platform().run {
                    val id = applied(active())

                    shouldThrow<IllegalStateException> { worker.reinviteContact(id, UUID.randomUUID()) }
                }
            }

            test("a pending, scheduled, vetoed or rejected request, a creation request and an unknown id give worker no contact") {
                Platform().run {
                    val tenant = active()
                    val pending = requestReinvite(tenant)
                    val scheduled = scheduled(tenant)
                    val vetoed = scheduled(tenant).also { ops.vetoRequest(it, "Not the customer", CAROL) }
                    val rejected = requestReinvite(tenant).also { ops.rejectRequest(it, "Not the customer", BOB) }
                    val cancelled = requestReinvite(tenant).also { ops.cancelRequest(it, OPERATOR, RequestChannel.API) }

                    requestCiphertext(pending).shouldNotBeNull()
                    requestCiphertext(scheduled).shouldNotBeNull()
                    requestCiphertext(vetoed).shouldBeNull()
                    requestCiphertext(rejected).shouldBeNull()
                    requestCiphertext(cancelled).shouldBeNull()
                    listOf(pending, scheduled, vetoed, rejected).forEach { worker.reinviteContact(it, tenant).shouldBeNull() }
                    val created = created()
                    worker.reinviteContact(creationOf(created), created).shouldBeNull()
                    worker.reinviteContact(UUID.randomUUID(), tenant).shouldBeNull()
                }
            }

            test("once worker erases the contact, a repeated read finds none and the request stays as history") {
                Platform().run {
                    val tenant = active()
                    val id = applied(tenant)

                    worker.eraseReinvite(id)
                    worker.eraseReinvite(id)

                    worker.reinviteContact(id, tenant).shouldBeNull()
                    requestCiphertext(id).shouldBeNull()
                    requestOf(id).run {
                        status shouldBe "APPROVED"
                        tenantId shouldBe tenant
                        contactMask.shouldBeNull()
                    }
                }
            }

            test("a tenant suspended after the submit refuses the last approval and schedules nothing") {
                Platform().run {
                    val tenant = active()
                    val id = requestReinvite(tenant)
                    ops.suspend(tenant, OPERATOR)
                    audit.changes.clear()

                    shouldThrow<ForbiddenTenantChange> { ops.approveRequest(id, BOB, 1, counts = ALL) }

                    requestOf(id).status shouldBe "PENDING"
                    requestOf(id).approvals.shouldBeEmpty()
                    reinviteEvents().shouldBeEmpty()
                    sql.queryForObject(
                        "SELECT count(*) FROM platform.outbox WHERE event_type = ?",
                        Int::class.java,
                        TenancyEvents.REQUEST_DUE,
                    ) shouldBe 0
                    actions().shouldBeEmpty()
                }
            }

            test("each fact of a re-invite publishes one alert outside any tenant, naming the tenant's host and never the contact") {
                Platform().run {
                    val tenant = active()
                    val host = domainsOf(tenant).single()
                    val applied = scheduled(tenant)
                    val effectiveAt = requestOf(applied).effectiveAt.shouldNotBeNull()
                    val vetoed = scheduled(tenant)
                    ops.vetoRequest(vetoed, "wrong address", CAROL)
                    due()
                    applyDue(applied) shouldBe ScheduledOutcome.APPLIED
                    val failed = scheduled(tenant)
                    due()
                    applyDue(failed, counts = { _, _ -> false }) shouldBe ScheduledOutcome.FAILED

                    val alerts =
                        sql.queryForList(
                            """
                            SELECT aggregate_type, aggregate_id, tenant_id, payload->>'fact' AS fact, (payload->>'id')::uuid AS id,
                                payload->>'kind' AS kind, payload->>'tenant' AS tenant, payload->>'author' AS author,
                                payload->>'by' AS by, payload->>'effectiveAt' AS effective_at, payload::text AS payload
                            FROM platform.outbox WHERE event_type = ? ORDER BY created_at, aggregate_version
                            """,
                            TenancyEvents.REQUEST_ALERT,
                        )
                    alerts.map { listOf(it["fact"], it["id"], it["by"]) } shouldContainExactly
                        listOf(
                            listOf("SCHEDULED", applied, "bob"),
                            listOf("SCHEDULED", vetoed, "bob"),
                            listOf("VETOED", vetoed, "carol"),
                            listOf("APPLIED", applied, null),
                            listOf("SCHEDULED", failed, "bob"),
                            listOf("FAILED", failed, null),
                        )
                    alerts.forEach {
                        it["aggregate_type"] shouldBe TenancyEvents.REQUEST_AGGREGATE
                        it["aggregate_id"] shouldBe it["id"]
                        it["tenant_id"].shouldBeNull()
                        it["kind"] shouldBe "REINVITE"
                        it["tenant"] shouldBe host
                        it["author"] shouldBe "alice"
                        it["payload"].toString() shouldNotContain CONTACT
                        it["payload"].toString() shouldNotContain "@"
                    }
                    Instant.parse(alerts.first()["effective_at"] as String) shouldBe effectiveAt
                }
            }

            test("creations, entitlement changes, submitting, rejecting and cancelling publish no alert") {
                Platform().run {
                    val tenant = active()
                    entitle(tenant, Entitlements(Plan.HUB))
                    ops.rejectRequest(requestReinvite(tenant), "no", BOB)
                    ops.cancelRequest(requestReinvite(tenant), OPERATOR, RequestChannel.API)
                    requestReinvite(tenant)

                    sql.queryForObject(
                        "SELECT count(*) FROM platform.outbox WHERE event_type = ?",
                        Int::class.java,
                        TenancyEvents.REQUEST_ALERT,
                    ) shouldBe 0
                }
            }

            context("veto") {
                test("any operator vetoes a scheduled re-invite: the reason stays in the request, the contact goes, the journal says who") {
                    Platform().run {
                        val tenant = active()
                        val id = scheduled(tenant)
                        audit.changes.clear()

                        ops.vetoRequest(id, "  wrong address ", CAROL, IP)

                        requestOf(id).run {
                            status shouldBe "VETOED"
                            vetoedBy shouldBe "carol"
                            vetoedAt.shouldNotBeNull().shouldBeBetween(decidedAt.shouldNotBeNull(), clock.instant())
                            vetoReason shouldBe "wrong address"
                            decidedBy shouldBe "bob"
                            contactMask.shouldBeNull()
                        }
                        requestCiphertext(id).shouldBeNull()
                        audit.changes.single() shouldBe
                            AuditRecord(
                                CAROL,
                                "tenant.request_vetoed",
                                AuditTarget.tenantRequest(id, tenant),
                                IP,
                                mapOf(
                                    "kind" to "REINVITE",
                                ),
                            )
                        audit.changes.toString() shouldNotContain "wrong address"
                    }
                }

                test("its author and its approver may veto too, past its time as well, and the due event then does nothing") {
                    Platform().run {
                        val tenant = active()
                        val byAuthor = scheduled(tenant)
                        val byApprover = scheduled(tenant)
                        due()

                        ops.vetoRequest(byAuthor, "no", OPERATOR)
                        ops.vetoRequest(byApprover, "no", BOB)

                        listOf(byAuthor, byApprover).forEach {
                            requestOf(it).status shouldBe "VETOED"
                            applyDue(it) shouldBe ScheduledOutcome.SKIPPED
                        }
                        reinviteEvents().shouldBeEmpty()
                    }
                }

                test("a request that is not scheduled is not vetoed") {
                    Platform().run {
                        val tenant = active()
                        val pending = requestReinvite(tenant)
                        val applied = applied(tenant)
                        val vetoed = scheduled(tenant).also { ops.vetoRequest(it, "no", CAROL) }
                        val creation = requestCreation()

                        listOf(pending, applied, vetoed, creation).forEach { id ->
                            val status = requestOf(id).status
                            shouldThrow<RequestNotScheduled> { ops.vetoRequest(id, "late", CAROL) }
                            requestOf(id).status shouldBe status
                        }
                        shouldThrow<TenantRequestNotFound> { ops.vetoRequest(UUID.randomUUID(), "no", CAROL) }
                        requestCiphertext(pending).shouldNotBeNull()
                    }
                }

                test("a reason needs 1 to 500 characters") {
                    Platform().run {
                        val id = scheduled(active())

                        listOf("", "  ", "r".repeat(501)).forEach { shouldThrow<InvalidRequest> { ops.vetoRequest(id, it, CAROL) } }

                        requestOf(id).status shouldBe "SCHEDULED"
                        ops.vetoRequest(id, "r".repeat(500), CAROL)
                        requestOf(id).vetoReason?.length shouldBe 500
                    }
                }

                test("of a veto and an apply at once the first wins, and the other waits for it") {
                    Platform().run {
                        val id = scheduled(active())
                        due()
                        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS)
                        lateinit var apply: CompletableFuture<ScheduledOutcome>
                        audit.onChange = {
                            audit.onChange = {}
                            apply = CompletableFuture.supplyAsync { applyDue(id) }
                            while (!waitingForLock() && System.nanoTime() < deadline) Thread.sleep(POLL_MILLIS)
                        }

                        ops.vetoRequest(id, "no", CAROL)

                        apply.get(WAIT_SECONDS, TimeUnit.SECONDS) shouldBe ScheduledOutcome.SKIPPED
                        requestOf(id).status shouldBe "VETOED"
                        reinviteEvents().shouldBeEmpty()
                    }
                }

                test("a veto that comes after the apply is refused") {
                    Platform().run {
                        val id = scheduled(active())
                        due()
                        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS)
                        lateinit var veto: CompletableFuture<Result<Unit>>
                        audit.onChange = {
                            audit.onChange = {}
                            veto = CompletableFuture.supplyAsync { runCatching { ops.vetoRequest(id, "no", CAROL) } }
                            while (!waitingForLock() && System.nanoTime() < deadline) Thread.sleep(POLL_MILLIS)
                        }

                        applyDue(id) shouldBe ScheduledOutcome.APPLIED

                        veto.get(WAIT_SECONDS, TimeUnit.SECONDS).exceptionOrNull().shouldBeInstanceOf<RequestNotScheduled>()
                        requestOf(id).status shouldBe "APPROVED"
                    }
                }
            }
        }

        context("contact") {
            test("is read by worker from the creation request of the tenant, with the platform key") {
                Platform().run {
                    val tenant = created()

                    requestCiphertext(creationOf(tenant)).shouldNotBeNull().decodeToString() shouldNotContain CONTACT
                    worker.contact(tenant) shouldBe CONTACT
                }
            }

            test("cannot be read back by ops") {
                Platform().run {
                    shouldThrow<DataAccessException> { ops.contact(created()) }.message shouldContain "permission denied"
                }
            }

            test("survives the approval by ops, which cannot read the ciphertext") {
                Platform().run {
                    val request = requestCreation()
                    val stored = requestCiphertext(request)

                    ops.approveRequest(request, BOB, 1, counts = ALL)

                    val tenant = requestOf(request).tenantId.shouldNotBeNull()
                    requestCiphertext(request) shouldBe stored
                    worker.contact(tenant) shouldBe CONTACT
                }
            }

            test("is none for a tenant without an approved creation request") {
                Platform().run {
                    worker.contact(withoutRequest()).shouldBeNull()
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
                        shouldThrow<InvalidRequest> { requestCreation(contact = contact) }

                        count("tenant_requests") shouldBe 0
                    }
                }
            }

            test("a rejected contact does not appear in the error") {
                Platform().run {
                    shouldThrow<InvalidRequest> { requestCreation(contact = "secret-person") }.message shouldNotContain "secret-person"
                }
            }

            test("a ciphertext moved to another request does not decrypt") {
                Platform().run {
                    val first = created()
                    val second = created()
                    val trigger = "TRIGGER tenant_requests_contact_erased_only"
                    sql.update("ALTER TABLE platform.tenant_requests DISABLE $trigger")
                    try {
                        sql.update(
                            "UPDATE platform.tenant_requests SET contact_ciphertext = ? WHERE id = ?",
                            requestCiphertext(creationOf(first)),
                            creationOf(second),
                        )
                    } finally {
                        sql.update("ALTER TABLE platform.tenant_requests ENABLE $trigger")
                    }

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
                        contactMask.shouldBeNull()
                        tenantId shouldBe tenant
                    }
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
                    val tenant = withoutRequest()
                    worker.startProvisioning(tenant)
                    worker.recordProvisioningStep(tenant, "keys", KEK)

                    shouldThrow<TenancyNotFound> { worker.activate(tenant) }

                    statusOf(tenant) shouldBe TenantStatus.PROVISIONING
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

                    worker.tenant(tenant).shouldNotBeNull().version shouldBe 2
                }
            }

            test("a tenant still requested, as the path before requests stored it, cannot start") {
                Platform().run {
                    val tenant = withoutRequest(TenantStatus.REQUESTED)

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
                    events(tenant).takeLast(2) shouldBe listOf(TenancyEvents.SUSPENDED, TenancyEvents.RESUMED)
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

        context("operator address") {
            test("reaches the record of every action") {
                Platform().run {
                    val request = requestCreation()
                    ops.approveRequest(request, BOB, 1, IP, counts = ALL)
                    val tenant = provisioned(requestOf(request).tenantId.shouldNotBeNull())
                    ops.suspend(tenant, OPERATOR, IP)
                    ops.resume(tenant, OPERATOR, IP)

                    audit.changes.map { it.ip }.shouldContainExactly(List(5) { IP })
                }
            }

            test("is absent when the action came from no address") {
                Platform().run {
                    ops.submitCreation(TenantCreation("Acme", null, null, CONTACT, Entitlements(Plan.FREE)), OPERATOR, RequestChannel.API)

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
            test("a new tenant starts on the plan of its request") {
                Platform().run {
                    val tenant = created()

                    planOf(tenant) shouldBe "FREE"
                    worker.entitlements(tenant) shouldBe Entitlements(Plan.FREE)
                }
            }

            test("the view of a tenant carries its entitlements") {
                Platform().run {
                    val tenant = active()
                    val target = Entitlements(Plan.HUB, overrides = mapOf(Limit.MAX_USERS to 500L))

                    entitle(tenant, target)

                    ops.tenant(tenant).shouldNotBeNull().entitlements shouldBe target
                }
            }

            test("a downgrade goes back to FREE") {
                Platform().run {
                    val tenant = active()
                    entitle(tenant, Entitlements(Plan.HUB))

                    entitle(tenant, Entitlements(Plan.FREE))

                    worker.entitlements(tenant) shouldBe Entitlements(Plan.FREE)
                    planOf(tenant) shouldBe "FREE"
                }
            }

            test("a tenant that loses CUSTOM_SUBDOMAIN keeps its chosen subdomain") {
                Platform().run {
                    val tenant = provisioned(approved("acme"))

                    entitle(tenant, Entitlements(Plan.FREE))

                    worker.entitlements(tenant).has(Feature.CUSTOM_SUBDOMAIN) shouldBe false
                    domainsOf(tenant).shouldContainExactly("acme.$BASE_DOMAIN")
                    worker.site(tenant).shouldNotBeNull().host shouldBe "acme.$BASE_DOMAIN"
                }
            }

            test("an override of an unlimited plan records where it came from") {
                Platform().run {
                    val tenant = active()
                    entitle(tenant, Entitlements(Plan.HUB))

                    entitle(tenant, Entitlements(Plan.HUB, overrides = mapOf(Limit.MAX_USERS to 1_000L)))

                    audit.changes.last().details - "request_id" - "author" shouldBe
                        mapOf("limit" to "MAX_USERS", "from" to "unlimited", "to" to "1000")
                }
            }

            test("a failing audit stores neither the approval nor the change") {
                Platform().run {
                    val tenant = active()
                    val id = ops.requestEntitlements(tenant, Entitlements(Plan.FREE, setOf(Feature.GROUPS)), OPERATOR, RequestChannel.API)
                    audit.failing = true

                    shouldThrow<IllegalStateException> { ops.approveRequest(id, BOB, 1, counts = ALL) }

                    audit.failing = false
                    requestOf(id).approvals.shouldBeEmpty()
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

                    entitle(tenant, Entitlements(Plan.FREE, setOf(Feature.GROUPS)))
                    worker.entitlements(tenant) shouldBe Entitlements(Plan.FREE, setOf(Feature.GROUPS))
                    entitle(tenant, Entitlements(Plan.FREE, overrides = mapOf(Limit.MAX_USERS to 7L)))
                    entitle(tenant, Entitlements(Plan.FREE))

                    sql.queryForList("SELECT feature FROM platform.tenant_feature_grants", String::class.java) shouldBe listOf("TELEPATHY")
                    sql.queryForList("SELECT limit_name FROM platform.tenant_limit_overrides", String::class.java) shouldBe
                        listOf("MAX_PLANETS")
                }
            }

            test("are read from inside a tenant transaction, whose role cannot see platform") {
                Platform().run {
                    val tenant = active()
                    entitle(tenant, Entitlements(Plan.FREE, setOf(Feature.GROUPS)))
                    TenantSchemaFactory(owner).create(tenant)
                    val transaction = TenantTransaction(database.role("worker_runtime"))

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

        context("a tenant left at ops-sso") {
            test("is an ordinary tenant whose plan changes through a request") {
                Platform().run {
                    val tenant = UUID.randomUUID()
                    sql.update("INSERT INTO platform.tenants (id, name, status, plan) VALUES (?, 'Platform', 'ACTIVE', 'HUB')", tenant)
                    sql.update("INSERT INTO platform.tenant_domains (domain, tenant_id) VALUES (?, ?)", "ops-sso.$BASE_DOMAIN", tenant)

                    entitle(tenant, Entitlements(Plan.FREE))

                    planOf(tenant) shouldBe "FREE"
                    worker.entitlements(tenant) shouldBe Entitlements(Plan.FREE)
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
                    entitle(tenant, Entitlements(Plan.HUB))
                    val before = stale.entitlements
                    stale.replaceEntitlements(Entitlements(Plan.FREE, setOf(Feature.GROUPS)))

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
                worker.contact(UUID.randomUUID()).shouldBeNull()
            }
        }
    })

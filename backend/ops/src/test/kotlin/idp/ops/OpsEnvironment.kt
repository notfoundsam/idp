package idp.ops

import idp.audience.operator.OperatorSecurityConfig
import idp.audit.application.OperatorAuditService
import idp.catalog.application.CatalogService
import idp.operators.application.ApprovalRules
import idp.operators.application.OperatorChangesService
import idp.operators.application.OperatorEmailDomains
import idp.operators.application.OperatorsService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.crypto.FieldCipher
import idp.sharedkernel.crypto.adapter.OpenBaoKeyManagementService
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.scheduling.ScheduledOutcome
import idp.sharedkernel.security.Principal
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.testing.MovableClock
import idp.sharedkernel.testing.TestDatabase
import idp.sharedkernel.testing.TestDatabaseTokens
import idp.sharedkernel.testing.TestOpenBao
import idp.sharedkernel.testing.awaitLockWaits
import idp.sharedkernel.testing.deployed
import idp.tenancy.application.TenancyService
import org.springframework.boot.SpringApplication
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.context.ApplicationContextInitializer
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.jdbc.core.JdbcTemplate
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpHeaders
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

const val CONTACT = "admin@acme.example"
const val REQUEST_MASK = "***@acme.example"

/** The only domain of `idp.ops.operator-email-domains` in the tests. */
const val OPERATOR_DOMAIN = "platform.example"

/** The operator of the tests, who requests what [APPROVER_EMAIL] approves. */
const val OPERATOR_EMAIL = "operator@$OPERATOR_DOMAIN"
const val OPERATOR_NAME = "Olga Operator"

/** The second operator of the tests, who approves what [OPERATOR_EMAIL] requests. */
const val APPROVER_EMAIL = "approver@platform.example"
const val APPROVER_NAME = "Abe Approver"
const val OPS_HOST = "ops.idp.test"
const val SESSION_COOKIE = "__Host-ops-session"
const val CSRF_COOKIE = "__Host-csrf"
const val CSRF_HEADER = "X-CSRF-Token"

/** Working hours that never close, so only a test of the window depends on the clock. */
val ALWAYS_OPEN =
    arrayOf(
        "--OPS_WORKING_HOURS_ZONE=UTC",
        "--OPS_WORKING_HOURS_START=00:00",
        "--OPS_WORKING_HOURS_END=24:00",
        "--OPS_WORKING_HOURS_DAYS=MON-SUN",
    )

/** [base] with each setting of [extra] in place of its own, since Spring would join the two with a comma. */
fun replaced(
    base: Array<String>,
    vararg extra: String,
): Array<String> {
    val names = extra.map { it.substringBefore('=') }.toSet()
    return base.filterNot { it.substringBefore('=') in names }.toTypedArray() + extra
}

/**
 * The delay of `idp.ops.change-delay` in the tests: short, so [OpsEnvironment.applyDue] moves the clock by at most this much, and a
 * session never ends on the way.
 */
val CHANGE_DELAY: Duration = Duration.ofSeconds(1)

/**
 * So many approvals that the break-glass always finds too few operators, and adds whoever a test needs, and no cap on approvers, so a
 * test makes as many as it needs.
 */
private val NO_QUORUM = ApprovalRules(Int.MAX_VALUE - 1, Int.MAX_VALUE, Duration.ZERO)

/** The rules of `worker`, which match those [OpsEnvironment.start] gives `ops`. */
private val WORKER_RULES = ApprovalRules(1, 5, Duration.ofDays(30))
private const val WAIT_SECONDS = 30L

/** An operator invited as the break-glass would, with the token of the link `worker` would mail. Not a data class: it holds a token. */
class InvitedOperator(
    val id: UUID,
    val token: String,
)

/**
 * A migrated database of its own and a platform KEK that the token of `ops` may only encrypt with, as in production. Operators come
 * from the break-glass on the owner's connection, with links as `worker` issues them, and log in with passkeys of their own.
 */
class OpsEnvironment {
    val database = TestDatabase.migrated()
    val owner = database.owner()
    val sql = JdbcTemplate(owner)
    val root = OpenBaoKeyManagementService(TestOpenBao.address, TestOpenBao.TOKEN)
    private val keyName = "platform-${UUID.randomUUID()}"
    val platformKekUri = root.createKey(keyName)

    /** The clock of [start] and of the operators added here, so a test reaches the end of a challenge or a session. */
    val clock = MovableClock()

    private val encryptOnly =
        TestOpenBao.tokenWithPolicy(
            "encrypt-$keyName",
            """
            path "transit/keys/$keyName" { capabilities = ["read"] }
            path "transit/encrypt/$keyName" { capabilities = ["update"] }
            """,
        )

    init {
        database.role("ops_runtime")
    }

    private val operators = PlatformTransaction(owner).let { OperatorsService(it, OperatorAuditService(it), clock) }

    private val changes =
        PlatformTransaction(
            owner,
        ).let {
            OperatorChangesService(
                it,
                OperatorAuditService(it),
                OutboxPublisher(clock),
                OperatorEmailDomains(listOf(OPERATOR_DOMAIN)),
                NO_QUORUM,
                CHANGE_DELAY,
                clock,
            )
        }

    private val workerPlatform = PlatformTransaction(database.role("worker_runtime"))

    /** The service of `worker` under [rules], on its role, which applies what `ops` scheduled. */
    private fun worker(rules: ApprovalRules = WORKER_RULES) =
        OperatorChangesService(
            workerPlatform,
            OperatorAuditService(workerPlatform),
            OutboxPublisher(clock),
            OperatorEmailDomains(listOf(OPERATOR_DOMAIN)),
            rules,
            CHANGE_DELAY,
            clock,
        )

    /** The re-invites of `worker`, on its role, which counts approvals by the rule of `operators` and records in the operator journal. */
    private val workerTenancy =
        TenancyService(
            workerPlatform,
            OperatorAuditService(workerPlatform),
            OutboxPublisher(clock),
            FieldCipher.platform(root, platformKekUri),
            "idp.test",
            clock,
            changeDelay = CHANGE_DELAY,
        )

    /** The changes of the catalog `worker` applies, on its role. */
    private val workerCatalog =
        CatalogService(
            workerPlatform,
            OperatorAuditService(workerPlatform),
            OutboxPublisher(clock),
            requiredApprovals = 1,
            CHANGE_DELAY,
            clock,
        )

    private val workerOperators = OperatorsService(workerPlatform, OperatorAuditService(workerPlatform), clock)

    val settings =
        arrayOf(
            "--DB_URL=${database.runtimeUrl}",
            "--DB_USERNAME=ops_runtime",
            "--DB_PASSWORD=ops_runtime",
            "--TENANTS_BASE_DOMAIN=idp.test",
            "--KMS_NEW_KEYS=hcvault",
            "--PLATFORM_KEK_URI=$platformKekUri",
            "--OPENBAO_ADDRESS=${TestOpenBao.address}",
            "--OPENBAO_TOKEN=$encryptOnly",
            "--OPS_OPERATOR_EMAIL_DOMAINS=$OPERATOR_DOMAIN",
            "--OPS_APPROVER_GRANT_COOLDOWN=P30D",
            "--OPS_CHANGE_DELAY=$CHANGE_DELAY",
            *ALWAYS_OPEN,
        )

    private val server = settings + arrayOf("--server.port=0", "--management.server.port=0", "--OPS_ENVIRONMENT_LABEL=test")

    val arguments = server + "--SERVER_TLS_ENABLED=false"

    /** [arguments] with TLS on both ports, the default, which the deployed profiles demand. */
    val tlsArguments: Array<String> = server

    /**
     * `ops` on [arguments] with [clock] in place of the system clock. A setting in [extra] replaces the one of [arguments], since
     * Spring would join the two with a comma.
     */
    fun start(vararg extra: String): ConfigurableApplicationContext =
        SpringApplicationBuilder(OpsApplication::class.java)
            .initializers(
                ApplicationContextInitializer<ConfigurableApplicationContext> { it.beanFactory.registerSingleton("clock", clock) },
            ).run(*replaced(arguments, *extra))

    /** `ops` under a deployed profile, with the login to the database it has in AWS. */
    fun runDeployed(
        profile: String,
        vararg arguments: String,
    ): ConfigurableApplicationContext =
        SpringApplication(OpsApplication::class.java, TestDatabaseTokens::class.java)
            .run(*arguments, *database.deployed(), "--spring.profiles.active=$profile")

    /** Moves [clock] to [instant], which then runs on with the time. */
    fun moveTo(instant: Instant) {
        clock.offset = Duration.between(Instant.now(), instant)
    }

    /**
     * What `worker` does once the delay of the scheduled change [id] ran out: [clock] moves on to its `effective_at` if it is not there
     * yet, and the change applies under the settings of `worker`, by default those of [start].
     */
    fun applyDue(
        id: UUID,
        rules: ApprovalRules = WORKER_RULES,
    ): ScheduledOutcome {
        val (version, effectiveAt) =
            sql
                .queryForObject("SELECT version, effective_at FROM platform.operator_changes WHERE id = ? AND status = 'SCHEDULED'", {
                    row,
                    _,
                    ->
                    row.getLong("version") to row.getTimestamp("effective_at").toInstant()
                }, id)!!
        val ahead = Duration.between(clock.instant(), effectiveAt)
        if (!ahead.isNegative) clock.offset = clock.offset.plus(ahead).plusNanos(1_000)
        return worker(rules).applyScheduled(id, version)
    }

    /** As [applyDue], for a change of the catalog. */
    fun applyDueCatalogChange(id: UUID): ScheduledOutcome {
        val (version, effectiveAt) =
            sql.queryForObject("SELECT version, effective_at FROM platform.catalog_changes WHERE id = ? AND status = 'SCHEDULED'", {
                row,
                _,
                ->
                row.getLong("version") to row.getTimestamp("effective_at").toInstant()
            }, id)!!
        val ahead = Duration.between(clock.instant(), effectiveAt)
        if (!ahead.isNegative) clock.offset = clock.offset.plus(ahead).plusNanos(1_000)
        return workerCatalog.applyScheduled(id, version, workerOperators::holdsApproval)
    }

    /** What `worker` does with an event that asks it to apply change [id] at [version], whatever became of the change since. */
    fun deliverDue(
        id: UUID,
        version: Long,
    ): ScheduledOutcome = worker().applyScheduled(id, version)

    /**
     * What `worker` does once the delay of the scheduled re-invite [id] ran out: [clock] moves on to its `effective_at` if it is not
     * there yet, and the request applies under [requiredApprovals], by default the setting of [start].
     */
    fun applyDueRequest(
        id: UUID,
        requiredApprovals: Int = 1,
    ): ScheduledOutcome {
        val (version, effectiveAt) =
            sql.queryForObject("SELECT version, effective_at FROM platform.tenant_requests WHERE id = ? AND status = 'SCHEDULED'", {
                row,
                _,
                ->
                row.getLong("version") to row.getTimestamp("effective_at").toInstant()
            }, id)!!
        val ahead = Duration.between(clock.instant(), effectiveAt)
        if (!ahead.isNegative) clock.offset = clock.offset.plus(ahead).plusNanos(1_000)
        return deliverDueRequest(id, version, requiredApprovals)
    }

    /** What `worker` does with an event that asks it to apply request [id] at [version], whatever became of the request since. */
    fun deliverDueRequest(
        id: UUID,
        version: Long,
        requiredApprovals: Int = 1,
    ): ScheduledOutcome = workerTenancy.applyScheduledReinvite(id, version, requiredApprovals, workerOperators::holdsApproval)

    /** An approver unless [approver] says otherwise, so the operators of a test approve what the others submit. */
    fun invite(
        email: String,
        displayName: String = email,
        approver: Boolean = true,
    ): InvitedOperator {
        val id = changes.breakGlassAdd(displayName, email, Actor.Operator("test"))
        if (approver) grantApprover(id)
        return InvitedOperator(id, checkNotNull(operators.issueEnrolment(id)).token)
    }

    fun grantApprover(operator: UUID) = changes.breakGlassGrantApprover(operator, Actor.Operator("test"))

    /** Removed as an operator change would leave it: no longer an approver, and every session ends at its next request. */
    fun removeDirectly(operator: UUID) {
        sql.update(
            "UPDATE platform.operators SET status = 'REMOVED', approver = false, approver_since = NULL, version = version + 1 WHERE id = ?",
            operator,
        )
    }

    /** Takes the flag as a removal or a revocation would. */
    fun revokeApprover(operator: UUID) {
        sql.update("UPDATE platform.operators SET approver = false, approver_since = NULL, version = version + 1 WHERE id = ?", operator)
    }

    /** Another link of the same invitation, as a second delivery of the mail would bring. */
    fun anotherLink(operator: UUID): String = checkNotNull(operators.issueEnrolment(operator)).token

    fun reenrol(operator: UUID) = changes.breakGlassReenrol(operator, Actor.Operator("test"))

    /** A browser of an operator who enrolled a passkey and logged in with it, an approver unless [approver] says otherwise. */
    fun signedIn(
        port: String?,
        email: String = "${UUID.randomUUID()}@platform.example",
        displayName: String = email,
        approver: Boolean = true,
    ): OpsClient {
        val client = OpsClient(port)
        val operator = invite(email, displayName, approver)
        check(client.enrol(operator.token).status == 204) { "Enrolling $email failed" }
        check(client.login().status == 200) { "Logging in $email failed" }
        return client
    }

    /** A session of an active operator, as a browser would hand it to the bus, for a test that dispatches without one. */
    fun operatorSession(
        email: String = "${UUID.randomUUID()}@platform.example",
        approver: Boolean = true,
    ): Principal {
        val id = invite(email, approver = approver).id
        sql.update("UPDATE platform.operators SET status = 'ACTIVE', invited_until = NULL WHERE id = ?", id)
        return Principal(Actor.Operator(id.toString()), OperatorSecurityConfig.OPERATOR, clock.instant())
    }

    /**
     * Runs [call] while a transaction that ends every session of [operator] is still open, as a removed passkey does, and commits
     * it only once [call] waits for the operator's row. Fails if [call] never waits.
     */
    fun <T> whileSessionsEnd(
        operator: UUID,
        call: () -> T,
    ): T =
        owner.connection.use { held ->
            held.autoCommit = false
            held.prepareStatement("UPDATE platform.operators SET sessions_valid_after = ?, version = version + 1 WHERE id = ?").use {
                it.setTimestamp(1, Timestamp.from(clock.instant()))
                it.setObject(2, operator)
                it.executeUpdate()
            }
            val answer = CompletableFuture.supplyAsync(call)
            val waited = sql.awaitLockWaits { answer.isDone }
            held.commit()
            check(waited) { "The call never waited for the row of operator $operator" }
            answer.get(WAIT_SECONDS, TimeUnit.SECONDS)
        }

    /** Runs [block] while a transaction of its own holds the row of [operator] FOR SHARE, as an approval by that operator does. */
    fun <T> whileShared(
        operator: UUID,
        block: () -> T,
    ): T =
        owner.connection.use { held ->
            held.autoCommit = false
            held.prepareStatement("SELECT id FROM platform.operators WHERE id = ? FOR SHARE").use {
                it.setObject(1, operator)
                it.executeQuery().close()
            }
            try {
                block()
            } finally {
                held.commit()
            }
        }

    /** Waits until [count] sessions wait for a lock, or [done] holds. Fails if neither happens in time. */
    fun awaitLockWaits(
        count: Int,
        done: () -> Boolean = { false },
    ) {
        check(sql.awaitLockWaits(count, done) || done()) { "Fewer than $count sessions ever waited for a lock" }
    }

    fun audit(): List<Map<String, Any?>> = sql.queryForList("SELECT * FROM platform.operator_audit ORDER BY occurred_at, id")

    fun events(tenant: UUID): List<String?> =
        sql.queryForList("SELECT event_type FROM platform.outbox WHERE aggregate_id = ?", String::class.java, tenant)
}

class OpsResponse(
    val status: Int,
    val body: String,
    private val headers: HttpHeaders,
) {
    fun json(): JsonNode = JsonMapper().readTree(body)

    fun header(name: String): String? = headers.firstValue(name).orElse(null)

    fun cookie(name: String): String? = headers.allValues("Set-Cookie").firstOrNull { it.startsWith("$name=") }

    fun headers(name: String): List<String> = headers.allValues(name)
}

/**
 * A browser of `ops`: it names the host of `ops` as Traefik would, keeps the cookies it is given and echoes the CSRF cookie on a
 * call that changes something, as the operator UI will.
 */
class OpsClient(
    private val port: String?,
    private val host: String = OPS_HOST,
) {
    private val http = HttpClient.newHttpClient()
    val cookies = mutableMapOf<String, String>()

    /** The passkey of this browser, which it enrols and logs in with. */
    val passkey = OperatorPasskey()

    /** The operator this browser logged in as last. */
    lateinit var operator: UUID

    fun get(path: String) = send(request(path).GET())

    fun trace(path: String) = send(request(path).method("TRACE", HttpRequest.BodyPublishers.noBody()))

    fun delete(path: String) = send(unsafe(request(path)).DELETE())

    fun post(
        path: String,
        body: String? = null,
    ) = withBody("POST", path, body)

    private fun withBody(
        method: String,
        path: String,
        body: String?,
    ) = send(
        unsafe(request(path))
            .header("Content-Type", "application/json")
            .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody()),
    )

    /** Asks for the options of [token] and answers them with [passkey], as the enrolment page does. */
    fun enrol(
        token: String,
        label: String? = null,
        device: OperatorPasskey = passkey,
    ): OpsResponse {
        val options = post("/api/enrolment/options", """{"token":"$token"}""")
        check(options.status == 200) { "The enrolment options answered ${options.status}" }
        return post("/api/enrolment", device.attestation(token, options.json(), label))
    }

    fun login(device: OperatorPasskey = passkey): OpsResponse {
        val options = post("/api/session/options")
        check(options.status == 200) { "The login options answered ${options.status}" }
        return post("/api/session", device.assertion(options.json())).also {
            if (it.status == 200) operator = UUID.fromString(it.json().get("id").asString())
        }
    }

    /** Asks for the options of a new passkey and answers them with [device], as the passkey page does. */
    fun addPasskey(
        device: OperatorPasskey,
        label: String? = null,
    ): OpsResponse {
        val options = post("/api/me/passkeys/options")
        check(options.status == 200) { "The passkey options answered ${options.status}" }
        return post("/api/me/passkeys", device.addition(options.json(), label))
    }

    /** A request for a FREE tenant, with a generated subdomain unless [subdomain] is chosen, which needs `CUSTOM_SUBDOMAIN`. */
    fun submit(
        subdomain: String? = null,
        contact: String = CONTACT,
    ): UUID {
        val chosen = subdomain?.let { ""","subdomain":"$it","grants":["CUSTOM_SUBDOMAIN"]""" }.orEmpty()
        val response = post("/api/requests/tenants", """{"companyName":"Acme","contact":"$contact","plan":"FREE"$chosen}""")
        check(response.status == 201) { "Submitting answered ${response.status}" }
        return UUID.fromString(response.json().get("id").asString())
    }

    fun approve(request: UUID) {
        val response = post("/api/requests/$request/approve")
        check(response.status == 204) { "Approving answered ${response.status}" }
    }

    fun tenantOf(request: UUID): UUID = UUID.fromString(get("/api/requests/$request").json().get("tenantId").asString())

    /** A tenant in `APPROVED`: this operator requests it and [approver] approves. */
    fun createTenant(
        approver: OpsClient,
        subdomain: String? = null,
    ): UUID = submit(subdomain).also(approver::approve).let(::tenantOf)

    private fun request(path: String): HttpRequest.Builder {
        val builder = HttpRequest.newBuilder(URI("http://localhost:$port$path")).header("Host", host)
        if (cookies.isNotEmpty()) builder.header("Cookie", cookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
        return builder
    }

    private fun unsafe(builder: HttpRequest.Builder): HttpRequest.Builder =
        cookies[CSRF_COOKIE]?.let { builder.header(CSRF_HEADER, it) } ?: builder

    private fun send(request: HttpRequest.Builder): OpsResponse {
        val response = http.send(request.build(), HttpResponse.BodyHandlers.ofString())
        response.headers().allValues("Set-Cookie").forEach(::remember)
        return OpsResponse(response.statusCode(), response.body(), response.headers())
    }

    private fun remember(header: String) {
        val (name, value) = header.substringBefore(";").split("=", limit = 2)
        val expired = header.split(";").any { it.trim().equals("Max-Age=0", ignoreCase = true) }
        if (expired || value.isEmpty()) cookies.remove(name) else cookies[name] = value
    }
}

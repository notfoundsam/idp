package idp.sharedkernel.throttle

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.bus.BusPipeline
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.CommandBus
import idp.sharedkernel.bus.Message
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import idp.sharedkernel.bus.decorators.LoggerDecorator
import idp.sharedkernel.bus.decorators.SecurityDecorator
import idp.sharedkernel.bus.decorators.ThrottleDecorator
import idp.sharedkernel.bus.decorators.TransactionDecorator
import idp.sharedkernel.security.Permission
import idp.sharedkernel.security.Principal
import idp.sharedkernel.security.Role
import idp.sharedkernel.security.SecurityConfig
import idp.sharedkernel.security.SecurityContext
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.tenant.TenantContextRequired
import idp.sharedkernel.tenant.TenantTransaction
import idp.sharedkernel.testing.MovableClock
import idp.sharedkernel.testing.TestDatabase
import idp.sharedkernel.testing.TestValkey
import idp.sharedkernel.throttle.adapter.ValkeyRateLimiter
import idp.sharedkernel.web.ClientIp
import idp.sharedkernel.web.DeviceContext
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.comparables.shouldBeLessThanOrEqualTo
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.lettuce.core.RedisClient
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.jdbc.datasource.DelegatingDataSource
import java.net.ServerSocket
import java.security.MessageDigest
import java.sql.Connection
import java.time.Duration
import java.util.Base64
import java.util.HexFormat
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.reflect.KClass
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime
import kotlin.time.toJavaDuration

private const val ADDRESS = "203.0.113.7"
private const val OTHER_ADDRESS = "198.51.100.9"
private const val MESSAGE_FAILURES = "idp.throttle.failures"
private val SECRET = ByteArray(32) { 1 }
private val MINUTE: Duration = Duration.ofMinutes(1)
private val SHORT: Duration = Duration.ofMillis(200)
private val CONNECT: Duration = Duration.ofSeconds(1)
private val LONG: Duration = Duration.ofSeconds(5)
private val COOLDOWN: Duration = Duration.ofSeconds(30)
private val TENANT = TenantContext(UUID.randomUUID(), null)
private val OTHER_TENANT = TenantContext(UUID.randomUUID(), null)
private val USER: UUID = UUID.randomUUID()
private val MEMBER = Role("member")
private val PRINCIPAL = Principal(Actor.User(USER), MEMBER)
private val HOUR: Duration = Duration.ofHours(1)
private val GATE_PERIOD: Duration = Duration.ofMillis(500)
private const val SMALL_TENANT = 30L
private const val LARGE_TENANT = 50_000L

private class Action : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

private class Limited : Command<Unit>

private class Lookup : Command<Unit>

private class SpyLimiter(
    private val decision: RateDecision = RateDecision.Allowed,
) : RateLimiter {
    val calls = mutableListOf<Pair<String, ThrottleLimit>>()

    override fun acquire(
        key: String,
        limit: ThrottleLimit,
    ): RateDecision {
        calls += key to limit
        return decision
    }
}

private fun config(vararg rules: Pair<KClass<out Message<*>>, List<ThrottleRule>>) =
    object : ThrottleConfig {
        override val rules = mapOf(*rules)
    }

private fun decorator(
    limiter: RateLimiter,
    configs: List<ThrottleConfig> = emptyList(),
    default: ThrottleLimit = ThrottleLimit(10, MINUTE),
    secret: ByteArray = SECRET,
    sizes: TenantSizes = TenantSizes { TenantSize(SMALL_TENANT) },
    refusals: BudgetRefusals = BudgetRefusals { _, _ -> },
) = ThrottleDecorator(configs, default, limiter, ThrottleKeys(secret), sizes, refusals)

/** A device known to the tenant when [known], one with a cookie the tenant does not know otherwise. Counts its lookups. */
private class Device(
    known: Boolean,
    token: String = UUID.randomUUID().toString(),
) {
    var lookups = 0
    val hash: ByteArray = MessageDigest.getInstance("SHA-256").digest(token.toByteArray())
    val context =
        DeviceContext(token, hash) {
            lookups++
            if (known) setOf(USER) else emptySet()
        }
}

private fun <T> request(
    principal: Principal? = null,
    tenant: TenantContext = TENANT,
    address: String = ADDRESS,
    device: DeviceContext = DeviceContext.UNKNOWN,
    block: () -> T,
): T =
    ClientIp.with(ClientIp(address)) {
        TenantContext.with(tenant) {
            DeviceContext.with(device) {
                if (principal == null) block() else SecurityContext.with(principal, block)
            }
        }
    }

private val PER_DEVICE = ThrottleRule(ThrottleLimit(10, MINUTE), ThrottleDimension.DEVICE_OR_IP)
private val KNOWN_BUDGET =
    ThrottleRule(ThrottleLimit(1_000, MINUTE), ThrottleDimension.TENANT, TenantBudget(ThrottleBudget.KNOWN, ThrottleSteps.CREDENTIAL))
private val UNKNOWN_BUDGET =
    ThrottleRule(ThrottleLimit(1_000, MINUTE), ThrottleDimension.TENANT, TenantBudget(ThrottleBudget.UNKNOWN, ThrottleSteps.CREDENTIAL))
private val BUDGETED = config(Action::class to listOf(PER_DEVICE, KNOWN_BUDGET, UNKNOWN_BUDGET))

private fun ThrottleDecorator.pass(message: Message<Unit> = Action()) = around(message) {}

private object NoDenials : AuditLog {
    override fun recordChange(record: AuditRecord) = error("Not expected")

    override fun recordDenial(record: AuditRecord) = error("Throttled messages never reach Security")
}

private fun ValkeyRateLimiter.decide(
    key: String,
    capacity: Long = 1,
) = acquire(key, ThrottleLimit(capacity, MINUTE))

private fun limiter(
    url: String,
    registry: SimpleMeterRegistry = SimpleMeterRegistry(),
    clock: MovableClock = MovableClock(),
    timeout: Duration = LONG,
    connectTimeout: Duration = LONG,
) = ValkeyRateLimiter(url, timeout, connectTimeout, COOLDOWN, registry, clock)

private fun uniqueKey() = "throttle:test:${UUID.randomUUID()}"

class ThrottleTest :
    FunSpec({
        context("keys") {
            test("a signed-in caller is limited by user, an anonymous one by IP") {
                val limiter = SpyLimiter()
                val decorator = decorator(limiter)

                request(PRINCIPAL) { decorator.pass() }
                request { decorator.pass() }

                val (byUser, byIp) = limiter.calls.map { it.first }
                byUser shouldContain ":USER:"
                byUser shouldContain USER.toString()
                byIp shouldContain ":IP:"
            }

            test("the IP dimension applies to a signed-in caller when the rule says so") {
                val limiter = SpyLimiter()
                val rules = config(Action::class to listOf(ThrottleRule(ThrottleLimit(5, MINUTE), ThrottleDimension.IP)))

                request(PRINCIPAL) { decorator(limiter, listOf(rules)).pass() }

                limiter.calls.single().first shouldContain ":IP:"
            }

            test("the USER dimension falls back to IP for a caller without a principal") {
                val limiter = SpyLimiter()
                val rules = config(Action::class to listOf(ThrottleRule(ThrottleLimit(5, MINUTE), ThrottleDimension.USER)))

                request { decorator(limiter, listOf(rules)).pass() }

                limiter.calls.single().first shouldContain ":IP:"
            }

            test("the TENANT dimension is one bucket for everybody in the tenant") {
                val limiter = SpyLimiter()
                val rules = config(Action::class to listOf(ThrottleRule(ThrottleLimit(5, MINUTE), ThrottleDimension.TENANT)))
                val decorator = decorator(limiter, listOf(rules))

                request(PRINCIPAL) { decorator.pass() }
                request(address = OTHER_ADDRESS) { decorator.pass() }

                limiter.calls.map { it.first }.toSet() shouldHaveSize 1
                limiter.calls.first().first shouldContain ":TENANT:"
            }

            test("every key holds the tenant, so tenants share no bucket") {
                val limiter = SpyLimiter()
                val decorator = decorator(limiter)

                request { decorator.pass() }
                request(tenant = OTHER_TENANT) { decorator.pass() }

                val (first, second) = limiter.calls.map { it.first }
                first shouldContain TENANT.tenantId.toString()
                second shouldContain OTHER_TENANT.tenantId.toString()
                first shouldNotBe second
            }

            test("a key requires a tenant") {
                shouldThrow<TenantContextRequired> {
                    ClientIp.with(ClientIp(ADDRESS)) { decorator(SpyLimiter()).pass() }
                }
            }

            test("an IP is stored as a keyed HMAC") {
                fun keyWith(
                    secret: ByteArray,
                    address: String = ADDRESS,
                ): String {
                    val limiter = SpyLimiter()
                    request(address = address) { decorator(limiter, secret = secret).pass() }
                    return limiter.calls.single().first
                }

                val key = keyWith(SECRET)

                key shouldNotContain ADDRESS
                key shouldBe keyWith(SECRET)
                key shouldNotBe keyWith(SECRET, OTHER_ADDRESS)
                key shouldNotBe keyWith(ByteArray(32) { 2 })
            }

            test("DEVICE_OR_IP keys a known device by the HMAC of its token hash, never by the hash or the address") {
                val limiter = SpyLimiter()
                val device = Device(known = true)
                val rules = config(Action::class to listOf(PER_DEVICE))

                request(device = device.context) { decorator(limiter, listOf(rules)).pass() }

                val key = limiter.calls.single().first
                key shouldContain ":DEVICE:"
                key shouldNotContain ADDRESS
                key shouldNotContain HexFormat.of().formatHex(device.hash)
                key shouldNotContain Base64.getUrlEncoder().withoutPadding().encodeToString(device.hash)
            }

            test("known devices behind one address count apart, and each keeps its key from any address") {
                val limiter = SpyLimiter()
                val first = Device(known = true)
                val second = Device(known = true)
                val decorator = decorator(limiter, listOf(config(Action::class to listOf(PER_DEVICE))))

                request(device = first.context) { decorator.pass() }
                request(device = second.context) { decorator.pass() }
                request(address = OTHER_ADDRESS, device = first.context) { decorator.pass() }

                val (one, two, again) = limiter.calls.map { it.first }
                one shouldNotBe two
                again shouldBe one
            }

            test("DEVICE_OR_IP keys an unknown device by the address, in the bucket the IP dimension uses, also when signed in") {
                val limiter = SpyLimiter()
                val stranger = Device(known = false)
                val decorator =
                    decorator(
                        limiter,
                        listOf(
                            config(Action::class to listOf(PER_DEVICE)),
                            config(
                                Lookup::class to listOf(PER_DEVICE),
                            ),
                        ),
                    )
                val byIp =
                    decorator(
                        limiter,
                        listOf(
                            config(
                                Action::class to listOf(ThrottleRule(ThrottleLimit(10, MINUTE), ThrottleDimension.IP)),
                            ),
                        ),
                    )

                request(device = stranger.context) { decorator.pass() }
                request { decorator.pass() }
                request(PRINCIPAL) { decorator.pass() }
                request { byIp.pass() }

                limiter.calls.map { it.first }.toSet() shouldHaveSize 1
                limiter.calls.first().first shouldContain ":IP:"
            }

            test("a rule without a device or a budget never reads the device") {
                val device = Device(known = true)
                val rules = config(Action::class to listOf(ThrottleRule(ThrottleLimit(5, MINUTE), ThrottleDimension.IP)))

                request(device = device.context) {
                    decorator(SpyLimiter(), listOf(rules)).pass()
                    decorator(SpyLimiter()).pass()
                }

                device.lookups shouldBe 0
            }

            test("each message has its own bucket") {
                val limiter = SpyLimiter()
                val decorator = decorator(limiter)

                request { decorator.pass(Action()) }
                request { decorator.pass(Lookup()) }

                limiter.calls.map { it.first }.toSet() shouldHaveSize 2
            }
        }

        context("limits") {
            test("a message without an entry in ThrottleConfig uses the default limit") {
                val limiter = SpyLimiter()
                val default = ThrottleLimit(7, MINUTE)
                val rules = config(Limited::class to listOf(ThrottleRule(ThrottleLimit(1, MINUTE))))

                request { decorator(limiter, listOf(rules), default).pass(Action()) }

                limiter.calls.single().second shouldBe default
            }

            test("a message with an entry uses its own limit") {
                val limiter = SpyLimiter()
                val limit = ThrottleLimit(1, MINUTE)
                val rules = config(Limited::class to listOf(ThrottleRule(limit)))

                request { decorator(limiter, listOf(rules)).pass(Limited()) }

                limiter.calls.single().second shouldBe limit
            }

            test("several rules all apply, and a refused one spares the rules after it") {
                val refusal = RateDecision.Rejected(Duration.ofSeconds(5))
                val first = ThrottleRule(ThrottleLimit(1, MINUTE), ThrottleDimension.IP)
                val second = ThrottleRule(ThrottleLimit(100, MINUTE), ThrottleDimension.TENANT)
                val rules = config(Action::class to listOf(first, second))

                val passing = SpyLimiter()
                request { decorator(passing, listOf(rules)).pass() }
                passing.calls.map { it.second }.shouldContainExactly(first.limit, second.limit)

                val refusing = SpyLimiter(refusal)
                shouldThrow<TooManyRequestsException> { request { decorator(refusing, listOf(rules)).pass() } }
                refusing.calls.map { it.second }.shouldContainExactly(first.limit)
            }

            test("a refusal reaches the log of security events with its message, dimension and tenant") {
                val logger = LoggerFactory.getLogger("idp.security") as Logger
                val appender = ListAppender<ILoggingEvent>().also { it.start() }
                logger.addAppender(appender)
                val rule = ThrottleRule(ThrottleLimit(1, MINUTE), ThrottleDimension.IP)
                val refusing = SpyLimiter(RateDecision.Rejected(Duration.ofSeconds(5)))

                try {
                    shouldThrow<TooManyRequestsException> {
                        request { decorator(refusing, listOf(config(Action::class to listOf(rule)))).pass() }
                    }
                } finally {
                    logger.detachAppender(appender)
                }

                val line = appender.list.single().formattedMessage
                line shouldContain "event=throttle.rejected"
                line shouldContain Action::class.java.name
                line shouldContain "dimension=IP"
                line shouldContain "budget=none"
                line shouldContain TENANT.tenantId.toString()
                line shouldNotContain ADDRESS
            }

            test("a refusal by a budget reaches the listener with its budget and steps in the tenant's scope, and only one line") {
                val logger = LoggerFactory.getLogger("idp.security") as Logger
                val appender = ListAppender<ILoggingEvent>().also { it.start() }
                val heard = mutableListOf<Triple<ThrottleBudget, ThrottleSteps, UUID>>()
                val refusals = BudgetRefusals { budget, steps -> heard += Triple(budget, steps, TenantContext.current().tenantId) }
                val refusing = SpyLimiter(RateDecision.Rejected(Duration.ofSeconds(5)))

                fun refuse(
                    rules: ThrottleConfig,
                    device: Device,
                ) = shouldThrow<TooManyRequestsException> {
                    request(device = device.context) { decorator(refusing, listOf(rules), refusals = refusals).pass() }
                }

                logger.addAppender(appender)
                try {
                    refuse(config(Action::class to listOf(UNKNOWN_BUDGET)), Device(known = false))
                    refuse(config(Action::class to listOf(KNOWN_BUDGET)), Device(known = true))
                } finally {
                    logger.detachAppender(appender)
                }

                heard.shouldContainExactly(
                    Triple(ThrottleBudget.UNKNOWN, ThrottleSteps.CREDENTIAL, TENANT.tenantId),
                    Triple(ThrottleBudget.KNOWN, ThrottleSteps.CREDENTIAL, TENANT.tenantId),
                )
                appender.list.map { it.formattedMessage }.let { lines ->
                    lines shouldHaveSize 2
                    lines[0] shouldContain "event=throttle.rejected"
                    lines[0] shouldContain "budget=unknown"
                    lines[1] shouldContain "budget=known"
                }
            }

            test("a refusal by an address, a device or a rule without a budget reaches no listener") {
                var heard = 0
                val refusals = BudgetRefusals { _, _ -> heard++ }
                val refusing = SpyLimiter(RateDecision.Rejected(Duration.ofSeconds(5)))

                listOf(PER_DEVICE, ThrottleRule(ThrottleLimit(1, MINUTE), ThrottleDimension.TENANT)).forEach { rule ->
                    listOf(Device(known = true), Device(known = false)).forEach { device ->
                        shouldThrow<TooManyRequestsException> {
                            request(device = device.context) {
                                decorator(refusing, listOf(config(Action::class to listOf(rule))), refusals = refusals).pass()
                            }
                        }
                    }
                }

                heard shouldBe 0
            }

            test("an admitted request reaches no listener") {
                var heard = 0

                request { decorator(SpyLimiter(), listOf(BUDGETED), refusals = { _, _ -> heard++ }).pass() }

                heard shouldBe 0
            }

            test("a known device spends the known budget at today's numbers, and the users are not counted") {
                val limiter = SpyLimiter()
                var counted = 0
                val device = Device(known = true)

                request(device = device.context) {
                    decorator(limiter, listOf(BUDGETED), sizes = { TenantSize((++counted).toLong()) }).pass()
                }

                limiter.calls.map { it.second }.shouldContainExactly(PER_DEVICE.limit, KNOWN_BUDGET.limit)
                limiter.calls.last().first shouldContain ":TENANT:${Action::class.java.name}.known:"
                counted shouldBe 0
                device.lookups shouldBe 1
            }

            test("an unknown device spends the unknown budget, scaled by the tenant's users") {
                val limiter = SpyLimiter()

                request(device = Device(known = false).context) { decorator(limiter, listOf(BUDGETED)).pass() }
                request { decorator(limiter, listOf(BUDGETED), sizes = { TenantSize(LARGE_TENANT) }).pass() }

                limiter.calls.map { it.second }.shouldContainExactly(
                    PER_DEVICE.limit,
                    ThrottleLimit(20, MINUTE),
                    PER_DEVICE.limit,
                    ThrottleLimit(1_000, MINUTE),
                )
                limiter.calls
                    .filter { ":TENANT:" in it.first }
                    .map { it.first }
                    .toSet()
                    .single() shouldContain
                    "${Action::class.java.name}.unknown:"
            }

            test("a small tenant that lets users log in with a password alone gives unknown devices today's numbers") {
                val limiter = SpyLimiter()

                request { decorator(limiter, listOf(BUDGETED), sizes = { TenantSize(SMALL_TENANT, singleFactor = true) }).pass() }

                limiter.calls.map { it.second }.shouldContainExactly(PER_DEVICE.limit, ThrottleLimit(1_000, MINUTE))
                limiter.calls.last().first shouldContain ":TENANT:${Action::class.java.name}.unknown:"
            }

            test("the known and the unknown budget of a tenant are distinct buckets") {
                val limiter = SpyLimiter()
                val decorator = decorator(limiter, listOf(BUDGETED))

                request(device = Device(known = true).context) { decorator.pass() }
                request(device = Device(known = false).context) { decorator.pass() }

                val (known, unknown) = limiter.calls.filter { ":TENANT:" in it.first }.map { it.first }
                known shouldNotBe unknown
            }

            test("a refusal by a budget names the budget, and any other refusal names none") {
                val refusing = SpyLimiter(RateDecision.Rejected(Duration.ofSeconds(5)))

                fun refusal(
                    rules: ThrottleConfig,
                    device: Device,
                ) = shouldThrow<TooManyRequestsException> { request(device = device.context) { decorator(refusing, listOf(rules)).pass() } }

                refusal(config(Action::class to listOf(UNKNOWN_BUDGET)), Device(known = false)).budget shouldBe ThrottleBudget.UNKNOWN
                refusal(config(Action::class to listOf(KNOWN_BUDGET)), Device(known = true)).budget shouldBe ThrottleBudget.KNOWN
                refusal(config(Action::class to listOf(PER_DEVICE)), Device(known = false)).budget.shouldBeNull()
                refusal(config(Action::class to listOf(PER_DEVICE)), Device(known = true)).budget.shouldBeNull()
            }

            test("a budget belongs to the tenant") {
                val budget = TenantBudget(ThrottleBudget.UNKNOWN, ThrottleSteps.CREDENTIAL)

                shouldThrow<IllegalArgumentException> { ThrottleRule(ThrottleLimit(1, MINUTE), ThrottleDimension.DEVICE_OR_IP, budget) }
                shouldThrow<IllegalArgumentException> { ThrottleRule(ThrottleLimit(1, MINUTE), budget = budget) }
            }

            test("the wire form of a budget and its steps is the lowercase name, and none without a budget") {
                ThrottleBudget.entries.map { it.wire }.shouldContainExactly("known", "unknown")
                ThrottleSteps.entries.map { it.wire }.shouldContainExactly("navigation", "credential", "mail")
                ThrottleBudget.NONE shouldBe "none"
            }

            test("the unknown budget is the limit times users / 10,000, between 2 % and all of it, rounded up") {
                fun scaled(
                    capacity: Long,
                    users: Long,
                ) = UnknownBudget.scale(ThrottleLimit(capacity, HOUR), TenantSize(users))

                scaled(6_000, SMALL_TENANT) shouldBe ThrottleLimit(120, HOUR)
                scaled(1_000, SMALL_TENANT) shouldBe ThrottleLimit(20, HOUR)
                scaled(500, SMALL_TENANT) shouldBe ThrottleLimit(10, HOUR)
                scaled(1_000, 0) shouldBe ThrottleLimit(20, HOUR)
                scaled(1_000, 201) shouldBe ThrottleLimit(21, HOUR)
                scaled(1_000, 3_000) shouldBe ThrottleLimit(300, HOUR)
                scaled(1_000, 10_000) shouldBe ThrottleLimit(1_000, HOUR)
                scaled(1_000, LARGE_TENANT) shouldBe ThrottleLimit(1_000, HOUR)
                UnknownBudget.scale(ThrottleLimit(1_000, HOUR), TenantSize(SMALL_TENANT, singleFactor = true)) shouldBe
                    ThrottleLimit(1_000, HOUR)
            }

            test("two configs cannot limit one message") {
                val rules = config(Action::class to listOf(ThrottleRule(ThrottleLimit(1, MINUTE))))

                shouldThrow<IllegalArgumentException> { decorator(SpyLimiter(), listOf(rules, rules)) }
            }

            test("a multiplier raises the capacity of every rule and keeps its period and key") {
                val limiter = SpyLimiter()
                val rules = config(Action::class to listOf(ThrottleRule(ThrottleLimit(5, MINUTE), ThrottleDimension.IP)))

                request { decorator(ScaledRateLimiter(limiter, 20), listOf(rules)).pass() }

                val (key, limit) = limiter.calls.single()
                key shouldContain ":IP:"
                limit shouldBe ThrottleLimit(100, MINUTE)
            }

            test("a multiplier below 1 is refused, so it cannot lower or switch off a limit") {
                listOf(0L, -1L).forEach { factor -> shouldThrow<IllegalArgumentException> { ScaledRateLimiter(SpyLimiter(), factor) } }
            }
        }

        context("the chain") {
            test("over the limit the caller gets the wait, and neither the handler nor the database is reached") {
                val database = TestDatabase.migrated()
                val connections = AtomicInteger()
                val runtime =
                    object : DelegatingDataSource(database.role("app_runtime")) {
                        override fun getConnection(): Connection {
                            connections.incrementAndGet()
                            return super.getConnection()
                        }
                    }
                val handled = AtomicInteger()
                val handler =
                    object : MessageHandler<Action, Unit> {
                        override val messageType = Action::class

                        override fun handle(message: Action) {
                            handled.incrementAndGet()
                        }
                    }
                val security =
                    object : SecurityConfig {
                        override val permissions = mapOf<KClass<out Message<*>>, Permission?>(Action::class to null)
                        override val roles = emptyMap<Role, Set<Permission>>()
                    }

                limiter(TestValkey.shared.url).use { limiter ->
                    val bus =
                        CommandBus(
                            BusPipeline(
                                handlers = listOf(handler),
                                security = SecurityDecorator(listOf(security), NoDenials),
                                logger = LoggerDecorator(),
                                transaction = TransactionDecorator(TenantTransaction(runtime), PlatformTransaction(runtime)),
                                throttle =
                                    decorator(
                                        limiter,
                                        default = ThrottleLimit(2, MINUTE),
                                        secret = UUID.randomUUID().toString().toByteArray(),
                                    ),
                            ),
                        )

                    request {
                        repeat(2) { bus.dispatch(Action()) }
                        val failure = shouldThrow<TooManyRequestsException> { bus.dispatch(Action()) }

                        failure.retryAfter shouldBeGreaterThan Duration.ZERO
                        failure.retryAfter shouldBeLessThanOrEqualTo MINUTE
                    }
                }

                handled.get() shouldBe 2
                connections.get() shouldBe 2
            }
        }

        context("Valkey") {
            test("a bucket refuses over capacity and names the wait") {
                limiter(TestValkey.shared.url).use { limiter ->
                    val key = uniqueKey()

                    limiter.decide(key, capacity = 2) shouldBe RateDecision.Allowed
                    limiter.decide(key, capacity = 2) shouldBe RateDecision.Allowed
                    val refusal = limiter.decide(key, capacity = 2).shouldBeInstanceOf<RateDecision.Rejected>()

                    refusal.retryAfter shouldBeGreaterThan Duration.ZERO
                    refusal.retryAfter shouldBeLessThanOrEqualTo MINUTE
                }
            }

            test("two instances share one counter") {
                limiter(TestValkey.shared.url).use { first ->
                    limiter(TestValkey.shared.url).use { second ->
                        val key = uniqueKey()

                        first.decide(key, capacity = 3) shouldBe RateDecision.Allowed
                        second.decide(key, capacity = 3) shouldBe RateDecision.Allowed
                        first.decide(key, capacity = 3) shouldBe RateDecision.Allowed
                        second.decide(key, capacity = 3).shouldBeInstanceOf<RateDecision.Rejected>()
                    }
                }
            }

            test("callers of one bucket at the same time get no more than it holds, and no limit goes off") {
                val registry = SimpleMeterRegistry()
                val key = uniqueKey()
                val limit = ThrottleLimit(capacity = 100, HOUR)
                val callers = Executors.newFixedThreadPool(32)

                val decisions =
                    limiter(TestValkey.shared.url, registry).use { first ->
                        limiter(TestValkey.shared.url, registry).use { second ->
                            // Until the first call has connected, the others are let through.
                            listOf(first, second).forEach { it.decide(uniqueKey()) }
                            try {
                                callers
                                    .invokeAll(List(2_000) { Callable { (if (it % 2 == 0) first else second).acquire(key, limit) } })
                                    .map { it.get() }
                            } finally {
                                callers.shutdownNow()
                            }
                        }
                    }

                decisions.count { it == RateDecision.Allowed } shouldBe 100
                registry.counter(MESSAGE_FAILURES).count() shouldBe 0.0
            }

            test("a spent bucket gets its tokens back evenly, and never more than it holds") {
                limiter(TestValkey.shared.url).use { limiter ->
                    val key = uniqueKey()
                    val limit = ThrottleLimit(capacity = 3, Duration.ofSeconds(3))

                    fun taken() = generateSequence { limiter.acquire(key, limit) }.takeWhile { it == RateDecision.Allowed }.count()

                    taken() shouldBe 3
                    val wait = limiter.acquire(key, limit).shouldBeInstanceOf<RateDecision.Rejected>().retryAfter
                    wait shouldBeLessThanOrEqualTo Duration.ofSeconds(1)
                    eventually(5.seconds) { limiter.acquire(key, limit) shouldBe RateDecision.Allowed }
                    limiter.acquire(key, limit).shouldBeInstanceOf<RateDecision.Rejected>()
                    Thread.sleep(Duration.ofSeconds(4))
                    taken() shouldBe 3
                }
            }

            test("a limit that divides its period unevenly still gives all of its tokens at once") {
                limiter(TestValkey.shared.url).use { limiter ->
                    listOf(7L, 97L, 1_000L).forEach { capacity ->
                        val key = uniqueKey()
                        val decisions = List(capacity.toInt() + 1) { limiter.acquire(key, ThrottleLimit(capacity, HOUR)) }

                        decisions.count { it == RateDecision.Allowed } shouldBe capacity
                    }
                }
            }

            test("a Valkey that lost the script gets it again") {
                TestValkey.start().use { server ->
                    val registry = SimpleMeterRegistry()
                    limiter(server.url, registry).use { limiter ->
                        val key = uniqueKey()
                        limiter.decide(key) shouldBe RateDecision.Allowed
                        RedisClient.create(server.url).use { it.connect().sync().scriptFlush() }

                        limiter.decide(key).shouldBeInstanceOf<RateDecision.Rejected>()
                    }
                    registry.counter(MESSAGE_FAILURES).count() shouldBe 0.0
                }
            }

            test("a changed limit takes effect at once instead of waiting for the old bucket to expire") {
                limiter(TestValkey.shared.url).use { limiter ->
                    val key = uniqueKey()

                    limiter.decide(key, capacity = 1) shouldBe RateDecision.Allowed
                    limiter.decide(key, capacity = 1).shouldBeInstanceOf<RateDecision.Rejected>()

                    limiter.decide(key, capacity = 2) shouldBe RateDecision.Allowed
                }
            }

            test("an unreachable Valkey lets the request through and counts the failure") {
                val registry = SimpleMeterRegistry()
                val port = ServerSocket(0).use { it.localPort }

                limiter("redis://127.0.0.1:$port", registry).use { limiter ->
                    limiter.decide(uniqueKey()) shouldBe RateDecision.Allowed
                }

                registry.counter(MESSAGE_FAILURES).count() shouldBe 1.0
            }

            test("a Valkey that accepts and stays silent costs one short timeout, and the breaker spares the rest") {
                val registry = SimpleMeterRegistry()
                val clock = MovableClock()

                ServerSocket(0).use { silent ->
                    limiter("redis://127.0.0.1:${silent.localPort}", registry, clock, SHORT, SHORT).use { limiter ->
                        measureTime { limiter.decide(uniqueKey()) shouldBe RateDecision.Allowed } shouldBeLessThan 3.seconds

                        measureTime { repeat(100) { limiter.decide(uniqueKey()) shouldBe RateDecision.Allowed } } shouldBeLessThan 1.seconds
                        registry.counter(MESSAGE_FAILURES).count() shouldBe 1.0

                        clock.offset = COOLDOWN.plusSeconds(1)
                        limiter.decide(uniqueKey()) shouldBe RateDecision.Allowed
                        registry.counter(MESSAGE_FAILURES).count() shouldBe 2.0
                    }
                }
            }

            test("connecting gets its own timeout, because TLS and AUTH on a cold JVM outlast a command") {
                ServerSocket(0).use { silent ->
                    limiter("redis://127.0.0.1:${silent.localPort}", timeout = SHORT, connectTimeout = CONNECT).use { limiter ->
                        val elapsed = measureTime { limiter.decide(uniqueKey()) shouldBe RateDecision.Allowed }

                        elapsed.toJavaDuration() shouldBeGreaterThan CONNECT.dividedBy(2)
                    }
                }
            }

            test("a gate is claimed once across instances, and again after its period") {
                limiter(TestValkey.shared.url).use { first ->
                    limiter(TestValkey.shared.url).use { second ->
                        val key = uniqueKey()

                        first.claim(key, GATE_PERIOD) shouldBe GateClaim.CLAIMED
                        second.claim(key, GATE_PERIOD) shouldBe GateClaim.TAKEN
                        first.claim(key, GATE_PERIOD) shouldBe GateClaim.TAKEN
                        first.claim(uniqueKey(), GATE_PERIOD) shouldBe GateClaim.CLAIMED

                        eventually(5.seconds) { second.claim(key, GATE_PERIOD) shouldBe GateClaim.CLAIMED }
                    }
                }
            }

            test("an unreachable Valkey claims no gate, counts the failure, and its breaker spares the next gate and limit") {
                val registry = SimpleMeterRegistry()
                val port = ServerSocket(0).use { it.localPort }

                limiter("redis://127.0.0.1:$port", registry).use { limiter ->
                    limiter.claim(uniqueKey(), HOUR) shouldBe GateClaim.UNAVAILABLE
                    limiter.claim(uniqueKey(), HOUR) shouldBe GateClaim.UNAVAILABLE
                    limiter.decide(uniqueKey()) shouldBe RateDecision.Allowed
                }

                registry.counter(MESSAGE_FAILURES).count() shouldBe 1.0
            }

            test("a hung Valkey claims no gate within a short timeout, and gates return after it recovers") {
                val registry = SimpleMeterRegistry()
                val clock = MovableClock()

                TestValkey.start().use { server ->
                    limiter(server.url, registry, clock, timeout = CONNECT).use { limiter ->
                        limiter.decide(uniqueKey()) shouldBe RateDecision.Allowed

                        server.pause()
                        measureTime { limiter.claim(uniqueKey(), HOUR) shouldBe GateClaim.UNAVAILABLE } shouldBeLessThan 3.seconds
                        registry.counter(MESSAGE_FAILURES).count() shouldBe 1.0

                        server.unpause()
                        val key = uniqueKey()
                        limiter.claim(key, HOUR) shouldBe GateClaim.UNAVAILABLE
                        clock.offset = COOLDOWN.plusSeconds(1)

                        limiter.claim(key, HOUR) shouldBe GateClaim.CLAIMED
                        limiter.claim(key, HOUR) shouldBe GateClaim.TAKEN
                    }
                }
            }

            test("limits return after a hung Valkey recovers") {
                val registry = SimpleMeterRegistry()
                val clock = MovableClock()

                TestValkey.start().use { server ->
                    limiter(server.url, registry, clock, timeout = CONNECT).use { limiter ->
                        val key = uniqueKey()
                        limiter.decide(key) shouldBe RateDecision.Allowed

                        server.pause()
                        measureTime { limiter.decide(key) shouldBe RateDecision.Allowed } shouldBeLessThan 3.seconds
                        registry.counter(MESSAGE_FAILURES).count() shouldBe 1.0

                        server.unpause()
                        limiter.decide(key) shouldBe RateDecision.Allowed
                        clock.offset = COOLDOWN.plusSeconds(1)

                        limiter.decide(key).shouldBeInstanceOf<RateDecision.Rejected>()
                    }
                }
            }
        }
    })

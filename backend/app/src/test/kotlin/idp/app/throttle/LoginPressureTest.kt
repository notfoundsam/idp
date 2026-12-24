package idp.app.throttle

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.github.benmanes.caffeine.cache.Ticker
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.throttle.GateClaim
import idp.sharedkernel.throttle.ThrottleBudget
import idp.sharedkernel.throttle.ThrottleGate
import idp.sharedkernel.throttle.ThrottleSteps
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.slf4j.LoggerFactory
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

private const val EXHAUSTED = "idp.login.budget_exhausted"
private val HOUR: Duration = Duration.ofHours(1)

private class HourTicker : Ticker {
    val nanos = AtomicLong()

    override fun read(): Long = nanos.get()

    fun advance(duration: Duration) {
        nanos.addAndGet(duration.toNanos())
    }
}

/** Claims each key once, like `SET NX`, unless it is [down]. Shared by the instances of a test, as Valkey would be. */
private class MemoryGate : ThrottleGate {
    val claims = CopyOnWriteArrayList<Pair<String, Duration>>()
    private val claimed = ConcurrentHashMap.newKeySet<String>()
    var down = false

    override fun claim(
        key: String,
        period: Duration,
    ): GateClaim {
        claims += key to period
        return when {
            down -> GateClaim.UNAVAILABLE
            claimed.add(key) -> GateClaim.CLAIMED
            else -> GateClaim.TAKEN
        }
    }

    fun expire() = claimed.clear()
}

private class Reports {
    val made = CopyOnWriteArrayList<Triple<UUID, ThrottleBudget, ThrottleSteps>>()
    var failing = false

    fun report(
        budget: ThrottleBudget,
        steps: ThrottleSteps,
    ) {
        check(!failing) { "The database is down" }
        made += Triple(TenantContext.current().tenantId, budget, steps)
    }
}

private fun <T> logged(
    name: String,
    block: () -> T,
): List<ILoggingEvent> {
    val logger = LoggerFactory.getLogger(name) as Logger
    val appender = ListAppender<ILoggingEvent>().also { it.start() }
    logger.addAppender(appender)
    try {
        block()
    } finally {
        logger.detachAppender(appender)
    }
    return appender.list
}

class LoginPressureTest :
    FunSpec({
        val acme = TenantContext(UUID.randomUUID(), null)
        val globex = TenantContext(UUID.randomUUID(), null)

        class Instance(
            val gate: MemoryGate = MemoryGate(),
            val reports: Reports = Reports(),
        ) {
            val registry = SimpleMeterRegistry()
            val ticker = HourTicker()
            val pressure = LoginPressure(gate, registry, reports::report, ticker)

            fun refuse(
                tenant: TenantContext = acme,
                budget: ThrottleBudget = ThrottleBudget.UNKNOWN,
                steps: ThrottleSteps = ThrottleSteps.CREDENTIAL,
            ) = TenantContext.with(tenant) { pressure.refused(budget, steps) }

            fun count(
                budget: String,
                steps: String,
            ): Double =
                registry
                    .find(EXHAUSTED)
                    .tags("budget", budget, "steps", steps)
                    .counter()
                    ?.count() ?: 0.0
        }

        test("the metric counts every refusal by budget and steps, and carries no tenant") {
            val instance = Instance()

            repeat(3) { instance.refuse() }
            instance.refuse(globex)
            instance.refuse(budget = ThrottleBudget.KNOWN, steps = ThrottleSteps.MAIL)
            instance.refuse(steps = ThrottleSteps.NAVIGATION)

            instance.count("unknown", "credential") shouldBe 4.0
            instance.count("known", "mail") shouldBe 1.0
            instance.count("unknown", "navigation") shouldBe 1.0
            instance.registry.find(EXHAUSTED).meters().forEach { meter ->
                meter.id.tags
                    .map { it.key }
                    .shouldContainExactly("budget", "steps")
            }
        }

        test("the first refusal of a tenant in an hour is reported once and logged once with the tenant, the rest of the flood is not") {
            val instance = Instance()

            val lines =
                logged("idp.security") {
                    instance.refuse()
                    repeat(50) { instance.refuse(budget = ThrottleBudget.KNOWN, steps = ThrottleSteps.NAVIGATION) }
                }

            instance.reports.made.shouldContainExactly(Triple(acme.tenantId, ThrottleBudget.UNKNOWN, ThrottleSteps.CREDENTIAL))
            instance.gate.claims.shouldContainExactly("pressure:${acme.tenantId}" to HOUR)
            lines shouldHaveSize 1
            lines.single().level shouldBe Level.WARN
            lines.single().formattedMessage shouldContain "event=login.pressure"
            lines.single().formattedMessage shouldContain "tenant=${acme.tenantId}"
            lines.single().formattedMessage shouldContain "budget=unknown"
            lines.single().formattedMessage shouldContain "steps=credential"
            instance.count("unknown", "credential") + instance.count("known", "navigation") shouldBe 51.0
        }

        test("another tenant gets its own report") {
            val instance = Instance()

            instance.refuse(acme)
            instance.refuse(globex)
            instance.refuse(acme)
            instance.refuse(globex)

            instance.reports.made
                .map { it.first }
                .shouldContainExactly(acme.tenantId, globex.tenantId)
        }

        test("two instances that share the gate report a tenant once, and each asks the gate only once") {
            val gate = MemoryGate()
            val reports = Reports()
            val first = Instance(gate, reports)
            val second = Instance(gate, reports)

            repeat(5) {
                first.refuse()
                second.refuse()
            }

            reports.made shouldHaveSize 1
            gate.claims shouldHaveSize 2
        }

        test("after an hour the memo lets the gate decide again, and a new hour is reported") {
            val instance = Instance()
            instance.refuse()

            instance.ticker.advance(HOUR.minusSeconds(1))
            instance.refuse()
            instance.gate.claims shouldHaveSize 1

            instance.ticker.advance(Duration.ofSeconds(2))
            instance.refuse()
            instance.gate.claims shouldHaveSize 2
            instance.reports.made shouldHaveSize 1

            instance.gate.expire()
            instance.ticker.advance(HOUR.plusSeconds(1))
            instance.refuse()
            instance.reports.made shouldHaveSize 2
        }

        test("with Valkey down nothing is gated or reported, nothing fails, and the next refusal asks again") {
            val instance = Instance()
            instance.gate.down = true

            val lines = logged("idp.security") { repeat(3) { instance.refuse() } }

            instance.reports.made.shouldBeEmpty()
            lines.shouldBeEmpty()
            instance.gate.claims shouldHaveSize 3
            instance.count("unknown", "credential") shouldBe 3.0

            instance.gate.down = false
            instance.refuse()
            instance.reports.made shouldHaveSize 1
        }

        test("a failed report fails no refusal, keeps the gate for the hour, and still writes the warning") {
            val instance = Instance()
            instance.reports.failing = true

            val security = mutableListOf<ILoggingEvent>()
            val failures =
                logged(LoginPressure::class.java.name) {
                    security += logged("idp.security") { repeat(2) { instance.refuse() } }
                }

            instance.reports.made.shouldBeEmpty()
            instance.gate.claims shouldHaveSize 1
            failures.single().level shouldBe Level.ERROR
            failures.single().formattedMessage shouldContain acme.tenantId.toString()
            failures.single().formattedMessage shouldContain "IllegalStateException"
            security.single().formattedMessage shouldContain "event=login.pressure"
        }
    })

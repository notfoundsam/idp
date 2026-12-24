package idp.app.throttle

import com.github.benmanes.caffeine.cache.Caffeine
import com.github.benmanes.caffeine.cache.Ticker
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.throttle.BudgetRefusals
import idp.sharedkernel.throttle.GateClaim
import idp.sharedkernel.throttle.ThrottleBudget
import idp.sharedkernel.throttle.ThrottleGate
import idp.sharedkernel.throttle.ThrottleSteps
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import java.time.Duration
import java.util.UUID

private const val EXHAUSTED = "idp.login.budget_exhausted"
private const val MAX_MEMOIZED_TENANTS = 10_000L
private val HOUR: Duration = Duration.ofHours(1)

private val securityEvents = LoggerFactory.getLogger("idp.security")
private val log = LoggerFactory.getLogger(LoginPressure::class.java)

/**
 * Counts every refusal by a login budget, and reports the first of a tenant in an hour. The memo spares Valkey the rest of a flood on
 * this instance, and the gate makes the report one for all instances. Without Valkey nobody claims the gate, so nothing is reported,
 * and a failed report leaves the refusal a `429` and the line of security events.
 */
class LoginPressure(
    private val gate: ThrottleGate,
    private val registry: MeterRegistry,
    private val report: (ThrottleBudget, ThrottleSteps) -> Unit,
    ticker: Ticker = Ticker.systemTicker(),
) : BudgetRefusals {
    private val memo =
        Caffeine
            .newBuilder()
            .maximumSize(MAX_MEMOIZED_TENANTS)
            .expireAfterWrite(HOUR)
            .ticker(ticker)
            .build<UUID, Boolean>()

    override fun refused(
        budget: ThrottleBudget,
        steps: ThrottleSteps,
    ) {
        registry.counter(EXHAUSTED, "budget", budget.name.lowercase(), "steps", steps.name.lowercase()).increment()
        val tenant = TenantContext.current().tenantId
        if (memo.asMap().putIfAbsent(tenant, true) != null) return
        when (gate.claim("pressure:$tenant", HOUR)) {
            GateClaim.CLAIMED -> alert(tenant, budget, steps)
            GateClaim.TAKEN -> Unit
            GateClaim.UNAVAILABLE -> memo.invalidate(tenant)
        }
    }

    private fun alert(
        tenant: UUID,
        budget: ThrottleBudget,
        steps: ThrottleSteps,
    ) {
        try {
            report(budget, steps)
        } catch (failure: RuntimeException) {
            log.error("The login pressure of tenant {} went unreported: {}", tenant, failure.javaClass.simpleName)
        }
        securityEvents.warn(
            "event=login.pressure tenant={} budget={} steps={}",
            tenant,
            budget.name.lowercase(),
            steps.name.lowercase(),
        )
    }
}

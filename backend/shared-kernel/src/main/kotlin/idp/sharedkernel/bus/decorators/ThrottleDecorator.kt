package idp.sharedkernel.bus.decorators

import idp.sharedkernel.bus.Message
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.throttle.BudgetRefusals
import idp.sharedkernel.throttle.RateDecision
import idp.sharedkernel.throttle.RateLimiter
import idp.sharedkernel.throttle.TenantSizes
import idp.sharedkernel.throttle.ThrottleBudget
import idp.sharedkernel.throttle.ThrottleConfig
import idp.sharedkernel.throttle.ThrottleKeys
import idp.sharedkernel.throttle.ThrottleLimit
import idp.sharedkernel.throttle.ThrottleRule
import idp.sharedkernel.throttle.TooManyRequestsException
import idp.sharedkernel.throttle.UnknownBudget
import idp.sharedkernel.web.DeviceContext
import org.slf4j.LoggerFactory
import kotlin.reflect.KClass

private val securityEvents = LoggerFactory.getLogger("idp.security")

class ThrottleDecorator(
    configs: List<ThrottleConfig>,
    default: ThrottleLimit,
    private val limiter: RateLimiter,
    private val keys: ThrottleKeys,
    private val sizes: TenantSizes,
    private val refusals: BudgetRefusals,
) : BusDecorator {
    private val defaultRules = listOf(ThrottleRule(default))
    private val rules: Map<KClass<out Message<*>>, List<ThrottleRule>> =
        configs.fold(emptyMap()) { all, config ->
            val repeated = all.keys intersect config.rules.keys
            require(repeated.isEmpty()) { "One ThrottleConfig limits a message: $repeated" }
            all + config.rules
        }

    /**
     * Stops at the first refusal, so a blocked IP cannot spend the bucket of its whole tenant. A refusal goes to the log and not to the
     * audit journal: a row per refusal would turn the flood this stops into writes on Postgres. The device is looked up only for a
     * budgeted rule, and the tenant is sized only for the budget of unknown devices. A refusal by a budget also goes to [refusals].
     */
    override fun <R> around(
        message: Message<R>,
        next: () -> R,
    ): R {
        val devices by lazy { if (DeviceContext.current().knownToTenant) ThrottleBudget.KNOWN else ThrottleBudget.UNKNOWN }
        rules[message::class].orEmpty().ifEmpty { defaultRules }.forEach { rule ->
            val budget = rule.budget
            if (budget != null && budget.devices != devices) return@forEach
            val scope = if (budget == null) message.javaClass.name else "${message.javaClass.name}.${budget.devices.wire}"
            val limit = if (budget?.devices == ThrottleBudget.UNKNOWN) UnknownBudget.scale(rule.limit, sizes.size()) else rule.limit
            val decision = limiter.acquire(keys.key(scope, rule.dimension), limit)
            if (decision is RateDecision.Rejected) {
                securityEvents.warn(
                    "event=throttle.rejected message={} dimension={} budget={} tenant={}",
                    message.javaClass.name,
                    rule.dimension,
                    budget?.devices?.wire ?: ThrottleBudget.NONE,
                    TenantContext.current().tenantId,
                )
                if (budget != null) refusals.refused(budget.devices, budget.steps)
                throw TooManyRequestsException(decision.retryAfter, budget?.devices)
            }
        }
        return next()
    }
}

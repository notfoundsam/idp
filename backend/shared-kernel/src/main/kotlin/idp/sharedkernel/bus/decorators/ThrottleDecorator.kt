package idp.sharedkernel.bus.decorators

import idp.sharedkernel.bus.Message
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.throttle.BudgetRefusals
import idp.sharedkernel.throttle.RateDecision
import idp.sharedkernel.throttle.RateLimiter
import idp.sharedkernel.throttle.TenantUsers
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
    private val users: TenantUsers,
    private val refusals: BudgetRefusals = BudgetRefusals.NONE,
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
     * budgeted rule, and the users are counted only for the budget of unknown devices. A refusal by a budget also goes to [refusals].
     */
    override fun <R> around(
        message: Message<R>,
        next: () -> R,
    ): R {
        val budget by lazy { if (DeviceContext.current().knownToTenant) ThrottleBudget.KNOWN else ThrottleBudget.UNKNOWN }
        rules[message::class].orEmpty().ifEmpty { defaultRules }.forEach { rule ->
            if (rule.budget != null && rule.budget != budget) return@forEach
            val scope = if (rule.budget == null) message.javaClass.name else "${message.javaClass.name}.${rule.budget.name.lowercase()}"
            val limit = if (rule.budget == ThrottleBudget.UNKNOWN) UnknownBudget.scale(rule.limit, users.count()) else rule.limit
            val decision = limiter.acquire(keys.key(scope, rule.dimension), limit)
            if (decision is RateDecision.Rejected) {
                securityEvents.warn(
                    "event=throttle.rejected message={} dimension={} budget={} tenant={}",
                    message.javaClass.name,
                    rule.dimension,
                    rule.budget?.name?.lowercase() ?: "none",
                    TenantContext.current().tenantId,
                )
                if (rule.budget != null) refusals.refused(rule.budget, checkNotNull(rule.steps))
                val reason = if (rule.budget == ThrottleBudget.UNKNOWN) TooManyRequestsException.NEW_DEVICE_LIMITED else null
                throw TooManyRequestsException(decision.retryAfter, reason)
            }
        }
        return next()
    }
}

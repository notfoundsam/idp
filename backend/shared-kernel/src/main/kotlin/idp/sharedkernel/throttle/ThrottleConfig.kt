package idp.sharedkernel.throttle

import idp.sharedkernel.bus.Message
import java.time.Duration
import kotlin.reflect.KClass

data class ThrottleLimit(
    val capacity: Long,
    val period: Duration,
)

enum class ThrottleDimension {
    IP,
    USER,
    TENANT,

    /** Per device for a device known to the tenant, per address for any other. */
    DEVICE_OR_IP,
}

/** Which devices of a tenant spend a bucket of the tenant. An attacker cannot spend the one of known devices. */
enum class ThrottleBudget {
    KNOWN,
    UNKNOWN,
    ;

    /** The form in metric tags, log fields and the journal, which dashboards and alerts match on. */
    val wire: String get() = name.lowercase()

    companion object {
        /** The [wire] form of a rule without a budget. */
        const val NONE = "none"
    }
}

/** What a budgeted rule guards, so a refusal can say which kind of step ran out. */
enum class ThrottleSteps {
    NAVIGATION,
    CREDENTIAL,
    MAIL,
    ;

    /** The form in metric tags, log fields and the journal, like [ThrottleBudget.wire]. */
    val wire: String get() = name.lowercase()
}

/** The [devices] whose bucket of the tenant a rule spends, and the [steps] it guards. */
data class TenantBudget(
    val devices: ThrottleBudget,
    val steps: ThrottleSteps,
)

/**
 * Without a dimension the rule follows the caller: `USER` with a principal, `IP` otherwise. A rule with a [budget] applies only to
 * the devices of that budget and counts per tenant. Under [ThrottleBudget.UNKNOWN] its capacity shrinks with the tenant's users.
 */
data class ThrottleRule(
    val limit: ThrottleLimit,
    val dimension: ThrottleDimension? = null,
    val budget: TenantBudget? = null,
) {
    init {
        require(budget == null || dimension == ThrottleDimension.TENANT) { "A budget is a bucket of the tenant" }
    }
}

/** Only for messages that differ from the default limit. */
interface ThrottleConfig {
    /** Rules apply in order, so the narrowest goes first. */
    val rules: Map<KClass<out Message<*>>, List<ThrottleRule>>
}

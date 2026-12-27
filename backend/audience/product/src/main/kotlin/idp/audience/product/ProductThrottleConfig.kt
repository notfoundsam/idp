package idp.audience.product

import idp.audience.product.application.command.EnsureProductUser
import idp.audience.product.application.command.RemoveProductUser
import idp.sharedkernel.bus.Message
import idp.sharedkernel.throttle.ThrottleConfig
import idp.sharedkernel.throttle.ThrottleDimension
import idp.sharedkernel.throttle.ThrottleLimit
import idp.sharedkernel.throttle.ThrottleRule
import java.time.Duration
import kotlin.reflect.KClass

/** Per product and tenant: `USER` counts whoever proved themselves. A product brings the users of a new tenant at this pace. */
private val CALLS = listOf(ThrottleRule(ThrottleLimit(600, Duration.ofMinutes(1)), ThrottleDimension.USER))

object ProductThrottleConfig : ThrottleConfig {
    override val rules: Map<KClass<out Message<*>>, List<ThrottleRule>> =
        mapOf(EnsureProductUser::class to CALLS, RemoveProductUser::class to CALLS)
}

package idp.audience.scim

import idp.audience.scim.application.command.ChangeScimGroup
import idp.audience.scim.application.command.ChangeScimUser
import idp.audience.scim.application.command.CreateScimGroup
import idp.audience.scim.application.command.CreateScimUser
import idp.audience.scim.application.command.DeleteScimGroup
import idp.audience.scim.application.command.DeleteScimUser
import idp.audience.scim.application.query.FindScimGroups
import idp.audience.scim.application.query.FindScimUsers
import idp.audience.scim.application.query.GetScimGroup
import idp.audience.scim.application.query.GetScimUser
import idp.sharedkernel.bus.Message
import idp.sharedkernel.throttle.ThrottleConfig
import idp.sharedkernel.throttle.ThrottleDimension
import idp.sharedkernel.throttle.ThrottleLimit
import idp.sharedkernel.throttle.ThrottleRule
import java.time.Duration
import kotlin.reflect.KClass

/** Per token: `USER` counts whoever proved themselves. A first sync sends everybody at once, and a directory asks before each change. */
private val CALLS = listOf(ThrottleRule(ThrottleLimit(3_000, Duration.ofMinutes(1)), ThrottleDimension.USER))

object ScimThrottleConfig : ThrottleConfig {
    override val rules: Map<KClass<out Message<*>>, List<ThrottleRule>> =
        listOf(
            CreateScimUser::class,
            ChangeScimUser::class,
            DeleteScimUser::class,
            CreateScimGroup::class,
            ChangeScimGroup::class,
            DeleteScimGroup::class,
            GetScimUser::class,
            FindScimUsers::class,
            GetScimGroup::class,
            FindScimGroups::class,
        ).associateWith { CALLS }
}

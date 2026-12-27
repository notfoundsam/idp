package idp.audience.admin

import idp.audience.admin.application.command.InviteUser
import idp.audience.admin.application.command.ResendInvitation
import idp.audience.admin.application.command.StartUserImport
import idp.audience.admin.application.command.UploadUserImport
import idp.sharedkernel.bus.Message
import idp.sharedkernel.throttle.ThrottleConfig
import idp.sharedkernel.throttle.ThrottleDimension
import idp.sharedkernel.throttle.ThrottleLimit
import idp.sharedkernel.throttle.ThrottleRule
import java.time.Duration
import kotlin.reflect.KClass

private val HOUR: Duration = Duration.ofHours(1)

/**
 * Each but the upload sends mails from the address every tenant shares, so one stolen admin session must not spend its reputation. An
 * upload costs `worker` a check of 2 MiB.
 */
object AdminThrottleConfig : ThrottleConfig {
    override val rules: Map<KClass<out Message<*>>, List<ThrottleRule>> =
        mapOf(
            InviteUser::class to listOf(ThrottleRule(ThrottleLimit(100, HOUR), ThrottleDimension.USER)),
            ResendInvitation::class to listOf(ThrottleRule(ThrottleLimit(10, HOUR), ThrottleDimension.USER)),
            UploadUserImport::class to listOf(ThrottleRule(ThrottleLimit(20, HOUR), ThrottleDimension.USER)),
            StartUserImport::class to listOf(ThrottleRule(ThrottleLimit(5, HOUR), ThrottleDimension.USER)),
        )
}

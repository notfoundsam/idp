package idp.audience.admin

import idp.audience.admin.application.command.CheckProvisioning
import idp.audience.admin.application.command.ConnectProvisioning
import idp.audience.admin.application.command.InviteUser
import idp.audience.admin.application.command.IssueActivationLinks
import idp.audience.admin.application.command.IssueResetLink
import idp.audience.admin.application.command.ResendInvitation
import idp.audience.admin.application.command.StartUserImport
import idp.audience.admin.application.command.SyncProvisioning
import idp.audience.admin.application.command.UploadUserImport
import idp.audience.admin.application.query.GetAssignedUsers
import idp.audience.admin.application.query.GetOverview
import idp.audience.admin.application.query.ListGroupMembers
import idp.audience.admin.application.query.ListUsers
import idp.audience.admin.application.query.ReadJournal
import idp.sharedkernel.bus.Message
import idp.sharedkernel.throttle.ThrottleConfig
import idp.sharedkernel.throttle.ThrottleDimension
import idp.sharedkernel.throttle.ThrottleLimit
import idp.sharedkernel.throttle.ThrottleRule
import java.time.Duration
import kotlin.reflect.KClass

private val HOUR: Duration = Duration.ofHours(1)

/**
 * An invitation, one sent again and an import send mails from the address every tenant shares, so one stolen admin session must not
 * spend its reputation. An upload costs `worker` a check of 2 MiB. A connection, a check and a full sync make `worker` call an address
 * the admin chose. A link opens an account to whoever holds it. A list shows the logins of people, and so does the audit log, so a
 * stolen session must not copy a large organisation in a few minutes.
 */
object AdminThrottleConfig : ThrottleConfig {
    override val rules: Map<KClass<out Message<*>>, List<ThrottleRule>> =
        mapOf(
            InviteUser::class to listOf(ThrottleRule(ThrottleLimit(100, HOUR), ThrottleDimension.USER)),
            ResendInvitation::class to listOf(ThrottleRule(ThrottleLimit(10, HOUR), ThrottleDimension.USER)),
            IssueActivationLinks::class to listOf(ThrottleRule(ThrottleLimit(60, HOUR), ThrottleDimension.USER)),
            IssueResetLink::class to listOf(ThrottleRule(ThrottleLimit(30, HOUR), ThrottleDimension.USER)),
            UploadUserImport::class to listOf(ThrottleRule(ThrottleLimit(20, HOUR), ThrottleDimension.USER)),
            StartUserImport::class to listOf(ThrottleRule(ThrottleLimit(5, HOUR), ThrottleDimension.USER)),
            ConnectProvisioning::class to listOf(ThrottleRule(ThrottleLimit(30, HOUR), ThrottleDimension.USER)),
            CheckProvisioning::class to listOf(ThrottleRule(ThrottleLimit(30, HOUR), ThrottleDimension.USER)),
            SyncProvisioning::class to listOf(ThrottleRule(ThrottleLimit(10, HOUR), ThrottleDimension.USER)),
            ListUsers::class to listOf(ThrottleRule(ThrottleLimit(600, HOUR), ThrottleDimension.USER)),
            GetAssignedUsers::class to listOf(ThrottleRule(ThrottleLimit(600, HOUR), ThrottleDimension.USER)),
            ListGroupMembers::class to listOf(ThrottleRule(ThrottleLimit(600, HOUR), ThrottleDimension.USER)),
            GetOverview::class to listOf(ThrottleRule(ThrottleLimit(600, HOUR), ThrottleDimension.USER)),
            ReadJournal::class to listOf(ThrottleRule(ThrottleLimit(600, HOUR), ThrottleDimension.USER)),
        )
}

package idp.audience.login.application.command

import idp.authentication.application.AuthenticationService
import idp.authentication.application.CompletedFlow
import idp.authentication.application.FlowAccess
import idp.identity.application.UserNoticeService
import idp.identity.application.UserNoticeView
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.web.DeviceContext

private const val LOGIN_SUCCEEDED = "login.succeeded"
private const val FACTORS = "factors"
private const val DEVICE = "device"
private const val EVICTED = "evicted"

class CompleteFlow(
    val flow: FlowAccess,
    val userAgent: String?,
) : Command<CompletedLogin>

/** [notices] are what the user has to hear of before the browser goes on. */
class CompletedLogin(
    val flow: CompletedFlow,
    val notices: List<UserNoticeView>,
)

class CompleteFlowHandler(
    private val authentication: AuthenticationService,
    private val notices: UserNoticeService,
    private val audit: AuditLog,
) : MessageHandler<CompleteFlow, CompletedLogin> {
    override val messageType = CompleteFlow::class

    /** A flow that proved nothing new is no login, so it leaves no record. The record shares the transaction of the session it reports. */
    override fun handle(message: CompleteFlow): CompletedLogin {
        val ip = clientIp()
        val completed = authentication.completeFlow(message.flow, ip, message.userAgent, DeviceContext.current().token)
        if (completed.session != null) {
            val user = completed.userId
            audit.recordChange(AuditRecord(Actor.User(user), LOGIN_SUCCEEDED, AuditTarget.user(user), ip, details(completed)))
        }
        return CompletedLogin(completed, completed.loginStartedAt?.let { notices.dueAt(completed.userId, it) }.orEmpty())
    }

    private fun details(completed: CompletedFlow): Map<String, String> =
        buildMap {
            put(
                FACTORS,
                completed.factors
                    .map { it.name }
                    .sorted()
                    .joinToString(","),
            )
            val device = completed.device
            put(
                DEVICE,
                when {
                    device == null -> "none"
                    device.renewed -> "renewed"
                    else -> "new"
                },
            )
            if (device != null && device.evicted > 0) put(EVICTED, "${device.evicted}")
        }
}

package idp.audience.account.application.command

import idp.identity.application.UserNoticeService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.security.RequiresFreshAuthentication
import java.util.UUID

/** Says that the user knows of the changes the login showed. A session left open must not wipe a warning, so it needs a fresh login. */
class ConfirmNotices(
    val ids: Set<UUID>,
) : Command<Unit>,
    RequiresFreshAuthentication

class ConfirmNoticesHandler(
    private val notices: UserNoticeService,
) : MessageHandler<ConfirmNotices, Unit> {
    override val messageType = ConfirmNotices::class

    override fun handle(message: ConfirmNotices) {
        val user = currentUser()
        notices.confirm(user.id, message.ids, user, clientIp())
    }
}

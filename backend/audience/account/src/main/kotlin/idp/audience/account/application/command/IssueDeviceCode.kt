package idp.audience.account.application.command

import idp.identity.application.DeviceCodeService
import idp.identity.application.IssuedDeviceCode
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.security.RequiresFreshAuthentication

/** As good as adding a passkey here, so it asks for the same fresh login. */
class IssueDeviceCode :
    Command<IssuedDeviceCode>,
    RequiresFreshAuthentication

class IssueDeviceCodeHandler(
    private val codes: DeviceCodeService,
) : MessageHandler<IssueDeviceCode, IssuedDeviceCode> {
    override val messageType = IssueDeviceCode::class

    override fun handle(message: IssueDeviceCode): IssuedDeviceCode {
        val user = currentUser()
        return codes.issue(user.id, user, clientIp())
    }
}

package idp.audience.admin.application.command

import idp.identity.application.IdentityService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.security.RequiresFeature
import idp.sharedkernel.security.RequiresFreshAuthentication
import idp.sharedkernel.tenant.Feature
import java.util.UUID

/**
 * Null takes the username away. Not a data class: `toString` must not print it. A login decides whose account a password opens, so a
 * stolen session alone must not be enough.
 */
@RequiresFeature(Feature.CONSOLE_USERS)
class ChangeUsername(
    val userId: UUID,
    val username: String?,
) : Command<Unit>,
    RequiresFreshAuthentication

class ChangeUsernameHandler(
    private val identity: IdentityService,
) : MessageHandler<ChangeUsername, Unit> {
    override val messageType = ChangeUsername::class

    override fun handle(message: ChangeUsername) = identity.changeUsername(message.userId, message.username, currentAdmin(), clientIp())
}

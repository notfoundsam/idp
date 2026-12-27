package idp.audience.admin.application.command

import idp.identity.application.CreatedDirectoryToken
import idp.identity.application.DirectoryService
import idp.identity.application.DirectoryTokenService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.security.RequiresFeature
import idp.sharedkernel.security.RequiresFreshAuthentication
import idp.sharedkernel.tenant.Feature
import java.util.UUID

/** Whoever holds the token brings users in and stops them, for up to a year, so a stolen session alone must not be enough. */
@RequiresFeature(Feature.DIRECTORY_IMPORT)
class CreateDirectoryToken(
    val name: String,
    val days: Int,
) : Command<CreatedDirectoryToken>,
    RequiresFreshAuthentication

class CreateDirectoryTokenHandler(
    private val tokens: DirectoryTokenService,
) : MessageHandler<CreateDirectoryToken, CreatedDirectoryToken> {
    override val messageType = CreateDirectoryToken::class

    override fun handle(message: CreateDirectoryToken): CreatedDirectoryToken =
        tokens.create(message.name, message.days, currentAdmin(), clientIp())
}

class RevokeDirectoryToken(
    val tokenId: UUID,
) : Command<Unit>

class RevokeDirectoryTokenHandler(
    private val tokens: DirectoryTokenService,
) : MessageHandler<RevokeDirectoryToken, Unit> {
    override val messageType = RevokeDirectoryToken::class

    override fun handle(message: RevokeDirectoryToken) = tokens.revoke(message.tokenId, currentAdmin(), clientIp())
}

/** Cannot be undone at once: the directory has to be set up again and to go over every user. */
class DisconnectDirectory :
    Command<Unit>,
    RequiresFreshAuthentication

class DisconnectDirectoryHandler(
    private val directory: DirectoryService,
) : MessageHandler<DisconnectDirectory, Unit> {
    override val messageType = DisconnectDirectory::class

    override fun handle(message: DisconnectDirectory) = directory.disconnect(currentAdmin(), clientIp())
}

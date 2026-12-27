package idp.audience.scim.application.command

import idp.audience.scim.application.clientIp
import idp.audience.scim.application.currentDirectory
import idp.authentication.application.AuthenticationService
import idp.identity.application.DirectoryChange
import idp.identity.application.DirectoryService
import idp.identity.application.DirectoryUser
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.security.RequiresFeature
import idp.sharedkernel.tenant.Feature
import java.util.UUID

/** Not a data class: `toString` must not print the address. */
@RequiresFeature(Feature.DIRECTORY_IMPORT)
class CreateScimUser(
    val email: String,
    val change: DirectoryChange,
) : Command<DirectoryUser>

class CreateScimUserHandler(
    private val directory: DirectoryService,
) : MessageHandler<CreateScimUser, DirectoryUser> {
    override val messageType = CreateScimUser::class

    override fun handle(message: CreateScimUser): DirectoryUser =
        directory.create(message.email, message.change, currentDirectory(), clientIp()).user
}

@RequiresFeature(Feature.DIRECTORY_IMPORT)
class ChangeScimUser(
    val userId: UUID,
    val change: DirectoryChange,
) : Command<DirectoryUser>

/** The block and the end of the sessions share one transaction, as for a block by an admin. */
class ChangeScimUserHandler(
    private val directory: DirectoryService,
    private val authentication: AuthenticationService,
) : MessageHandler<ChangeScimUser, DirectoryUser> {
    override val messageType = ChangeScimUser::class

    override fun handle(message: ChangeScimUser): DirectoryUser {
        val outcome = directory.change(message.userId, message.change, currentDirectory(), clientIp())
        if (outcome.stopped) authentication.revokeUserSessions(message.userId, currentDirectory(), clientIp())
        return outcome.user
    }
}

/** Blocks the user and lets go of them. Only an admin erases. */
@RequiresFeature(Feature.DIRECTORY_IMPORT)
class DeleteScimUser(
    val userId: UUID,
) : Command<Unit>

class DeleteScimUserHandler(
    private val directory: DirectoryService,
    private val authentication: AuthenticationService,
) : MessageHandler<DeleteScimUser, Unit> {
    override val messageType = DeleteScimUser::class

    override fun handle(message: DeleteScimUser) {
        directory.release(message.userId, currentDirectory(), clientIp())
        authentication.revokeUserSessions(message.userId, currentDirectory(), clientIp())
    }
}

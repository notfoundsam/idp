package idp.audience.admin.application.command

import idp.authentication.application.AuthenticationService
import idp.identity.application.IdentityService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.security.RequiresFeature
import idp.sharedkernel.security.RequiresFreshAuthentication
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.tenant.Feature
import java.util.UUID

/**
 * The role is read on every request, so a live session of the user gets the new one on its next request.
 * An admin role outlives the session that granted it, so a stolen session alone must not be enough.
 */
@RequiresFeature(Feature.CONSOLE_USERS)
class PromoteToAdmin(
    val userId: UUID,
) : Command<Unit>,
    RequiresFreshAuthentication

class PromoteToAdminHandler(
    private val identity: IdentityService,
) : MessageHandler<PromoteToAdmin, Unit> {
    override val messageType = PromoteToAdmin::class

    override fun handle(message: PromoteToAdmin) = identity.changeRole(message.userId, UserRole.TENANT_ADMIN, currentAdmin(), clientIp())
}

/**
 * Free on every plan, so a downgraded tenant can still take the role from a co-admin. The live sessions of the user lose it on
 * their next request. A stolen session alone must not oust the other admins.
 */
class DemoteToUser(
    val userId: UUID,
) : Command<Unit>,
    RequiresFreshAuthentication

class DemoteToUserHandler(
    private val identity: IdentityService,
) : MessageHandler<DemoteToUser, Unit> {
    override val messageType = DemoteToUser::class

    override fun handle(message: DemoteToUser) = identity.changeRole(message.userId, UserRole.USER, currentAdmin(), clientIp())
}

class BlockUser(
    val userId: UUID,
) : Command<Unit>

/** The block and the end of the sessions share one transaction, so a block that rolled back leaves the sessions alone. */
class BlockUserHandler(
    private val identity: IdentityService,
    private val authentication: AuthenticationService,
) : MessageHandler<BlockUser, Unit> {
    override val messageType = BlockUser::class

    override fun handle(message: BlockUser) {
        val admin = currentAdmin()
        val ip = clientIp()
        identity.block(message.userId, admin, ip)
        authentication.revokeUserSessions(message.userId, admin, ip)
    }
}

class UnblockUser(
    val userId: UUID,
) : Command<Unit>

class UnblockUserHandler(
    private val identity: IdentityService,
) : MessageHandler<UnblockUser, Unit> {
    override val messageType = UnblockUser::class

    override fun handle(message: UnblockUser) = identity.unblock(message.userId, currentAdmin(), clientIp())
}

/** Cannot be undone, so a stolen session alone must not be enough. The sessions and logins in progress leave with the row by FK. */
class EraseUser(
    val userId: UUID,
) : Command<Unit>,
    RequiresFreshAuthentication

class EraseUserHandler(
    private val identity: IdentityService,
) : MessageHandler<EraseUser, Unit> {
    override val messageType = EraseUser::class

    override fun handle(message: EraseUser) = identity.eraseUser(message.userId, currentAdmin(), clientIp())
}

/** Opens the account to whoever holds the password, so a stolen session alone must not be enough. */
class ResetMfa(
    val userId: UUID,
) : Command<Unit>,
    RequiresFreshAuthentication

/** A session opened with the old factors must not outlive them, so it ends in the same transaction. */
class ResetMfaHandler(
    private val identity: IdentityService,
    private val authentication: AuthenticationService,
) : MessageHandler<ResetMfa, Unit> {
    override val messageType = ResetMfa::class

    override fun handle(message: ResetMfa) {
        val admin = currentAdmin()
        val ip = clientIp()
        identity.resetMfa(message.userId, admin, ip)
        authentication.revokeUserSessions(message.userId, admin, ip)
    }
}

/** Hands the account from a mailbox to whoever gets the next link of an admin, so a stolen session alone must not be enough. */
class RemoveEmail(
    val userId: UUID,
) : Command<Unit>,
    RequiresFreshAuthentication

/** Whoever added the email may be signed in, so their sessions end in the same transaction. */
class RemoveEmailHandler(
    private val identity: IdentityService,
    private val authentication: AuthenticationService,
) : MessageHandler<RemoveEmail, Unit> {
    override val messageType = RemoveEmail::class

    override fun handle(message: RemoveEmail) {
        val admin = currentAdmin()
        val ip = clientIp()
        identity.removeEmail(message.userId, admin, ip)
        authentication.revokeUserSessions(message.userId, admin, ip)
    }
}

package idp.audience.admin.application.command

import idp.identity.application.GroupService
import idp.identity.application.IdentityService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.security.MayRequireFeatures
import idp.sharedkernel.security.RequiresFeature
import idp.sharedkernel.security.RequiresFreshAuthentication
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.tenant.Feature
import java.util.UUID

/**
 * Not a data class: `toString` must not print the logins or the name. The mail with the link leaves from `worker`, so the token never
 * gets here. Without an email nothing is mailed, and [IssueActivationLinks] gives the admin a link to hand over.
 * The invited mailbox may get the admin role and keeps the account after the session is gone, so a stolen session alone must not be enough.
 * [groupIds] let the user into the services of the groups from the start, which a plan without groups does not have.
 */
@RequiresFeature(Feature.CONSOLE_USERS)
class InviteUser(
    val email: String?,
    val role: UserRole,
    val groupIds: Set<UUID> = emptySet(),
    val username: String? = null,
    val name: String? = null,
) : Command<UUID>,
    RequiresFreshAuthentication,
    MayRequireFeatures {
    override val alsoRequired get() = if (groupIds.isEmpty()) emptySet() else setOf(Feature.GROUPS)
}

/** One transaction, so a group that is not there or belongs to the directory invites nobody. */
class InviteUserHandler(
    private val identity: IdentityService,
    private val groups: GroupService,
) : MessageHandler<InviteUser, UUID> {
    override val messageType = InviteUser::class

    override fun handle(message: InviteUser): UUID {
        val user =
            identity.invite(
                message.email,
                message.role,
                currentAdmin(),
                clientIp(),
                name = message.name,
                username = message.username,
            )
        message.groupIds.forEach { groups.addMembers(it, listOf(user), currentAdmin(), clientIp()) }
        return user
    }
}

class ResendInvitation(
    val userId: UUID,
) : Command<Unit>

class ResendInvitationHandler(
    private val identity: IdentityService,
) : MessageHandler<ResendInvitation, Unit> {
    override val messageType = ResendInvitation::class

    override fun handle(message: ResendInvitation) = identity.resendInvitation(message.userId, currentAdmin(), clientIp())
}

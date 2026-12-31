package idp.audience.admin.application.command

import idp.identity.application.AccessLink
import idp.identity.application.AccessLinkService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.security.RequiresFreshAuthentication
import java.util.UUID

/**
 * Links for invited users without an email, whom no mail reaches, see ADR-026. Whoever holds one owns the account from then on, so a
 * stolen session alone must not be enough.
 */
class IssueActivationLinks(
    val userIds: Set<UUID>,
) : Command<List<AccessLink>>,
    RequiresFreshAuthentication

class IssueActivationLinksHandler(
    private val links: AccessLinkService,
) : MessageHandler<IssueActivationLinks, List<AccessLink>> {
    override val messageType = IssueActivationLinks::class

    override fun handle(message: IssueActivationLinks) = links.issueActivations(message.userIds, currentAdmin(), clientIp())
}

/** The same for an active user who forgot the password. */
class IssueResetLink(
    val userId: UUID,
) : Command<AccessLink>,
    RequiresFreshAuthentication

class IssueResetLinkHandler(
    private val links: AccessLinkService,
) : MessageHandler<IssueResetLink, AccessLink> {
    override val messageType = IssueResetLink::class

    override fun handle(message: IssueResetLink) = links.issueReset(message.userId, currentAdmin(), clientIp())
}

package idp.audience.admin.application.query

import idp.audit.application.AuditEntryView
import idp.audit.application.AuditService
import idp.federation.application.FederationService
import idp.federation.application.SpAccess
import idp.identity.application.DirectoryTokenService
import idp.identity.application.GroupService
import idp.identity.application.IdentityService
import idp.identity.application.UserNotFound
import idp.identity.application.UserView
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query
import java.util.UUID

private const val CARD_EVENTS = 20

/** Not a data class: `toString` must not print the email or the name. */
class UserCard(
    val user: UserView,
    val email: String,
    val name: String?,
    val access: List<SpAccess>,
    val groups: Map<UUID, String>,
    val events: List<AuditEntryView>,
    val names: Map<UUID, String>,
)

class GetUserCard(
    val userId: UUID,
) : Query<UserCard>

/** One query over `identity`, `federation` and `audit`, so the card reads all three in one transaction. */
class GetUserCardHandler(
    private val identity: IdentityService,
    private val groups: GroupService,
    private val federation: FederationService,
    private val audit: AuditService,
    tokens: DirectoryTokenService,
) : MessageHandler<GetUserCard, UserCard> {
    private val names = ActorNames(federation, tokens)

    override val messageType = GetUserCard::class

    override fun handle(message: GetUserCard): UserCard {
        val id = message.userId
        val user = identity.user(id) ?: throw UserNotFound(id)
        val events = audit.read(CARD_EVENTS, target = AuditTarget.user(id))
        return UserCard(
            user,
            checkNotNull(identity.emailOf(id)),
            identity.profile(id)?.name,
            federation.accessOf(id),
            groups.groupsOf(id),
            events,
            names.of(events),
        )
    }
}

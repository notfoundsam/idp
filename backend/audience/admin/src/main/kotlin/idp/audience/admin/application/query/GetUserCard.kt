package idp.audience.admin.application.query

import idp.audit.application.AuditEntryView
import idp.audit.application.AuditFilter
import idp.audit.application.AuditService
import idp.federation.application.FederationService
import idp.federation.application.SpAccess
import idp.identity.application.AccessLinkService
import idp.identity.application.GroupService
import idp.identity.application.IdentityService
import idp.identity.application.LoginsView
import idp.identity.application.UserNotFound
import idp.identity.application.UserView
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query
import java.time.Instant
import java.util.UUID

private const val CARD_EVENTS = 20

/** [linkUntil] is how long a link an admin handed over works. Not a data class: `toString` must not print the logins or the name. */
class UserCard(
    val user: UserView,
    val logins: LoginsView,
    val linkUntil: Instant?,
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
    private val links: AccessLinkService,
    private val groups: GroupService,
    private val federation: FederationService,
    private val audit: AuditService,
    private val names: JournalNames,
) : MessageHandler<GetUserCard, UserCard> {
    override val messageType = GetUserCard::class

    override fun handle(message: GetUserCard): UserCard {
        val id = message.userId
        val user = identity.user(id) ?: throw UserNotFound(id)
        val events = audit.read(CARD_EVENTS, filter = AuditFilter(AuditTarget.user(id)))
        return UserCard(
            user,
            identity.loginsOf(id) ?: throw UserNotFound(id),
            links.liveUntil(id),
            identity.profile(id)?.name,
            federation.accessOf(id),
            groups.groupsOf(id),
            events,
            names.ofActors(events),
        )
    }
}

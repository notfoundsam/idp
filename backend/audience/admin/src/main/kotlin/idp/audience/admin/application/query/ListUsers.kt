package idp.audience.admin.application.query

import idp.audience.admin.application.command.currentAdmin
import idp.audit.application.AuditService
import idp.federation.application.FederationService
import idp.federation.application.ServiceProviderNotFound
import idp.identity.application.GroupNotFound
import idp.identity.application.GroupService
import idp.identity.application.IdentityService
import idp.identity.application.PeopleFilter
import idp.identity.application.PersonView
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.security.UserStatus
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.web.ClientIp
import java.time.Duration
import java.util.UUID

private const val USERS_LISTED = "users.listed"
private val ONCE_IN: Duration = Duration.ofHours(1)

/**
 * [groupId] keeps its members, [spId] everybody who gets into the Service Provider, also through a group, and [awaitingLink] the invited
 * without an email who hold no link that works. [holdingLink] keeps those who hold one.
 */
class ListUsers(
    val limit: Int,
    val offset: Int = 0,
    val role: UserRole? = null,
    val status: UserStatus? = null,
    val groupId: UUID? = null,
    val spId: UUID? = null,
    val awaitingLink: Boolean = false,
    val holdingLink: Boolean = false,
) : Query<UsersPage>

/** [total] counts everybody the filters keep, on whatever page. */
class UsersPage(
    val users: List<PersonView>,
    val total: Int,
)

/** One query over `identity` and `federation`, so the page and what narrows it come from one transaction. */
class ListUsersHandler(
    private val identity: IdentityService,
    private val groups: GroupService,
    private val federation: FederationService,
    private val listed: ListedUsers,
) : MessageHandler<ListUsers, UsersPage> {
    override val messageType = ListUsers::class

    override fun handle(message: ListUsers): UsersPage {
        val members =
            message.groupId?.let { id ->
                groups.group(id) ?: throw GroupNotFound(id)
                groups.membersOf(setOf(id))
            }
        val admitted =
            message.spId?.let { id ->
                federation.serviceProvider(id) ?: throw ServiceProviderNotFound(id)
                federation.peopleOf(id)
            }
        val among = if (members != null && admitted != null) members intersect admitted else members ?: admitted
        listed.record()
        val filter = PeopleFilter(message.role, message.status, among, message.awaitingLink, message.holdingLink)
        return UsersPage(identity.people(filter, message.limit, message.offset), identity.countPeople(filter))
    }
}

/**
 * Whoever holds the session of an admin can read who works for the tenant from a list, so the journal says that one was read. Once an
 * hour for each admin: a record per page would bury the rest.
 */
class ListedUsers(
    private val audit: AuditService,
) {
    fun record() {
        val target = AuditTarget.tenant(TenantContext.current().tenantId)
        audit.recordOnceIn(ONCE_IN, AuditRecord(currentAdmin(), USERS_LISTED, target, ClientIp.currentOrNull()?.address))
    }
}

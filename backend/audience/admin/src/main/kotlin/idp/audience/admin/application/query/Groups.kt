package idp.audience.admin.application.query

import idp.federation.application.FederationService
import idp.federation.application.ServiceProviderNotFound
import idp.federation.application.ServiceProviderView
import idp.identity.application.GroupNotFound
import idp.identity.application.GroupService
import idp.identity.application.GroupView
import idp.identity.application.IdentityService
import idp.identity.application.PersonView
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query
import java.util.UUID

class ListGroups : Query<List<GroupView>>

class ListGroupsHandler(
    private val groups: GroupService,
) : MessageHandler<ListGroups, List<GroupView>> {
    override val messageType = ListGroups::class

    override fun handle(message: ListGroups): List<GroupView> = groups.groups()
}

class GroupCard(
    val group: GroupView,
    val serviceProviders: List<ServiceProviderView>,
)

class GetGroup(
    val groupId: UUID,
) : Query<GroupCard>

/** One query over `identity` and `federation`, so the group and what it opens come from one transaction. */
class GetGroupHandler(
    private val groups: GroupService,
    private val federation: FederationService,
) : MessageHandler<GetGroup, GroupCard> {
    override val messageType = GetGroup::class

    override fun handle(message: GetGroup): GroupCard {
        val group = groups.group(message.groupId) ?: throw GroupNotFound(message.groupId)
        return GroupCard(group, federation.servicesOfGroup(group.id))
    }
}

class ListGroupMembers(
    val groupId: UUID,
    val after: UUID?,
    val limit: Int,
) : Query<List<PersonView>>

class ListGroupMembersHandler(
    private val groups: GroupService,
    private val identity: IdentityService,
    private val listed: ListedUsers,
) : MessageHandler<ListGroupMembers, List<PersonView>> {
    override val messageType = ListGroupMembers::class

    override fun handle(message: ListGroupMembers): List<PersonView> {
        val page = groups.members(message.groupId, message.after, message.limit).map { it.id }
        listed.record()
        val people = identity.people(page)
        return page.mapNotNull(people::get)
    }
}

class GetAssignedGroups(
    val spId: UUID,
) : Query<List<GroupView>>

class GetAssignedGroupsHandler(
    private val federation: FederationService,
    private val groups: GroupService,
) : MessageHandler<GetAssignedGroups, List<GroupView>> {
    override val messageType = GetAssignedGroups::class

    override fun handle(message: GetAssignedGroups): List<GroupView> {
        federation.serviceProvider(message.spId) ?: throw ServiceProviderNotFound(message.spId)
        val assigned = federation.assignedGroups(message.spId)
        return groups.groups().filter { it.id in assigned }
    }
}

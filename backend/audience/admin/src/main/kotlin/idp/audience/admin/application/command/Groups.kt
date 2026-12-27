package idp.audience.admin.application.command

import idp.federation.application.FederationService
import idp.identity.application.GroupService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.security.RequiresFeature
import idp.sharedkernel.security.RequiresFreshAuthentication
import idp.sharedkernel.tenant.Feature
import java.util.UUID

@RequiresFeature(Feature.GROUPS)
class CreateGroup(
    val name: String,
    val description: String?,
) : Command<UUID>

class CreateGroupHandler(
    private val groups: GroupService,
) : MessageHandler<CreateGroup, UUID> {
    override val messageType = CreateGroup::class

    override fun handle(message: CreateGroup): UUID = groups.create(message.name, message.description, currentAdmin(), clientIp())
}

/** Returns the version. */
@RequiresFeature(Feature.GROUPS)
class ChangeGroup(
    val groupId: UUID,
    val name: String,
    val description: String?,
    val version: Long,
) : Command<Long>

class ChangeGroupHandler(
    private val groups: GroupService,
) : MessageHandler<ChangeGroup, Long> {
    override val messageType = ChangeGroup::class

    override fun handle(message: ChangeGroup): Long =
        groups.change(message.groupId, message.name, message.description, message.version, currentAdmin(), clientIp())
}

/** Cannot be undone: the memberships and the assignments leave with it. */
class DeleteGroup(
    val groupId: UUID,
) : Command<Unit>,
    RequiresFreshAuthentication

class DeleteGroupHandler(
    private val groups: GroupService,
) : MessageHandler<DeleteGroup, Unit> {
    override val messageType = DeleteGroup::class

    override fun handle(message: DeleteGroup) = groups.delete(message.groupId, currentAdmin(), clientIp())
}

/** Lets each user into every service of the group, so it needs a fresh login like assigning them. */
@RequiresFeature(Feature.GROUPS)
class AddGroupMembers(
    val groupId: UUID,
    val userIds: List<UUID>,
) : Command<Unit>,
    RequiresFreshAuthentication

class AddGroupMembersHandler(
    private val groups: GroupService,
) : MessageHandler<AddGroupMembers, Unit> {
    override val messageType = AddGroupMembers::class

    override fun handle(message: AddGroupMembers) = groups.addMembers(message.groupId, message.userIds, currentAdmin(), clientIp())
}

class RemoveGroupMembers(
    val groupId: UUID,
    val userIds: List<UUID>,
) : Command<Unit>

class RemoveGroupMembersHandler(
    private val groups: GroupService,
) : MessageHandler<RemoveGroupMembers, Unit> {
    override val messageType = RemoveGroupMembers::class

    override fun handle(message: RemoveGroupMembers) = groups.removeMembers(message.groupId, message.userIds, currentAdmin(), clientIp())
}

/** Lets every member into the Service Provider, those who join later too, so it needs a fresh login like assigning them. */
@RequiresFeature(Feature.GROUPS)
class AssignGroups(
    val spId: UUID,
    val groupIds: List<UUID>,
) : Command<Unit>,
    RequiresFreshAuthentication

class AssignGroupsHandler(
    private val federation: FederationService,
) : MessageHandler<AssignGroups, Unit> {
    override val messageType = AssignGroups::class

    override fun handle(message: AssignGroups) = federation.assignGroups(message.spId, message.groupIds, currentAdmin(), clientIp())
}

class UnassignGroups(
    val spId: UUID,
    val groupIds: List<UUID>,
) : Command<Unit>

class UnassignGroupsHandler(
    private val federation: FederationService,
) : MessageHandler<UnassignGroups, Unit> {
    override val messageType = UnassignGroups::class

    override fun handle(message: UnassignGroups) = federation.unassignGroups(message.spId, message.groupIds, currentAdmin(), clientIp())
}

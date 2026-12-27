package idp.audience.scim.application.command

import idp.audience.scim.application.clientIp
import idp.audience.scim.application.currentDirectory
import idp.identity.application.DirectoryGroup
import idp.identity.application.GroupService
import idp.identity.application.MemberEdit
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.security.RequiresFeature
import idp.sharedkernel.tenant.Feature
import java.util.UUID

@RequiresFeature(Feature.DIRECTORY_IMPORT)
class CreateScimGroup(
    val name: String,
    val externalId: String?,
    val members: Set<UUID>,
) : Command<DirectoryGroup>

class CreateScimGroupHandler(
    private val groups: GroupService,
) : MessageHandler<CreateScimGroup, DirectoryGroup> {
    override val messageType = CreateScimGroup::class

    override fun handle(message: CreateScimGroup): DirectoryGroup =
        groups.createManaged(message.name, message.externalId, message.members, currentDirectory(), clientIp())
}

/** What is null stays as it is. */
@RequiresFeature(Feature.DIRECTORY_IMPORT)
class ChangeScimGroup(
    val groupId: UUID,
    val name: String?,
    val externalId: String?,
    val members: List<MemberEdit>,
) : Command<DirectoryGroup>

class ChangeScimGroupHandler(
    private val groups: GroupService,
) : MessageHandler<ChangeScimGroup, DirectoryGroup> {
    override val messageType = ChangeScimGroup::class

    override fun handle(message: ChangeScimGroup): DirectoryGroup =
        groups.changeManaged(message.groupId, message.name, message.externalId, message.members, currentDirectory(), clientIp())
}

@RequiresFeature(Feature.DIRECTORY_IMPORT)
class DeleteScimGroup(
    val groupId: UUID,
) : Command<Unit>

class DeleteScimGroupHandler(
    private val groups: GroupService,
) : MessageHandler<DeleteScimGroup, Unit> {
    override val messageType = DeleteScimGroup::class

    override fun handle(message: DeleteScimGroup) = groups.deleteManaged(message.groupId, currentDirectory(), clientIp())
}

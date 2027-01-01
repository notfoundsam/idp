package idp.audience.scim.application.query

import idp.audience.scim.application.Listed
import idp.identity.application.DirectoryGroup
import idp.identity.application.DirectoryService
import idp.identity.application.DirectoryUser
import idp.identity.application.GroupNotFound
import idp.identity.application.GroupService
import idp.identity.application.UserNotFound
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query
import idp.sharedkernel.security.RequiresFeature
import idp.sharedkernel.tenant.Feature
import java.util.UUID

/** What a directory looks for. By name or ID it finds a user nobody manages yet, so it can take over people who are there. */
sealed interface Wanted {
    data class ByName(
        val value: String,
    ) : Wanted

    data class ByEmail(
        val value: String,
    ) : Wanted

    data class ByExternalId(
        val value: String,
    ) : Wanted

    data class Page(
        val offset: Int,
        val limit: Int,
    ) : Wanted
}

@RequiresFeature(Feature.DIRECTORY_IMPORT)
class GetScimUser(
    val userId: UUID,
) : Query<DirectoryUser>

class GetScimUserHandler(
    private val directory: DirectoryService,
) : MessageHandler<GetScimUser, DirectoryUser> {
    override val messageType = GetScimUser::class

    override fun handle(message: GetScimUser): DirectoryUser = directory.find(message.userId) ?: throw UserNotFound(message.userId)
}

/** Not a data class: `toString` must not print a login. */
@RequiresFeature(Feature.DIRECTORY_IMPORT)
class FindScimUsers(
    val wanted: Wanted,
) : Query<Listed<DirectoryUser>>

class FindScimUsersHandler(
    private val directory: DirectoryService,
) : MessageHandler<FindScimUsers, Listed<DirectoryUser>> {
    override val messageType = FindScimUsers::class

    override fun handle(message: FindScimUsers): Listed<DirectoryUser> =
        when (val wanted = message.wanted) {
            is Wanted.ByName -> one(directory.findByLogin(wanted.value))
            is Wanted.ByEmail -> one(directory.findByEmail(wanted.value))
            is Wanted.ByExternalId -> one(directory.findByExternalId(wanted.value))
            is Wanted.Page -> directory.managed(wanted.offset, wanted.limit).let { (users, total) -> Listed(users, total) }
        }

    private fun one(user: DirectoryUser?) = Listed(listOfNotNull(user), if (user == null) 0 else 1)
}

@RequiresFeature(Feature.DIRECTORY_IMPORT)
class GetScimGroup(
    val groupId: UUID,
    val withMembers: Boolean,
) : Query<DirectoryGroup>

class GetScimGroupHandler(
    private val groups: GroupService,
) : MessageHandler<GetScimGroup, DirectoryGroup> {
    override val messageType = GetScimGroup::class

    override fun handle(message: GetScimGroup): DirectoryGroup =
        groups.managedGroup(message.groupId, message.withMembers) ?: throw GroupNotFound(message.groupId)
}

@RequiresFeature(Feature.DIRECTORY_IMPORT)
class FindScimGroups(
    val wanted: Wanted,
) : Query<Listed<DirectoryGroup>>

class FindScimGroupsHandler(
    private val groups: GroupService,
) : MessageHandler<FindScimGroups, Listed<DirectoryGroup>> {
    override val messageType = FindScimGroups::class

    override fun handle(message: FindScimGroups): Listed<DirectoryGroup> =
        when (val wanted = message.wanted) {
            is Wanted.ByEmail -> Listed(emptyList(), 0)
            is Wanted.ByName -> groups.managedByName(wanted.value).let { Listed(it, it.size) }
            is Wanted.ByExternalId -> groups.managedByExternalId(wanted.value).let { Listed(it, it.size) }
            is Wanted.Page -> groups.managed(wanted.offset, wanted.limit).let { (found, total) -> Listed(found, total) }
        }
}

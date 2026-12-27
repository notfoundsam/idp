package idp.audience.admin.web

import idp.audience.admin.application.command.AddGroupMembers
import idp.audience.admin.application.command.AssignGroups
import idp.audience.admin.application.command.ChangeGroup
import idp.audience.admin.application.command.CreateGroup
import idp.audience.admin.application.command.DeleteGroup
import idp.audience.admin.application.command.RemoveGroupMembers
import idp.audience.admin.application.command.UnassignGroups
import idp.audience.admin.application.query.GetAssignedGroups
import idp.audience.admin.application.query.GetGroup
import idp.audience.admin.application.query.ListGroupMembers
import idp.audience.admin.application.query.ListGroups
import idp.identity.application.GroupView
import idp.sharedkernel.bus.CommandBus
import idp.sharedkernel.bus.QueryBus
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import java.util.UUID

private const val MEMBERS_PAGE = 100

/** Below what a tenant can have, and about 20 KiB of IDs. */
private const val MAX_GROUPS_PER_CALL = 500

data class GroupRequest(
    val name: String,
    val description: String? = null,
)

data class GroupListRequest(
    val groupIds: List<UUID?>,
)

data class GroupSummaryResponse(
    val id: UUID,
    val name: String,
    val description: String?,
    val members: Int,
    val managed: Boolean,
)

data class GroupsResponse(
    val groups: List<GroupSummaryResponse>,
)

data class GroupResponse(
    val id: UUID,
    val name: String,
    val description: String?,
    val members: Int,
    val managed: Boolean,
    val serviceProviders: List<AssignedServiceProviderResponse>,
)

/** [next] asks for the page after this one, null on the last. */
data class GroupMembersResponse(
    val users: List<AssignedUserResponse>,
    val next: UUID?,
)

private fun GroupView.summary() = GroupSummaryResponse(id, name, description, members, managed)

private fun GroupListRequest.ids(): List<UUID> {
    if (groupIds.isEmpty() || groupIds.size > MAX_GROUPS_PER_CALL) throw ResponseStatusException(HttpStatus.BAD_REQUEST)
    return groupIds.map { it ?: throw ResponseStatusException(HttpStatus.BAD_REQUEST) }
}

@RestController
@RequestMapping("/api/admin")
class AdminGroupsController(
    private val commands: CommandBus,
    private val queries: QueryBus,
) {
    @GetMapping("/groups")
    fun groups() = GroupsResponse(queries.ask(ListGroups()).map { it.summary() })

    @PostMapping("/groups")
    @ResponseStatus(HttpStatus.CREATED)
    fun create(
        @RequestBody request: GroupRequest,
    ) = CreatedResponse(commands.dispatch(CreateGroup(request.name, request.description)))

    /** The name and the description are read and replaced as a whole, so their version travels as the `ETag`. */
    @GetMapping("/groups/{id}")
    fun group(
        @PathVariable id: UUID,
    ): ResponseEntity<GroupResponse> {
        val card = queries.ask(GetGroup(id))
        val services = card.serviceProviders.map { AssignedServiceProviderResponse(it.id, it.entityId, it.name) }
        val body = card.group.run { GroupResponse(this.id, name, description, members, managed, services) }
        return ResponseEntity.ok().eTag(etag(card.group.version)).body(body)
    }

    @PutMapping("/groups/{id}")
    fun change(
        @PathVariable id: UUID,
        @RequestHeader(HttpHeaders.IF_MATCH, required = false) ifMatch: String?,
        @RequestBody request: GroupRequest,
    ): ResponseEntity<Void> {
        val saved = commands.dispatch(ChangeGroup(id, request.name, request.description, versionOf(ifMatch)))
        return ResponseEntity.noContent().eTag(etag(saved)).build()
    }

    @DeleteMapping("/groups/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(
        @PathVariable id: UUID,
    ) = commands.dispatch(DeleteGroup(id))

    /** By ID like the users of a Service Provider. One more member than shown tells whether there is a next page. */
    @GetMapping("/groups/{id}/members")
    fun members(
        @PathVariable id: UUID,
        @RequestParam("after", required = false) after: UUID?,
    ): GroupMembersResponse {
        val read = queries.ask(ListGroupMembers(id, after, MEMBERS_PAGE + 1))
        val page = read.take(MEMBERS_PAGE)
        val next = if (read.size > MEMBERS_PAGE) page.last().id else null
        return GroupMembersResponse(page.map { AssignedUserResponse(it.id, it.role, it.status) }, next)
    }

    @PostMapping("/groups/{id}/members")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun addMembers(
        @PathVariable id: UUID,
        @RequestBody request: UserListRequest,
    ) = commands.dispatch(AddGroupMembers(id, request.ids()))

    @PostMapping("/groups/{id}/members/removal")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun removeMembers(
        @PathVariable id: UUID,
        @RequestBody request: UserListRequest,
    ) = commands.dispatch(RemoveGroupMembers(id, request.ids()))

    @GetMapping("/service-providers/{id}/groups")
    fun assignedGroups(
        @PathVariable id: UUID,
    ) = GroupsResponse(queries.ask(GetAssignedGroups(id)).map { it.summary() })

    @PostMapping("/service-providers/{id}/groups")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun assign(
        @PathVariable id: UUID,
        @RequestBody request: GroupListRequest,
    ) = commands.dispatch(AssignGroups(id, request.ids()))

    @PostMapping("/service-providers/{id}/groups/removal")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun unassign(
        @PathVariable id: UUID,
        @RequestBody request: GroupListRequest,
    ) = commands.dispatch(UnassignGroups(id, request.ids()))
}

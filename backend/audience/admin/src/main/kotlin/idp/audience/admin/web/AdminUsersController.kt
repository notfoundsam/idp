package idp.audience.admin.web

import idp.audience.admin.application.command.BlockUser
import idp.audience.admin.application.command.DemoteToUser
import idp.audience.admin.application.command.EndAllSessions
import idp.audience.admin.application.command.EndUserSessions
import idp.audience.admin.application.command.EraseUser
import idp.audience.admin.application.command.InviteUser
import idp.audience.admin.application.command.PromoteToAdmin
import idp.audience.admin.application.command.ResendInvitation
import idp.audience.admin.application.command.ResetMfa
import idp.audience.admin.application.command.UnblockUser
import idp.audience.admin.application.query.FindUserByEmail
import idp.audience.admin.application.query.GetUserCard
import idp.audience.admin.application.query.ListUsers
import idp.audience.admin.application.query.UserCard
import idp.audit.application.AuditEntryView
import idp.identity.application.DirectoryState
import idp.identity.application.PeopleCursor
import idp.identity.application.UserView
import idp.sharedkernel.bus.CommandBus
import idp.sharedkernel.bus.QueryBus
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.security.UserStatus
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import java.time.Instant
import java.util.UUID

private const val DEFAULT_PAGE = 50
private const val MAX_PAGE = 100

/** Not a data class: `toString` must not print the email. */
class InvitationRequest(
    val email: String,
    val role: UserRole,
    val groupIds: List<UUID?>? = null,
)

data class RoleChangeRequest(
    val role: UserRole,
)

data class InvitedUserResponse(
    val id: UUID,
)

/** Not a data class: `toString` must not print the email. */
class UserSearchRequest(
    val email: String,
)

data class FoundUserResponse(
    val id: UUID,
    val role: UserRole,
    val status: UserStatus,
)

data class UserSearchResponse(
    val users: List<FoundUserResponse>,
)

data class UserCursorResponse(
    val before: Instant,
    val beforeId: UUID,
)

/** [next] holds the query parameters of the page after this one, null on the last. */
class UsersResponse(
    val users: List<ListedUserResponse>,
    val next: UserCursorResponse?,
)

data class AssignedServiceProviderResponse(
    val id: UUID,
    val entityId: String,
    val name: String,
)

/** [direct] and [groups] say how the user gets in: assigned themselves, as a member of the named groups, or both. */
data class ReachedServiceProviderResponse(
    val id: UUID,
    val entityId: String,
    val name: String,
    val direct: Boolean,
    val groups: List<String>,
)

data class GroupOfUserResponse(
    val id: UUID,
    val name: String,
)

/** The IP and the details of a record stay out of the card, see `docs/security/authorization.md`. Not a data class: [actorName] can be an email. */
class UserEventResponse(
    val id: UUID,
    val occurredAt: Instant,
    val action: String,
    val actorType: ActorType,
    val actorId: UUID?,
    val actorName: String?,
)

/** What the directory of the tenant says of a user it manages. */
enum class DirectoryStatus {
    ACTIVE,
    INACTIVE,
}

/** Null for a user no directory manages, those it deleted included. */
private fun UserView.directoryStatus(): DirectoryStatus? =
    when (directory) {
        DirectoryState.ACTIVE -> DirectoryStatus.ACTIVE
        DirectoryState.INACTIVE -> DirectoryStatus.INACTIVE
        DirectoryState.RELEASED, null -> null
    }

/** Not a data class: `toString` must not print the email or the name. */
class UserCardResponse(
    val id: UUID,
    val email: String,
    val name: String?,
    val role: UserRole,
    val status: UserStatus,
    val serviceProviders: List<ReachedServiceProviderResponse>,
    val groups: List<GroupOfUserResponse>,
    val directory: DirectoryStatus?,
    val events: List<UserEventResponse>,
)

private fun AuditEntryView.response(names: Map<UUID, String>): UserEventResponse {
    val (type, actorId) = actor.typeAndId()
    return UserEventResponse(id, occurredAt, action, type, actorId, actor.nameIn(names))
}

private fun UserCard.response() =
    UserCardResponse(
        user.id,
        email,
        name,
        user.role,
        user.status,
        access.map {
            ReachedServiceProviderResponse(
                it.serviceProvider.id,
                it.serviceProvider.entityId,
                it.serviceProvider.name,
                it.direct,
                it.groups,
            )
        },
        groups.map { (id, name) -> GroupOfUserResponse(id, name) },
        user.directoryStatus(),
        events.map { it.response(names) },
    )

@RestController
@RequestMapping("/api/admin")
class AdminUsersController(
    private val commands: CommandBus,
    private val queries: QueryBus,
) {
    /** Only IDs and names of states travel in the URL. One more user than asked tells whether there is a next page. */
    @GetMapping("/users")
    fun users(
        @RequestParam("limit", required = false) limit: Int?,
        @RequestParam("before", required = false) before: Instant?,
        @RequestParam("beforeId", required = false) beforeId: UUID?,
        @RequestParam("role", required = false) role: UserRole?,
        @RequestParam("status", required = false) status: UserStatus?,
        @RequestParam("groupId", required = false) groupId: UUID?,
        @RequestParam("serviceProviderId", required = false) serviceProviderId: UUID?,
    ): UsersResponse {
        val size = limit ?: DEFAULT_PAGE
        if (size !in 1..MAX_PAGE) throw ResponseStatusException(HttpStatus.BAD_REQUEST)
        val cursor = both(before, beforeId)?.let { (time, id) -> PeopleCursor(time, id) }
        val read = queries.ask(ListUsers(size + 1, cursor, role, status, groupId, serviceProviderId))
        val page = read.take(size)
        val next = if (read.size > size) page.last().let { UserCursorResponse(it.createdAt, it.user.id) } else null
        return UsersResponse(page.map { it.response() }, next)
    }

    /** A body rather than a query string, so the address stays out of URLs and access logs. */
    @PostMapping("/users/search")
    fun search(
        @RequestBody request: UserSearchRequest,
    ): UserSearchResponse {
        val found = queries.ask(FindUserByEmail(request.email))
        return UserSearchResponse(listOfNotNull(found?.let { FoundUserResponse(it.id, it.role, it.status) }))
    }

    @GetMapping("/users/{id}")
    fun card(
        @PathVariable id: UUID,
    ): UserCardResponse = queries.ask(GetUserCard(id)).response()

    @PostMapping("/users")
    @ResponseStatus(HttpStatus.CREATED)
    fun invite(
        @RequestBody request: InvitationRequest,
    ) = InvitedUserResponse(commands.dispatch(InviteUser(request.email, request.role, request.groupIds.orEmpty().groupIds())))

    @PostMapping("/users/{id}/invitation")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun resendInvitation(
        @PathVariable id: UUID,
    ) = commands.dispatch(ResendInvitation(id))

    @PutMapping("/users/{id}/role")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun changeRole(
        @PathVariable id: UUID,
        @RequestBody request: RoleChangeRequest,
    ) = commands.dispatch(
        when (request.role) {
            UserRole.TENANT_ADMIN -> PromoteToAdmin(id)
            UserRole.USER -> DemoteToUser(id)
        },
    )

    @PostMapping("/users/{id}/block")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun block(
        @PathVariable id: UUID,
    ) = commands.dispatch(BlockUser(id))

    @PostMapping("/users/{id}/unblock")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun unblock(
        @PathVariable id: UUID,
    ) = commands.dispatch(UnblockUser(id))

    @PostMapping("/users/{id}/mfa-reset")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun resetMfa(
        @PathVariable id: UUID,
    ) = commands.dispatch(ResetMfa(id))

    @DeleteMapping("/users/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun erase(
        @PathVariable id: UUID,
    ) = commands.dispatch(EraseUser(id))

    @DeleteMapping("/users/{id}/sessions")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun endUserSessions(
        @PathVariable id: UUID,
    ) = commands.dispatch(EndUserSessions(id))

    @DeleteMapping("/sessions")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun endAllSessions() = commands.dispatch(EndAllSessions())
}

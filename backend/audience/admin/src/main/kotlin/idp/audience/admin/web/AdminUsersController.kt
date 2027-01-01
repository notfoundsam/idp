package idp.audience.admin.web

import com.fasterxml.jackson.annotation.JsonProperty
import idp.audience.admin.application.command.BlockUser
import idp.audience.admin.application.command.ChangeUsername
import idp.audience.admin.application.command.DemoteToUser
import idp.audience.admin.application.command.EndAllSessions
import idp.audience.admin.application.command.EndUserSessions
import idp.audience.admin.application.command.EraseUser
import idp.audience.admin.application.command.InviteUser
import idp.audience.admin.application.command.IssueActivationLinks
import idp.audience.admin.application.command.IssueResetLink
import idp.audience.admin.application.command.PromoteToAdmin
import idp.audience.admin.application.command.RemoveEmail
import idp.audience.admin.application.command.ResendInvitation
import idp.audience.admin.application.command.ResetMfa
import idp.audience.admin.application.command.UnblockUser
import idp.audience.admin.application.query.FindUserByLogin
import idp.audience.admin.application.query.GetUserCard
import idp.audience.admin.application.query.ListUsers
import idp.audience.admin.application.query.UserCard
import idp.audit.application.AuditEntryView
import idp.identity.application.AccessLink
import idp.identity.application.ActivationLinkState
import idp.identity.application.DirectoryState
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
private const val MAX_LINKS = 100

/** Has an email, a username or both. Not a data class: `toString` must not print them or the name. */
class InvitationRequest(
    val email: String? = null,
    val role: UserRole,
    val groupIds: List<UUID?>? = null,
    val username: String? = null,
    val name: String? = null,
)

/** A body without the field is no wish to take the username away. Not a data class: `toString` must not print it. */
class UsernameRequest(
    @param:JsonProperty(required = true)
    val username: String?,
)

class ActivationLinksRequest(
    val userIds: List<UUID?>,
)

/** The page builds the link from [token], which goes into its fragment. Not a data class: `toString` must not print the token. */
class AccessLinkResponse(
    val userId: UUID,
    val username: String,
    val name: String?,
    val token: String,
    val expiresAt: Instant,
)

class AccessLinksResponse(
    val links: List<AccessLinkResponse>,
)

private fun AccessLink.response() = AccessLinkResponse(userId, username, name, token, expiresAt)

data class RoleChangeRequest(
    val role: UserRole,
)

data class InvitedUserResponse(
    val id: UUID,
)

/** Not a data class: `toString` must not print the login. */
class UserSearchRequest(
    val login: String,
)

data class FoundUserResponse(
    val id: UUID,
    val role: UserRole,
    val status: UserStatus,
)

data class UserSearchResponse(
    val users: List<FoundUserResponse>,
)

/** [total] counts everybody the filters keep, on whatever page. */
class UsersResponse(
    val users: List<ListedUserResponse>,
    val total: Int,
)

data class AssignedServiceProviderResponse(
    val id: UUID,
    val entityId: String,
    val name: String,
)

/**
 * [direct] and [groups] say how the user gets in: assigned themselves, as a member of the named groups, or both. [needsEmail] services
 * know their users by the email, so a user without one gets no further.
 */
data class ReachedServiceProviderResponse(
    val id: UUID,
    val entityId: String,
    val name: String,
    val direct: Boolean,
    val groups: List<String>,
    val needsEmail: Boolean,
)

data class GroupOfUserResponse(
    val id: UUID,
    val name: String,
)

/** The IP and the details of a record stay out of the card, see `docs/security/authorization.md`. Not a data class: [actorName] can be a login. */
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

/**
 * [emailAdded] tells of an email that came to an account without one, which an admin may remove. [linkUntil] is how long a link an admin
 * handed over works, null for a user with an email. Not a data class: `toString` must not print the logins or the name.
 */
class UserCardResponse(
    val id: UUID,
    val email: String?,
    val username: String?,
    val emailAdded: Boolean,
    val linkUntil: Instant?,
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
        logins.email,
        logins.username,
        user.emailAdded,
        linkUntil,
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
                it.serviceProvider.needsEmail,
            )
        },
        groups.map { (id, name) -> GroupOfUserResponse(id, name) },
        user.directoryStatus(),
        events.map { it.response(names) },
    )

/** Whether an invited user without an email holds an activation link that works. */
enum class LinkState {
    MISSING,
    LIVE,
}

@RestController
@RequestMapping("/api/admin")
class AdminUsersController(
    private val commands: CommandBus,
    private val queries: QueryBus,
) {
    /** Only IDs and names of states travel in the URL. */
    @GetMapping("/users")
    fun users(
        @RequestParam("limit", required = false) limit: Int?,
        @RequestParam("offset", required = false) offset: Int?,
        @RequestParam("role", required = false) role: UserRole?,
        @RequestParam("status", required = false) status: UserStatus?,
        @RequestParam("groupId", required = false) groupId: UUID?,
        @RequestParam("serviceProviderId", required = false) serviceProviderId: UUID?,
        @RequestParam("activationLink", required = false) activationLink: LinkState?,
    ): UsersResponse {
        val size = limit ?: DEFAULT_PAGE
        val from = offset ?: 0
        if (size !in 1..MAX_PAGE || from < 0) throw ResponseStatusException(HttpStatus.BAD_REQUEST)
        val link = activationLink?.let { ActivationLinkState.valueOf(it.name) }
        val page = queries.ask(ListUsers(size, from, role, status, groupId, serviceProviderId, link))
        return UsersResponse(page.users.map { it.response() }, page.total)
    }

    /** A body rather than a query string, so the login stays out of URLs and access logs. */
    @PostMapping("/users/search")
    fun search(
        @RequestBody request: UserSearchRequest,
    ): UserSearchResponse {
        val found = queries.ask(FindUserByLogin(request.login))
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
    ) = InvitedUserResponse(
        commands.dispatch(
            InviteUser(
                request.email,
                request.role,
                request.groupIds.orEmpty().groupIds(),
                username = request.username,
                name = request.name,
            ),
        ),
    )

    @PostMapping("/users/activation-links")
    fun issueActivationLinks(
        @RequestBody request: ActivationLinksRequest,
    ): AccessLinksResponse {
        val ids = request.userIds.filterNotNull().toSet()
        if (ids.size != request.userIds.size || ids.size !in 1..MAX_LINKS) throw ResponseStatusException(HttpStatus.BAD_REQUEST)
        return AccessLinksResponse(commands.dispatch(IssueActivationLinks(ids)).map { it.response() })
    }

    @PostMapping("/users/{id}/reset-link")
    fun issueResetLink(
        @PathVariable id: UUID,
    ): AccessLinkResponse = commands.dispatch(IssueResetLink(id)).response()

    @PutMapping("/users/{id}/username")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun changeUsername(
        @PathVariable id: UUID,
        @RequestBody request: UsernameRequest,
    ) = commands.dispatch(ChangeUsername(id, request.username))

    @DeleteMapping("/users/{id}/email")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun removeEmail(
        @PathVariable id: UUID,
    ) = commands.dispatch(RemoveEmail(id))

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

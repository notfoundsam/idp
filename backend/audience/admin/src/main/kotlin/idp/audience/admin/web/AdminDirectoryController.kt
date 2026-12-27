package idp.audience.admin.web

import idp.audience.admin.application.command.CreateDirectoryToken
import idp.audience.admin.application.command.DisconnectDirectory
import idp.audience.admin.application.command.RevokeDirectoryToken
import idp.audience.admin.application.query.GetDirectory
import idp.sharedkernel.bus.CommandBus
import idp.sharedkernel.bus.QueryBus
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.util.UUID

data class DirectoryTokenResponse(
    val id: UUID,
    val name: String,
    val createdAt: Instant,
    val expiresAt: Instant,
    val lastUsedAt: Instant?,
)

data class DirectoryResponse(
    val tokens: List<DirectoryTokenResponse>,
    val users: Int,
    val groups: Int,
)

data class DirectoryTokenRequest(
    val name: String,
    val days: Int,
)

/** [token] leaves the IdP here and never again. Not a data class: `toString` must not print it. */
class CreatedDirectoryTokenResponse(
    val id: UUID,
    val token: String,
    val expiresAt: Instant,
)

@RestController
@RequestMapping("/api/admin/directory")
class AdminDirectoryController(
    private val commands: CommandBus,
    private val queries: QueryBus,
) {
    @GetMapping
    fun directory(): DirectoryResponse =
        queries.ask(GetDirectory()).run {
            DirectoryResponse(
                tokens.map { DirectoryTokenResponse(it.id, it.name, it.createdAt, it.expiresAt, it.lastUsedAt) },
                users,
                groups,
            )
        }

    @PostMapping("/tokens")
    @ResponseStatus(HttpStatus.CREATED)
    fun createToken(
        @RequestBody request: DirectoryTokenRequest,
    ): CreatedDirectoryTokenResponse =
        commands.dispatch(CreateDirectoryToken(request.name, request.days)).run {
            CreatedDirectoryTokenResponse(token.id, value, token.expiresAt)
        }

    @DeleteMapping("/tokens/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun revokeToken(
        @PathVariable id: UUID,
    ) = commands.dispatch(RevokeDirectoryToken(id))

    @PostMapping("/disconnection")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun disconnect() = commands.dispatch(DisconnectDirectory())
}

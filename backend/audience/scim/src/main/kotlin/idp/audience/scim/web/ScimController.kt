package idp.audience.scim.web

import idp.audience.scim.application.command.ChangeScimGroup
import idp.audience.scim.application.command.ChangeScimUser
import idp.audience.scim.application.command.CreateScimGroup
import idp.audience.scim.application.command.CreateScimUser
import idp.audience.scim.application.command.DeleteScimGroup
import idp.audience.scim.application.command.DeleteScimUser
import idp.audience.scim.application.query.FindScimGroups
import idp.audience.scim.application.query.FindScimUsers
import idp.audience.scim.application.query.GetScimGroup
import idp.audience.scim.application.query.GetScimUser
import idp.audience.scim.application.query.Wanted
import idp.identity.application.MemberEdit
import idp.sharedkernel.bus.CommandBus
import idp.sharedkernel.bus.QueryBus
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.JsonNode
import java.net.URI
import java.util.UUID

private const val MAX_PAGE = 100
private val LOGIN_OF_A_USER = setOf("username")
private val EMAILS_OF_A_USER = setOf("emails.value", "emails[type eq \"work\"].value")

/**
 * RFC 7644 as far as directories use it. Bodies are read as JSON rather than bound to a type, because each vendor adds attributes of its
 * own, and the ones the IdP does not keep must not fail a sync.
 */
@RestController
@RequestMapping(SCIM_BASE, produces = [SCIM_JSON])
class ScimController(
    private val commands: CommandBus,
    private val queries: QueryBus,
) {
    @GetMapping("/Users")
    fun users(
        @RequestHeader(HttpHeaders.HOST) host: String,
        @RequestParam("filter", required = false) filter: String?,
        @RequestParam("startIndex", required = false) startIndex: Int?,
        @RequestParam("count", required = false) count: Int?,
    ): ScimBody {
        val wanted = filter?.let { wantedBy(ScimFilter.of(it), LOGIN_OF_A_USER, EMAILS_OF_A_USER) } ?: page(startIndex, count)
        return queries.ask(FindScimUsers(wanted)).response(first(startIndex)) { it.resource(host) }
    }

    @GetMapping("/Users/{id}")
    fun user(
        @RequestHeader(HttpHeaders.HOST) host: String,
        @PathVariable id: UUID,
    ): ScimBody = queries.ask(GetScimUser(id)).resource(host)

    @PostMapping("/Users")
    fun createUser(
        @RequestHeader(HttpHeaders.HOST) host: String,
        @RequestBody body: JsonNode,
    ): ResponseEntity<ScimBody> {
        val change = userOf(body)
        val login = change.login ?: throw ScimProblem(ScimProblem.Type.INVALID_VALUE)
        return created(commands.dispatch(CreateScimUser(login, change)).resource(host), host, "Users")
    }

    @PutMapping("/Users/{id}")
    fun replaceUser(
        @RequestHeader(HttpHeaders.HOST) host: String,
        @PathVariable id: UUID,
        @RequestBody body: JsonNode,
    ): ScimBody = commands.dispatch(ChangeScimUser(id, userOf(body))).resource(host)

    @PatchMapping("/Users/{id}")
    fun changeUser(
        @RequestHeader(HttpHeaders.HOST) host: String,
        @PathVariable id: UUID,
        @RequestBody body: JsonNode,
    ): ScimBody = commands.dispatch(ChangeScimUser(id, userPatchOf(body))).resource(host)

    @DeleteMapping("/Users/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun deleteUser(
        @PathVariable id: UUID,
    ) = commands.dispatch(DeleteScimUser(id))

    /** Without their members, which a directory asks for group by group. */
    @GetMapping("/Groups")
    fun groups(
        @RequestHeader(HttpHeaders.HOST) host: String,
        @RequestParam("filter", required = false) filter: String?,
        @RequestParam("startIndex", required = false) startIndex: Int?,
        @RequestParam("count", required = false) count: Int?,
    ): ScimBody {
        val wanted = filter?.let { wantedBy(ScimFilter.of(it), setOf("displayname")) } ?: page(startIndex, count)
        return queries.ask(FindScimGroups(wanted)).response(first(startIndex)) { it.resource(host) }
    }

    @GetMapping("/Groups/{id}")
    fun group(
        @RequestHeader(HttpHeaders.HOST) host: String,
        @PathVariable id: UUID,
        @RequestParam("excludedAttributes", required = false) excluded: String?,
    ): ScimBody {
        val withMembers = excluded.orEmpty().split(',').none { it.trim().equals("members", ignoreCase = true) }
        return queries.ask(GetScimGroup(id, withMembers)).resource(host)
    }

    @PostMapping("/Groups")
    fun createGroup(
        @RequestHeader(HttpHeaders.HOST) host: String,
        @RequestBody body: JsonNode,
    ): ResponseEntity<ScimBody> {
        val group = groupOf(body)
        val name = group.name ?: throw ScimProblem(ScimProblem.Type.INVALID_VALUE)
        val members =
            group.members
                .filterIsInstance<MemberEdit.Replace>()
                .flatMap { it.userIds }
                .toSet()
        return created(commands.dispatch(CreateScimGroup(name, group.externalId, members)).resource(host), host, "Groups")
    }

    @PutMapping("/Groups/{id}")
    fun replaceGroup(
        @RequestHeader(HttpHeaders.HOST) host: String,
        @PathVariable id: UUID,
        @RequestBody body: JsonNode,
    ): ScimBody = commands.dispatch(change(id, groupOf(body))).resource(host)

    /** No body: a large group would come back with every change of one member. */
    @PatchMapping("/Groups/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun changeGroup(
        @PathVariable id: UUID,
        @RequestBody body: JsonNode,
    ) {
        commands.dispatch(change(id, groupPatchOf(body)))
    }

    @DeleteMapping("/Groups/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun deleteGroup(
        @PathVariable id: UUID,
    ) = commands.dispatch(DeleteScimGroup(id))

    @GetMapping("/ServiceProviderConfig")
    fun configuration(): ScimBody = SERVICE_PROVIDER_CONFIG

    @GetMapping("/ResourceTypes")
    fun resourceTypes(): ScimBody = listing(RESOURCE_TYPES)

    @GetMapping("/Schemas")
    fun schemas(): ScimBody = listing(SCHEMAS)

    private fun change(
        id: UUID,
        group: GroupInput,
    ) = ChangeScimGroup(id, group.name, group.externalId, group.members)

    private fun created(
        resource: ScimBody,
        host: String,
        kind: String,
    ): ResponseEntity<ScimBody> = ResponseEntity.created(URI(location(host, kind, resource.getValue("id")))).body(resource)

    private fun wantedBy(
        filter: ScimFilter,
        names: Set<String>,
        emails: Set<String> = emptySet(),
    ): Wanted =
        when (filter.attribute) {
            in names -> Wanted.ByName(filter.value)
            in emails -> Wanted.ByEmail(filter.value)
            "externalid" -> Wanted.ByExternalId(filter.value)
            else -> throw ScimProblem(ScimProblem.Type.INVALID_FILTER)
        }

    /** `startIndex` counts from one, and anything below it means one. */
    private fun first(startIndex: Int?) = maxOf(startIndex ?: 1, 1)

    private fun page(
        startIndex: Int?,
        count: Int?,
    ) = Wanted.Page(first(startIndex) - 1, (count ?: MAX_PAGE).coerceIn(0, MAX_PAGE))
}

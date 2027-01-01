package idp.outbound.adapters.http

import idp.outbound.application.ProvisioningProblem
import idp.sharedkernel.domain.ServiceUrl
import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode
import java.net.URI
import java.net.URLEncoder
import java.time.Duration

private const val EMAILS = "emails"
private const val MEDIA_TYPE = "application/scim+json"
private const val USER_SCHEMA = "urn:ietf:params:scim:schemas:core:2.0:User"
private const val PATCH_SCHEMA = "urn:ietf:params:scim:api:messages:2.0:PatchOp"

private const val UNAUTHORIZED = 401
private const val NOT_FOUND = 404
private const val NOT_ALLOWED = 405
private const val CONFLICT = 409
private const val GONE = 410
private const val TOO_MANY = 429
private const val SERVER_ERROR = 500
private const val NOT_IMPLEMENTED = 501
private const val UNAVAILABLE = 503

private val json: JsonMapper = JsonMapper.builder().build()

/** Not a data class: `toString` must not print the token. */
internal class ScimService(
    val url: ServiceUrl,
    val token: String,
    /** From the configuration the service publishes. Without it an account is read, changed and written back whole. */
    val patches: Boolean = true,
    /** One of ours, which may know a user by their subject before the IdP ever called it. */
    val product: Boolean = false,
) {
    fun patching(patches: Boolean) = ScimService(url, token, patches, product)
}

/** What a service learns of a user, whose [userName] is the [email] of one who has any. Not a data class: `toString` must not print it. */
internal class ScimUser(
    val externalId: String,
    val userName: String,
    val email: String?,
    val name: String?,
    val active: Boolean = true,
)

/**
 * Speaks SCIM 2.0 (RFC 7644) as a client, as much of it as Entra ID and Okta use, since that is what services are tested with. Everything
 * that goes wrong is a [ServiceFailure], and nothing of an answer but the ID of an account leaves this class.
 */
internal class ScimClient(
    private val http: GuardedHttp,
) {
    /** Tells whether the service knows `PATCH`. Some publish their configuration to anybody, so the second call proves the token. */
    fun check(service: ScimService): Boolean {
        val configuration = call(service, "GET", "/ServiceProviderConfig")
        val patches =
            when {
                configuration.status in 200..299 -> read(configuration).path("patch").path("supported").asBoolean(true)
                configuration.status == NOT_FOUND || configuration.status == NOT_IMPLEMENTED -> true
                else -> throw refused(configuration)
            }
        val users = call(service, "GET", "/Users?startIndex=1&count=1")
        if (users.status !in 200..299) throw refused(users, stops = true)
        if (!read(users).path("totalResults").isIntegralNumber) throw notScim()
        return patches
    }

    /** The ID the service gave, or null when it has an account of this name already. */
    fun create(
        service: ScimService,
        user: ScimUser,
    ): String? {
        val answer = call(service, "POST", "/Users", json.createObjectNode().apply { fill(user) })
        return when (answer.status) {
            in 200..299 -> idOf(read(answer))
            CONFLICT -> null
            NOT_FOUND -> throw refused(answer, stops = true)
            else -> throw refused(answer)
        }
    }

    /** The account whose name is [email], whatever case the service keeps it in. Null when there is none or more than one. */
    fun find(
        service: ScimService,
        email: String,
    ): String? = find(service, "userName", email) { it.equals(email, ignoreCase = true) }

    /** The account a product keeps for this subject, also under an address the user had before. */
    fun findBySubject(
        service: ScimService,
        subject: String,
    ): String? = find(service, "externalId", subject) { it == subject }

    private fun find(
        service: ScimService,
        attribute: String,
        value: String,
        matches: (String) -> Boolean,
    ): String? {
        val quoted = value.replace("\\", "\\\\").replace("\"", "\\\"")
        val answer = call(service, "GET", "/Users?filter=" + encoded("$attribute eq \"$quoted\""))
        if (answer.status !in 200..299) throw refused(answer)
        return read(answer)
            .path("Resources")
            .filter { matches(it.path(attribute).asString("")) }
            .singleOrNull()
            ?.let(::idOf)
    }

    /** False when the account is gone. */
    fun update(
        service: ScimService,
        id: String,
        user: ScimUser,
    ): Boolean =
        change(
            service,
            id,
            json.createObjectNode().apply { fill(user) },
            unset =
                if (user.email ==
                    null
                ) {
                    setOf(EMAILS)
                } else {
                    emptySet()
                },
        )

    /** False when the account is gone. */
    fun deactivate(
        service: ScimService,
        id: String,
    ): Boolean = change(service, id, json.createObjectNode().put("active", false))

    /** False when the service deletes nobody. An account that is gone counts as deleted. */
    fun delete(
        service: ScimService,
        id: String,
    ): Boolean {
        val answer = call(service, "DELETE", pathOf(id))
        return when (answer.status) {
            in 200..299, NOT_FOUND, GONE -> true
            NOT_ALLOWED, NOT_IMPLEMENTED -> false
            else -> throw refused(answer)
        }
    }

    private fun change(
        service: ScimService,
        id: String,
        wanted: ObjectNode,
        unset: Set<String> = emptySet(),
    ): Boolean {
        val answer = if (service.patches) patch(service, id, wanted, unset) else replace(service, id, wanted, unset) ?: return false
        return when (answer.status) {
            in 200..299 -> true
            NOT_FOUND, GONE -> false
            else -> throw refused(answer)
        }
    }

    private fun patch(
        service: ScimService,
        id: String,
        wanted: ObjectNode,
        unset: Set<String>,
    ): HttpAnswer {
        val body = json.createObjectNode()
        body.putArray("schemas").add(PATCH_SCHEMA)
        val operations = body.putArray("Operations")
        wanted.properties().filter { it.key != "schemas" }.forEach { (name, value) ->
            operations
                .addObject()
                .put("op", "replace")
                .put("path", name)
                .set("value", value)
        }
        unset.forEach { operations.addObject().put("op", "remove").put("path", it) }
        return call(service, "PATCH", pathOf(id), body)
    }

    /** Keeps every attribute the service or somebody else set, which a `PUT` of ours alone would clear. */
    private fun replace(
        service: ScimService,
        id: String,
        wanted: ObjectNode,
        unset: Set<String>,
    ): HttpAnswer? {
        val answer = call(service, "GET", pathOf(id))
        if (answer.status == NOT_FOUND || answer.status == GONE) return null
        if (answer.status !in 200..299) throw refused(answer)
        val account = read(answer) as? ObjectNode ?: throw notScim()
        val values = wanted.properties().filter { it.key != "schemas" }
        val changed = values.map { it.key } + unset
        account.remove(account.propertyNames().filter { name -> changed.any { it.equals(name, ignoreCase = true) } })
        values.forEach { (name, value) -> account.set(name, value) }
        return call(service, "PUT", pathOf(id), account)
    }

    /**
     * Services ask for both parts of a name, and the IdP keeps one, so the last word is the family name and a single word is both.
     * Without a name the login stands in.
     */
    private fun ObjectNode.fill(user: ScimUser) {
        val name = user.name ?: user.userName
        putArray("schemas").add(USER_SCHEMA)
        put("externalId", user.externalId)
        put("userName", user.userName)
        put("displayName", name)
        putObject("name")
            .put("formatted", name)
            .put("givenName", name.substringBeforeLast(' '))
            .put("familyName", name.substringAfterLast(' '))
        if (user.email != null) {
            putArray(EMAILS)
                .addObject()
                .put("value", user.email)
                .put("type", "work")
                .put("primary", true)
        }
        put("active", user.active)
    }

    private fun call(
        service: ScimService,
        method: String,
        path: String,
        body: ObjectNode? = null,
    ): HttpAnswer {
        val headers =
            buildMap {
                put("Authorization", "Bearer ${service.token}")
                put("Accept", MEDIA_TYPE)
                if (body != null) put("Content-Type", MEDIA_TYPE)
            }
        val answer = http.send(method, URI(service.url.value + path), headers, body?.let(json::writeValueAsBytes))
        when (answer.status) {
            UNAUTHORIZED -> throw ServiceFailure(ProvisioningProblem.UNAUTHORIZED, stops = true)
            TOO_MANY, UNAVAILABLE -> throw ServiceFailure(throttleOr(answer), stops = true, retryAfter = retryAfter(answer))
            in 300..399 -> throw notScim()
        }
        return answer
    }

    private fun throttleOr(answer: HttpAnswer) =
        if (answer.status == TOO_MANY) ProvisioningProblem.THROTTLED else ProvisioningProblem.SERVER_ERROR

    /** A date in this header is left aside, and the wait falls back to the usual one. */
    private fun retryAfter(answer: HttpAnswer): Duration? =
        answer
            .header("Retry-After")
            ?.trim()
            ?.toLongOrNull()
            ?.takeIf { it in 0..Duration.ofDays(1).seconds }
            ?.let(Duration::ofSeconds)

    private fun refused(
        answer: HttpAnswer,
        stops: Boolean = false,
    ): ServiceFailure {
        val problem =
            when {
                answer.status == NOT_FOUND -> ProvisioningProblem.NOT_FOUND
                answer.status == CONFLICT -> ProvisioningProblem.CONFLICT
                answer.status >= SERVER_ERROR -> ProvisioningProblem.SERVER_ERROR
                else -> ProvisioningProblem.REFUSED
            }
        return ServiceFailure(problem, stops)
    }

    private fun read(answer: HttpAnswer): JsonNode =
        try {
            json.readTree(answer.body).takeIf { it.isObject } ?: throw notScim()
        } catch (_: JacksonException) {
            throw notScim()
        }

    private fun idOf(account: JsonNode): String =
        account
            .path(
                "id",
            ).takeIf { it.isString || it.isIntegralNumber }
            ?.asString()
            ?.takeIf { it.isNotBlank() && it.length <= MAX_ID_LENGTH }
            ?: throw notScim()

    private fun notScim() = ServiceFailure(ProvisioningProblem.NOT_SCIM, stops = true)

    /** Percent-encoded whole, so an ID with a slash or dots stays one segment below `/Users`. */
    private fun pathOf(id: String): String = "/Users/" + encoded(id).replace(".", "%2E")

    private fun encoded(value: String): String = URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")

    private companion object {
        const val MAX_ID_LENGTH = 512
    }
}

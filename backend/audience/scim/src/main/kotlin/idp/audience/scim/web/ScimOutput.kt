package idp.audience.scim.web

import idp.audience.scim.application.Listed
import idp.identity.application.DirectoryGroup
import idp.identity.application.DirectoryUser

const val SCIM_JSON = "application/scim+json"
const val SCIM_BASE = "/api/scim/v2"

internal const val USER_SCHEMA = "urn:ietf:params:scim:schemas:core:2.0:User"
internal const val GROUP_SCHEMA = "urn:ietf:params:scim:schemas:core:2.0:Group"
private const val LIST_SCHEMA = "urn:ietf:params:scim:api:messages:2.0:ListResponse"
private const val ERROR_SCHEMA = "urn:ietf:params:scim:api:messages:2.0:Error"

typealias ScimBody = Map<String, Any>

/** An attribute without a value is left out, as RFC 7643 asks. */
private fun body(vararg fields: Pair<String, Any?>): ScimBody = fields.mapNotNull { (name, value) -> value?.let { name to it } }.toMap()

fun scimError(
    status: Int,
    detail: String,
    type: String? = null,
): ScimBody = body("schemas" to listOf(ERROR_SCHEMA), "status" to "$status", "scimType" to type, "detail" to detail)

internal fun location(
    host: String,
    kind: String,
    id: Any,
) = "https://$host$SCIM_BASE/$kind/$id"

private fun meta(
    host: String,
    type: String,
    id: Any,
    version: Long,
) = body("resourceType" to type, "location" to location(host, "${type}s", id), "version" to "W/\"$version\"")

internal fun DirectoryUser.resource(host: String): ScimBody =
    body(
        "schemas" to listOf(USER_SCHEMA),
        "id" to id.toString(),
        "externalId" to externalId,
        "userName" to login,
        "displayName" to name,
        "name" to name?.let { body("formatted" to it) },
        "emails" to email?.let { listOf(body("value" to it, "type" to "work", "primary" to true)) },
        "active" to active,
        "meta" to meta(host, "User", id, version),
    )

internal fun DirectoryGroup.resource(host: String): ScimBody =
    body(
        "schemas" to listOf(GROUP_SCHEMA),
        "id" to id.toString(),
        "externalId" to externalId,
        "displayName" to name,
        "members" to members?.map { body("value" to it.toString()) },
        "meta" to meta(host, "Group", id, version),
    )

internal fun <T> Listed<T>.response(
    startIndex: Int,
    resource: (T) -> ScimBody,
): ScimBody = listing(items.map(resource), total, startIndex)

internal fun listing(
    resources: List<ScimBody>,
    total: Int = resources.size,
    startIndex: Int = 1,
): ScimBody =
    body(
        "schemas" to listOf(LIST_SCHEMA),
        "totalResults" to total,
        "startIndex" to startIndex,
        "itemsPerPage" to resources.size,
        "Resources" to resources,
    )

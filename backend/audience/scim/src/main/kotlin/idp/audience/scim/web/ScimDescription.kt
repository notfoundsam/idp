package idp.audience.scim.web

private fun supported(value: Boolean): ScimBody = mapOf("supported" to value)

/** What a directory reads before it is set up. Only the attributes the IdP keeps are named. */
internal val SERVICE_PROVIDER_CONFIG: ScimBody =
    mapOf(
        "schemas" to listOf("urn:ietf:params:scim:schemas:core:2.0:ServiceProviderConfig"),
        "patch" to supported(true),
        "bulk" to mapOf("supported" to false, "maxOperations" to 0, "maxPayloadSize" to 0),
        "filter" to mapOf("supported" to true, "maxResults" to 100),
        "changePassword" to supported(false),
        "sort" to supported(false),
        "etag" to supported(false),
        "authenticationSchemes" to
            listOf(
                mapOf(
                    "type" to "oauthbearertoken",
                    "name" to "Bearer token",
                    "description" to "A token that an admin of the tenant creates in the console",
                    "primary" to true,
                ),
            ),
    )

private fun resourceType(
    name: String,
    schema: String,
): ScimBody =
    mapOf(
        "schemas" to listOf("urn:ietf:params:scim:schemas:core:2.0:ResourceType"),
        "id" to name,
        "name" to name,
        "endpoint" to "/${name}s",
        "schema" to schema,
    )

internal val RESOURCE_TYPES: List<ScimBody> = listOf(resourceType("User", USER_SCHEMA), resourceType("Group", GROUP_SCHEMA))

private fun attribute(
    name: String,
    type: String = "string",
    required: Boolean = false,
    many: Boolean = false,
    unique: Boolean = false,
    parts: List<ScimBody> = emptyList(),
): ScimBody =
    mapOf(
        "name" to name,
        "type" to type,
        "multiValued" to many,
        "required" to required,
        "caseExact" to false,
        "mutability" to "readWrite",
        "returned" to "default",
        "uniqueness" to if (unique) "server" else "none",
    ) + if (parts.isEmpty()) emptyMap() else mapOf("subAttributes" to parts)

private fun schema(
    id: String,
    name: String,
    vararg attributes: ScimBody,
): ScimBody =
    mapOf(
        "schemas" to listOf("urn:ietf:params:scim:schemas:core:2.0:Schema"),
        "id" to id,
        "name" to name,
        "attributes" to attributes.toList(),
    )

internal val SCHEMAS: List<ScimBody> =
    listOf(
        schema(
            USER_SCHEMA,
            "User",
            attribute("userName", required = true, unique = true),
            attribute("displayName"),
            attribute("name", "complex", parts = listOf("formatted", "givenName", "familyName").map { attribute(it) }),
            attribute(
                "emails",
                "complex",
                many = true,
                parts = listOf(attribute("value"), attribute("type"), attribute("primary", "boolean")),
            ),
            attribute("active", "boolean"),
        ),
        schema(
            GROUP_SCHEMA,
            "Group",
            attribute("displayName", required = true, unique = true),
            attribute("members", "complex", many = true, parts = listOf(attribute("value"))),
        ),
    )

package idp.audience.scim.web

/** A request the protocol has a word for. [Type.wire] is its `scimType` in RFC 7644. */
class ScimProblem(
    val type: Type,
) : RuntimeException("SCIM: ${type.wire}") {
    enum class Type(
        val wire: String,
        val detail: String,
    ) {
        INVALID_FILTER("invalidFilter", "Only `eq` on userName, emails.value, externalId or displayName is supported"),
        INVALID_SYNTAX("invalidSyntax", "The body is no valid resource or patch"),
        INVALID_VALUE("invalidValue", "A value is missing or of the wrong type"),
    }
}

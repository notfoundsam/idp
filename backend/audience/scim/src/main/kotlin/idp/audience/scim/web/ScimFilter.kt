package idp.audience.scim.web

private val EQUALS = Regex("""\s*(\S+(?:\s+eq\s+"[^"]*"][^\s]*)?)\s+eq\s+(?:"((?:[^"\\]|\\.)*)"|([^\s"]+))\s*""", RegexOption.IGNORE_CASE)
private val ESCAPED = Regex("""\\(.)""")

/**
 * The one comparison the directories need: an attribute `eq` a value. The value comes in quotes, or without them from Entra ID.
 * [attribute] is in lower case, since names of attributes have no case.
 */
internal class ScimFilter(
    val attribute: String,
    val value: String,
) {
    companion object {
        fun of(text: String): ScimFilter {
            val match = EQUALS.matchEntire(text) ?: throw ScimProblem(ScimProblem.Type.INVALID_FILTER)
            val quoted = match.groups[2]?.value
            val value = if (quoted != null) ESCAPED.replace(quoted) { it.groupValues[1] } else match.groupValues[3]
            return ScimFilter(match.groupValues[1].lowercase(), value)
        }
    }
}

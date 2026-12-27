package idp.audience.scim.web

import idp.identity.application.DirectoryChange
import idp.identity.application.MemberEdit
import tools.jackson.databind.JsonNode
import java.util.UUID

private val SCHEMA_PREFIXES =
    listOf("urn:ietf:params:scim:schemas:core:2.0:user:", "urn:ietf:params:scim:schemas:core:2.0:group:")
private val ONE_MEMBER = Regex("""members\[\s*value\s+eq\s+"([^"]*)"\s*]""", RegexOption.IGNORE_CASE)
private const val MEMBERS = "members"

/** One assignment of a value to an attribute, whose [path] is in lower case and without the schema it belongs to. */
private class Edit(
    val op: Op,
    val path: String,
    val value: JsonNode?,
) {
    enum class Op {
        ADD,
        REPLACE,
        REMOVE,
    }
}

private fun wrong(type: ScimProblem.Type): Nothing = throw ScimProblem(type)

private fun pathOf(raw: String): String {
    val path = raw.trim()
    val prefix = SCHEMA_PREFIXES.firstOrNull { path.startsWith(it, ignoreCase = true) } ?: return path.lowercase()
    return path.substring(prefix.length).lowercase()
}

/** The attributes of an object, by their path. Names have no case, and of two that differ in it alone the last one counts. */
private fun JsonNode.attributes(): Map<String, JsonNode> {
    if (!isObject) wrong(ScimProblem.Type.INVALID_SYNTAX)
    return properties().associate { (name, value) -> pathOf(name) to value }
}

/** Null for a value nobody gave, which Entra ID writes out for every attribute it has none for. */
private fun JsonNode?.text(): String? =
    when {
        this == null || isNull -> null
        isString -> asString()
        else -> wrong(ScimProblem.Type.INVALID_VALUE)
    }

/** Entra ID sends `"False"` as text unless the customer asks it not to. */
private fun JsonNode?.flag(): Boolean? =
    when {
        this == null || isNull -> null
        isBoolean -> asBoolean()
        isString -> asString().lowercase().toBooleanStrictOrNull() ?: wrong(ScimProblem.Type.INVALID_VALUE)
        else -> wrong(ScimProblem.Type.INVALID_VALUE)
    }

private fun idOf(raw: String?): UUID =
    try {
        UUID.fromString(raw ?: wrong(ScimProblem.Type.INVALID_VALUE))
    } catch (_: IllegalArgumentException) {
        wrong(ScimProblem.Type.INVALID_VALUE)
    }

/** `[{"value": "…"}]`, one such object alone, or nothing. */
private fun JsonNode?.memberIds(): Set<UUID> =
    when {
        this == null || isNull -> emptySet()
        isArray -> values().map { idOf(it.get("value").text()) }.toSet()
        isObject -> setOf(idOf(get("value").text()))
        else -> wrong(ScimProblem.Type.INVALID_VALUE)
    }

/**
 * The parts of a user the IdP keeps, whatever way they come in. It keeps one name: the display name, else the formatted one, else the
 * given and the family name together. Everything else a directory sends is left aside, a password above all.
 */
private class UserFields {
    var userName: String? = null
    var externalId: String? = null
    var active: Boolean? = null
    private var displayName: String? = null
    private var formatted: String? = null
    private var givenName: String? = null
    private var familyName: String? = null

    fun put(
        path: String,
        value: JsonNode?,
    ) {
        when (path) {
            "username" -> userName = value.text() ?: userName
            "externalid" -> externalId = value.text()?.ifEmpty { null } ?: externalId
            "active" -> active = value.flag() ?: active
            "displayname" -> displayName = value.text()
            "name" -> if (value != null && value.isObject) value.attributes().forEach { (name, part) -> put("name.$name", part) }
            "name.formatted" -> formatted = value.text()
            "name.givenname" -> givenName = value.text()
            "name.familyname" -> familyName = value.text()
        }
    }

    /** Half a name alone changes nothing: the IdP does not know which half of the one it keeps that was. */
    fun change(whole: Boolean): DirectoryChange {
        val halves = listOf(givenName, familyName).mapNotNull { it?.trim()?.ifEmpty { null } }
        val joined = halves.joinToString(" ").takeIf { it.isNotEmpty() && (whole || halves.size == 2) }
        val name = listOf(displayName, formatted, joined).firstOrNull { !it.isNullOrBlank() }
        return DirectoryChange(userName, name, externalId, active)
    }
}

/** A user as `POST` and `PUT` send it. Missing attributes stay as they are, since the IdP keeps too few to tell a removal from silence. */
internal fun userOf(body: JsonNode): DirectoryChange =
    UserFields().apply { body.attributes().forEach { (path, value) -> put(path, value) } }.change(whole = true)

private fun editsOf(body: JsonNode): List<Edit> {
    val operations = body.attributes()["operations"]?.takeIf { it.isArray } ?: wrong(ScimProblem.Type.INVALID_SYNTAX)
    return operations.values().flatMap { operation ->
        val fields = operation.attributes()
        val op =
            Edit.Op.entries.firstOrNull { it.name.equals(fields["op"].text(), ignoreCase = true) } ?: wrong(ScimProblem.Type.INVALID_SYNTAX)
        val path = fields["path"].text()
        val value = fields["value"]
        when {
            path != null -> listOf(Edit(op, pathOf(path), value))
            op == Edit.Op.REMOVE || value == null -> wrong(ScimProblem.Type.INVALID_SYNTAX)
            else -> value.attributes().map { (name, part) -> Edit(op, name, part) }
        }
    }
}

/** Removing an attribute the IdP keeps is left aside: a user has an address, a name says who they are, and the link stays. */
internal fun userPatchOf(body: JsonNode): DirectoryChange =
    UserFields()
        .apply { editsOf(body).filter { it.op != Edit.Op.REMOVE }.forEach { put(it.path, it.value) } }
        .change(whole = false)

internal class GroupInput(
    val name: String?,
    val externalId: String?,
    val members: List<MemberEdit>,
)

internal fun groupOf(body: JsonNode): GroupInput {
    val fields = body.attributes()
    val members = if (MEMBERS in fields) listOf(MemberEdit.Replace(fields[MEMBERS].memberIds())) else emptyList()
    return GroupInput(fields["displayname"].text(), fields["externalid"].text()?.ifEmpty { null }, members)
}

internal fun groupPatchOf(body: JsonNode): GroupInput {
    var name: String? = null
    var externalId: String? = null
    val members = mutableListOf<MemberEdit>()
    editsOf(body).forEach { edit ->
        val one = ONE_MEMBER.matchEntire(edit.path)
        when {
            one != null && edit.op == Edit.Op.REMOVE -> members += MemberEdit.Remove(setOf(idOf(one.groupValues[1])))
            edit.path == MEMBERS -> members += memberEdit(edit)
            edit.path == "displayname" && edit.op != Edit.Op.REMOVE -> name = edit.value.text() ?: name
            edit.path == "externalid" && edit.op != Edit.Op.REMOVE -> externalId = edit.value.text()?.ifEmpty { null } ?: externalId
        }
    }
    return GroupInput(name, externalId, members)
}

/** Removing `members` without saying which removes all of them, as RFC 7644 has it. */
private fun memberEdit(edit: Edit): MemberEdit =
    when (edit.op) {
        Edit.Op.ADD -> MemberEdit.Add(edit.value.memberIds())
        Edit.Op.REPLACE -> MemberEdit.Replace(edit.value.memberIds())
        Edit.Op.REMOVE ->
            if (edit.value == null ||
                edit.value.isNull
            ) {
                MemberEdit.Replace(emptySet())
            } else {
                MemberEdit.Remove(edit.value.memberIds())
            }
    }

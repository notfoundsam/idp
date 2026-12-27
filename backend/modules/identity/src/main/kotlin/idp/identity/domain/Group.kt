package idp.identity.domain

import idp.sharedkernel.domain.DomainRuleViolation
import java.util.UUID

private const val MAX_NAME_LENGTH = 200
private const val MAX_DESCRIPTION_LENGTH = 500
private const val MAX_EXTERNAL_ID_LENGTH = 256

class InvalidGroup :
    DomainRuleViolation("A group has a name of 1 to $MAX_NAME_LENGTH characters and a description of at most $MAX_DESCRIPTION_LENGTH")

/** Members are rows of their own: two admins who add people to one group do not conflict. */
internal class Group private constructor(
    val id: UUID,
    val name: String,
    val description: String?,
    val version: Long,
    val externalId: String? = null,
    val managed: Boolean = false,
) {
    fun changed(
        name: String,
        description: String?,
    ) = of(id, name, description, version, externalId, managed)

    fun ensureFree() {
        if (managed) throw DirectoryDecides("The directory manages group $id")
    }

    fun saysTheSameAs(other: Group) = name == other.name && description == other.description && externalId == other.externalId

    companion object {
        /** The name without the spaces around it. */
        fun ensureName(name: String): String {
            val shown = name.trim()
            if (shown.isEmpty() || shown.length > MAX_NAME_LENGTH || shown.any(Char::isISOControl)) throw InvalidGroup()
            return shown
        }

        fun of(
            id: UUID,
            name: String,
            description: String?,
            version: Long = 0,
            externalId: String? = null,
            managed: Boolean = false,
        ): Group {
            val shown = ensureName(name)
            val about = description?.trim()?.ifEmpty { null }
            if (about != null && (about.length > MAX_DESCRIPTION_LENGTH || about.any(Char::isISOControl))) throw InvalidGroup()
            if (externalId != null &&
                (externalId.isEmpty() || externalId.length > MAX_EXTERNAL_ID_LENGTH || externalId.any(Char::isISOControl))
            ) {
                throw InvalidGroup()
            }
            return Group(id, shown, about, version, externalId, managed)
        }
    }
}

package idp.identity.domain

import idp.sharedkernel.domain.DomainRuleViolation
import java.util.UUID

private const val MAX_NAME_LENGTH = 200
private const val MAX_DESCRIPTION_LENGTH = 500

class InvalidGroup :
    DomainRuleViolation("A group has a name of 1 to $MAX_NAME_LENGTH characters and a description of at most $MAX_DESCRIPTION_LENGTH")

/** Members are rows of their own: two admins who add people to one group do not conflict. */
internal class Group private constructor(
    val id: UUID,
    val name: String,
    val description: String?,
    val version: Long,
) {
    fun changed(
        name: String,
        description: String?,
    ) = of(id, name, description, version)

    fun saysTheSameAs(other: Group) = name == other.name && description == other.description

    companion object {
        fun of(
            id: UUID,
            name: String,
            description: String?,
            version: Long = 0,
        ): Group {
            val shown = name.trim()
            val about = description?.trim()?.ifEmpty { null }
            if (shown.isEmpty() || shown.length > MAX_NAME_LENGTH || shown.any(Char::isISOControl)) throw InvalidGroup()
            if (about != null && (about.length > MAX_DESCRIPTION_LENGTH || about.any(Char::isISOControl))) throw InvalidGroup()
            return Group(id, shown, about, version)
        }
    }
}

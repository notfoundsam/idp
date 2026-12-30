package idp.audience.admin.web

import idp.sharedkernel.audit.Actor
import java.util.UUID

enum class ActorType {
    USER,
    PRODUCT,
    DIRECTORY,
    SYSTEM,
    ANONYMOUS,
}

/** A user is named by email. Null for whoever is gone. */
internal fun Actor.nameIn(names: Map<UUID, String>): String? =
    when (this) {
        is Actor.User -> names[id]
        is Actor.Product -> names[id]
        is Actor.Directory -> names[tokenId]
        else -> null
    }

/** An operator acts in `platform.operator_audit`, never in the journal of a tenant. */
internal fun Actor.typeAndId(): Pair<ActorType, UUID?> =
    when (this) {
        is Actor.User -> ActorType.USER to id
        is Actor.Product -> ActorType.PRODUCT to id
        is Actor.Directory -> ActorType.DIRECTORY to tokenId
        Actor.System -> ActorType.SYSTEM to null
        Actor.Anonymous -> ActorType.ANONYMOUS to null
        is Actor.Operator -> error("An operator in the journal of a tenant")
    }

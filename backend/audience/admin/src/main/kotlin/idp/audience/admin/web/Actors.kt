package idp.audience.admin.web

import idp.sharedkernel.audit.Actor
import java.util.UUID

enum class ActorType {
    USER,
    PRODUCT,
    SYSTEM,
    ANONYMOUS,
}

/** Only a product has a name here: a user is named by ID alone, and the card tells who that is. */
internal fun Actor.nameIn(products: Map<UUID, String>): String? = (this as? Actor.Product)?.let { products[it.id] }

/** An operator acts in `platform.operator_audit`, never in the journal of a tenant. */
internal fun Actor.typeAndId(): Pair<ActorType, UUID?> =
    when (this) {
        is Actor.User -> ActorType.USER to id
        is Actor.Product -> ActorType.PRODUCT to id
        Actor.System -> ActorType.SYSTEM to null
        Actor.Anonymous -> ActorType.ANONYMOUS to null
        is Actor.Operator -> error("An operator in the journal of a tenant")
    }

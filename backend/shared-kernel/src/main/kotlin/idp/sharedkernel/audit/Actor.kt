package idp.sharedkernel.audit

import java.util.UUID

sealed interface Actor {
    data class User(
        val id: UUID,
    ) : Actor

    data class Operator(
        val name: String,
    ) : Actor

    /** The backend of one of our products, by its id in the catalog, which proved itself with a key of its own. */
    data class Product(
        val id: UUID,
    ) : Actor

    /** The directory of the customer, by the id of the token it called with. */
    data class Directory(
        val tokenId: UUID,
    ) : Actor

    data object System : Actor

    /** Nobody has proven who they are, as in a failed login: the user named there is the target, not the actor. */
    data object Anonymous : Actor
}

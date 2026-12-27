package idp.federation.application

import idp.sharedkernel.domain.Conflict
import java.util.UUID

object FederationEvents {
    const val SP_AGGREGATE = "service_provider"

    /** Its entity ID is free again, so a product that waited for it can come. */
    const val SP_REMOVED = "service_provider.removed"
}

/** The Service Provider of a product changes with the catalog alone, never by an admin of the tenant. */
class ManagedByProduct(
    spId: UUID,
) : Conflict("Service Provider $spId belongs to a product")

/** How the Service Provider of a product should look in a tenant that holds it. A product that is not [running] signs nobody in. */
class ProductSp(
    val productId: UUID,
    val entityId: String,
    val name: String,
    val acsUrl: String,
    val signingCertificates: List<ByteArray>,
    val authnRequestsSigned: Boolean,
    val settings: SpSettings,
    val running: Boolean,
)

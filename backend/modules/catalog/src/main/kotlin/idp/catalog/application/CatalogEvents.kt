package idp.catalog.application

import java.time.Instant
import java.util.UUID

object CatalogEvents {
    const val CHANGE_AGGREGATE = "catalog_change"
    const val PRODUCT_AGGREGATE = "catalog_product"

    /** Available from the change's `effective_at`, when `worker` applies it if it is still scheduled at the event's version. */
    const val CHANGE_DUE = "catalog_change.due"

    /** The settings of the product changed, or it was stopped or runs again, so `worker` brings it to every tenant that holds it. */
    const val PRODUCT_CHANGED = "catalog.product_changed"

    /** `worker` mails every active operator and the security address, see [CatalogAlert]. */
    const val ALERT = "catalog.alert"

    /** A product takes no accounts. `worker` mails every active operator, see [ProductOutage]. */
    const val OUTAGE = "catalog.product_outage"
}

enum class CatalogAlertFact {
    SCHEDULED,
    VETOED,
    APPLIED,
    FAILED,

    /** One operator stopped the product for every tenant, at once. */
    SUSPENDED,

    /** One operator took a key from the product, at once. */
    KEY_REVOKED,
}

/**
 * What happened to the catalog, published in the transaction of the fact. [id] is the change's, or the product's for the facts that need
 * no change. [author] submitted the change, or acted, and [by] caused the fact, null when `worker` did.
 */
data class CatalogAlert(
    val fact: CatalogAlertFact,
    val id: UUID,
    val kind: String,
    val product: String,
    val author: String,
    val by: String?,
    val effectiveAt: Instant?,
)

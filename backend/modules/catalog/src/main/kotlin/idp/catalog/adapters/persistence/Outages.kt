package idp.catalog.adapters.persistence

import idp.db.jooq.platform.tables.CatalogProducts.CATALOG_PRODUCTS
import org.jooq.DSLContext
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

internal class ToldProduct(
    val name: String,
    val version: Long,
)

/** When the operators last heard of an outage of a product. */
internal class Outages {
    fun endAllBut(
        dsl: DSLContext,
        productIds: Set<UUID>,
    ) {
        dsl
            .update(CATALOG_PRODUCTS)
            .setNull(CATALOG_PRODUCTS.OUTAGE_TOLD_AT)
            .where(CATALOG_PRODUCTS.OUTAGE_TOLD_AT.isNotNull, CATALOG_PRODUCTS.ID.notIn(productIds))
            .execute()
    }

    /**
     * Notes [now], in one statement, so two workers never tell the same. Null when there is nothing to tell: the product is stopped or
     * takes no accounts any more, or was told after [notAfter] or after its [latest] tenant counted.
     */
    fun tell(
        dsl: DSLContext,
        productId: UUID,
        now: Instant,
        notAfter: Instant,
        latest: Instant,
    ): ToldProduct? =
        dsl
            .update(CATALOG_PRODUCTS)
            .set(CATALOG_PRODUCTS.OUTAGE_TOLD_AT, now.atOffset(ZoneOffset.UTC))
            .where(
                CATALOG_PRODUCTS.ID.eq(productId),
                CATALOG_PRODUCTS.SUSPENDED_AT.isNull,
                CATALOG_PRODUCTS.SCIM_URL.isNotNull,
                CATALOG_PRODUCTS.OUTAGE_TOLD_AT.isNull.or(
                    CATALOG_PRODUCTS.OUTAGE_TOLD_AT
                        .le(notAfter.atOffset(ZoneOffset.UTC))
                        .and(CATALOG_PRODUCTS.OUTAGE_TOLD_AT.lt(latest.atOffset(ZoneOffset.UTC))),
                ),
            ).returning(CATALOG_PRODUCTS.NAME, CATALOG_PRODUCTS.VERSION)
            .fetchOne { ToldProduct(it.name!!, it.version!!) }
}

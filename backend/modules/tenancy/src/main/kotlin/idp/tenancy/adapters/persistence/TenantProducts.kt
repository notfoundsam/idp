package idp.tenancy.adapters.persistence

import idp.db.jooq.platform.tables.TenantProducts.TENANT_PRODUCTS
import idp.db.jooq.platform.tables.Tenants.TENANTS
import idp.tenancy.domain.ProductState
import org.jooq.DSLContext
import org.jooq.Record
import org.jooq.Record1
import org.jooq.Select
import org.jooq.impl.DSL
import java.util.UUID

/** Read with the row of the tenant, so a tenant and what it holds are of one moment. */
internal val HELD_PRODUCTS =
    DSL
        .multiset(
            DSL
                .select(TENANT_PRODUCTS.PRODUCT_ID, TENANT_PRODUCTS.STATE)
                .from(TENANT_PRODUCTS)
                .where(TENANT_PRODUCTS.TENANT_ID.eq(TENANTS.ID))
                .orderBy(TENANT_PRODUCTS.PRODUCT_ID),
        ).`as`("products")

internal class TenantProducts {
    fun of(record: Record): Map<UUID, ProductState> =
        record.get(HELD_PRODUCTS).associate { it.value1()!! to ProductState.valueOf(it.value2()!!) }

    /** Only what came and went, so a product that stays keeps its state. */
    fun save(
        dsl: DSLContext,
        tenantId: UUID,
        before: Set<UUID>,
        after: Set<UUID>,
    ) {
        val gone = before - after
        if (gone.isNotEmpty()) {
            dsl
                .deleteFrom(TENANT_PRODUCTS)
                .where(TENANT_PRODUCTS.TENANT_ID.eq(tenantId), TENANT_PRODUCTS.PRODUCT_ID.`in`(gone))
                .execute()
        }
        (after - before).forEach { productId ->
            dsl
                .insertInto(TENANT_PRODUCTS)
                .set(TENANT_PRODUCTS.TENANT_ID, tenantId)
                .set(TENANT_PRODUCTS.PRODUCT_ID, productId)
                .execute()
        }
    }

    /** Nothing when the tenant no longer holds the product. */
    fun saveState(
        dsl: DSLContext,
        tenantId: UUID,
        productId: UUID,
        state: ProductState,
    ) {
        dsl
            .update(TENANT_PRODUCTS)
            .set(TENANT_PRODUCTS.STATE, state.name)
            .where(TENANT_PRODUCTS.TENANT_ID.eq(tenantId), TENANT_PRODUCTS.PRODUCT_ID.eq(productId))
            .execute()
    }

    fun holds(
        dsl: DSLContext,
        tenantId: UUID,
        productId: UUID,
    ): Boolean = dsl.fetchExists(TENANT_PRODUCTS, TENANT_PRODUCTS.TENANT_ID.eq(tenantId), TENANT_PRODUCTS.PRODUCT_ID.eq(productId))

    fun holders(productId: UUID): Select<Record1<UUID?>> =
        DSL.select(TENANT_PRODUCTS.TENANT_ID).from(TENANT_PRODUCTS).where(TENANT_PRODUCTS.PRODUCT_ID.eq(productId))
}

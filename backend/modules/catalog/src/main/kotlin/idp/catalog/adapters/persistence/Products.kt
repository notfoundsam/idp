package idp.catalog.adapters.persistence

import idp.catalog.application.ProductSettings
import idp.catalog.application.ReleasedAttribute
import idp.catalog.application.SignatureAlgorithm
import idp.catalog.application.SignedPart
import idp.catalog.domain.Product
import idp.catalog.domain.ProductKey
import idp.catalog.domain.StoredKey
import idp.db.jooq.platform.tables.CatalogProductKeys.CATALOG_PRODUCT_KEYS
import idp.db.jooq.platform.tables.CatalogProducts.CATALOG_PRODUCTS
import idp.sharedkernel.persistence.VersionedUpdate
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.Record
import org.jooq.impl.DSL
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

private val KEYS =
    DSL
        .multiset(
            DSL
                .select(CATALOG_PRODUCT_KEYS.KID, CATALOG_PRODUCT_KEYS.PUBLIC_KEY, CATALOG_PRODUCT_KEYS.ADDED_AT)
                .from(CATALOG_PRODUCT_KEYS)
                .where(CATALOG_PRODUCT_KEYS.PRODUCT_ID.eq(CATALOG_PRODUCTS.ID))
                .orderBy(CATALOG_PRODUCT_KEYS.ADDED_AT, CATALOG_PRODUCT_KEYS.KID),
        ).`as`("keys")

internal class Products {
    private val versioned = VersionedUpdate(CATALOG_PRODUCTS, CATALOG_PRODUCTS.ID, CATALOG_PRODUCTS.VERSION)

    /** False when another product holds the name or the entity ID. */
    fun add(
        dsl: DSLContext,
        product: Product,
    ): Boolean =
        dsl
            .insertInto(CATALOG_PRODUCTS)
            .set(CATALOG_PRODUCTS.ID, product.id)
            .set(CATALOG_PRODUCTS.ENTITY_ID, product.entityId)
            .set(columns(product.settings))
            .set(CATALOG_PRODUCTS.CREATED_AT, product.createdAt.atOffset(ZoneOffset.UTC))
            .onConflictDoNothing()
            .execute() == 1

    /** False when a product, this one included, holds the key already. */
    fun addKey(
        dsl: DSLContext,
        productId: UUID,
        key: ProductKey,
        now: Instant,
    ): Boolean =
        dsl
            .insertInto(CATALOG_PRODUCT_KEYS)
            .set(CATALOG_PRODUCT_KEYS.KID, key.kid)
            .set(CATALOG_PRODUCT_KEYS.PRODUCT_ID, productId)
            .set(CATALOG_PRODUCT_KEYS.PUBLIC_KEY, key.spki)
            .set(CATALOG_PRODUCT_KEYS.ADDED_AT, now.atOffset(ZoneOffset.UTC))
            .onConflictDoNothing()
            .execute() == 1

    fun deleteKey(
        dsl: DSLContext,
        productId: UUID,
        kid: String,
    ): Boolean =
        dsl
            .deleteFrom(CATALOG_PRODUCT_KEYS)
            .where(CATALOG_PRODUCT_KEYS.PRODUCT_ID.eq(productId), CATALOG_PRODUCT_KEYS.KID.eq(kid))
            .execute() == 1

    fun find(
        dsl: DSLContext,
        id: UUID,
    ): Product? = select(dsl, CATALOG_PRODUCTS.ID.eq(id)).singleOrNull()

    /** Holds the row to the end of the transaction, so changes of one product apply one after the other. */
    fun lock(
        dsl: DSLContext,
        id: UUID,
    ): Product? {
        dsl
            .select(CATALOG_PRODUCTS.ID)
            .from(CATALOG_PRODUCTS)
            .where(CATALOG_PRODUCTS.ID.eq(id))
            .forUpdate()
            .fetchOne() ?: return null
        return find(dsl, id)
    }

    fun list(dsl: DSLContext): List<Product> = select(dsl, DSL.noCondition())

    fun holdsName(
        dsl: DSLContext,
        name: String,
        except: UUID? = null,
    ): Boolean =
        dsl.fetchExists(
            CATALOG_PRODUCTS,
            DSL.lower(CATALOG_PRODUCTS.NAME).eq(DSL.lower(name)),
            except?.let { CATALOG_PRODUCTS.ID.ne(it) } ?: DSL.noCondition(),
        )

    fun holdsEntityId(
        dsl: DSLContext,
        entityId: String,
    ): Boolean = dsl.fetchExists(CATALOG_PRODUCTS, CATALOG_PRODUCTS.ENTITY_ID.eq(entityId))

    fun saveSettings(
        dsl: DSLContext,
        product: Product,
        settings: ProductSettings,
        resume: Boolean,
    ) {
        val resumed = if (resume) mapOf(CATALOG_PRODUCTS.SUSPENDED_AT to null) else emptyMap()
        versioned.execute(dsl, product.id, product.version, columns(settings) + resumed)
    }

    fun suspend(
        dsl: DSLContext,
        id: UUID,
        now: Instant,
    ) {
        dsl
            .update(CATALOG_PRODUCTS)
            .set(CATALOG_PRODUCTS.SUSPENDED_AT, now.atOffset(ZoneOffset.UTC))
            .where(CATALOG_PRODUCTS.ID.eq(id))
            .execute()
    }

    private fun columns(settings: ProductSettings): Map<Field<*>, Any?> =
        mapOf(
            CATALOG_PRODUCTS.NAME to settings.name,
            CATALOG_PRODUCTS.ACS_URL to settings.acsUrl,
            CATALOG_PRODUCTS.SIGNING_CERTIFICATES to settings.signingCertificates.toTypedArray(),
            CATALOG_PRODUCTS.AUTHN_REQUESTS_SIGNED to settings.authnRequestsSigned,
            CATALOG_PRODUCTS.RELEASED_ATTRIBUTES to
                settings.attributes
                    .map { it.name }
                    .sorted()
                    .toTypedArray(),
            CATALOG_PRODUCTS.SIGNED_PART to settings.signedPart.name,
            CATALOG_PRODUCTS.SIGNATURE_ALGORITHM to settings.signatureAlgorithm.name,
            CATALOG_PRODUCTS.SCIM_URL to settings.scimUrl,
        )

    private fun select(
        dsl: DSLContext,
        condition: Condition,
    ): List<Product> =
        dsl
            .select(*CATALOG_PRODUCTS.fields(), KEYS)
            .from(CATALOG_PRODUCTS)
            .where(condition)
            .orderBy(DSL.lower(CATALOG_PRODUCTS.NAME))
            .fetch(::toProduct)

    private fun toProduct(record: Record): Product {
        val row = record.into(CATALOG_PRODUCTS)
        return Product(
            row.id!!,
            row.entityId!!,
            ProductSettings(
                row.name!!,
                row.acsUrl!!,
                row.signingCertificates!!.map { it!! },
                row.authnRequestsSigned!!,
                row.releasedAttributes!!.map { ReleasedAttribute.valueOf(it!!) }.toSet(),
                SignedPart.valueOf(row.signedPart!!),
                SignatureAlgorithm.valueOf(row.signatureAlgorithm!!),
                row.scimUrl,
            ),
            record.get(KEYS).map { StoredKey(it.value1()!!, it.value2()!!, it.value3()!!.toInstant()) },
            row.suspendedAt?.toInstant(),
            row.version!!,
            row.createdAt!!.toInstant(),
        )
    }
}

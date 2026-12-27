package idp.federation.adapters.persistence

import idp.db.jooq.tenant.tables.ServiceProviders.SERVICE_PROVIDERS
import idp.db.jooq.tenant.tables.SpAcsEndpoints.SP_ACS_ENDPOINTS
import idp.db.jooq.tenant.tables.records.ServiceProvidersRecord
import idp.federation.application.NameIdFormat
import idp.federation.application.SamlAttribute
import idp.federation.application.SignatureAlgorithm
import idp.federation.application.SignedPart
import idp.federation.application.SpSettings
import idp.federation.domain.AcsEndpoint
import idp.federation.domain.AcsUrl
import idp.federation.domain.ServiceProvider
import idp.sharedkernel.persistence.VersionedUpdate
import org.jooq.DSLContext
import org.jooq.Field
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/** Any number, as long as it is the same everywhere: it only keeps this lock apart from others of the tenant. */
private const val PRODUCTS_LOCK = 0x50524f44

internal class ServiceProviders {
    private val versioned = VersionedUpdate(SERVICE_PROVIDERS, SERVICE_PROVIDERS.ID, SERVICE_PROVIDERS.VERSION)

    /** False when the tenant already has an SP with this EntityID: a Response must name one SP only. */
    fun add(
        dsl: DSLContext,
        sp: ServiceProvider,
        now: Instant,
    ): Boolean {
        val inserted =
            dsl
                .insertInto(SERVICE_PROVIDERS)
                .set(SERVICE_PROVIDERS.ID, sp.id)
                .set(SERVICE_PROVIDERS.ENTITY_ID, sp.entityId)
                .set(SERVICE_PROVIDERS.NAME, sp.name)
                .set(SERVICE_PROVIDERS.SIGNING_CERTIFICATES, sp.signingCertificates.toTypedArray())
                .set(SERVICE_PROVIDERS.AUTHN_REQUESTS_SIGNED, sp.authnRequestsSigned)
                .set(SERVICE_PROVIDERS.NAME_ID_FORMAT, sp.settings.nameIdFormat.name)
                .set(SERVICE_PROVIDERS.SIGNED_PART, sp.settings.signedPart.name)
                .set(SERVICE_PROVIDERS.SIGNATURE_ALGORITHM, sp.settings.signatureAlgorithm.name)
                .set(SERVICE_PROVIDERS.RELEASED_ATTRIBUTES, sp.settings.attributes.names())
                .set(SERVICE_PROVIDERS.PRODUCT_ID, sp.productId)
                .set(SERVICE_PROVIDERS.ENABLED, sp.enabled)
                .set(SERVICE_PROVIDERS.CREATED_AT, now.atOffset(ZoneOffset.UTC))
                .onConflict(SERVICE_PROVIDERS.ENTITY_ID)
                .doNothing()
                .execute() == 1
        if (!inserted) return false
        addEndpoints(dsl, sp)
        return true
    }

    private fun addEndpoints(
        dsl: DSLContext,
        sp: ServiceProvider,
    ) {
        sp.acs.forEach { endpoint ->
            dsl
                .insertInto(SP_ACS_ENDPOINTS)
                .set(SP_ACS_ENDPOINTS.SP_ID, sp.id)
                .set(SP_ACS_ENDPOINTS.ACS_INDEX, endpoint.index)
                .set(SP_ACS_ENDPOINTS.URL, endpoint.url.value)
                .set(SP_ACS_ENDPOINTS.IS_DEFAULT, endpoint.isDefault)
                .execute()
        }
    }

    /** Held until the transaction ends, so of two events about the products of a tenant the second reads what the first left. */
    fun lockProducts(
        dsl: DSLContext,
        tenantId: UUID,
    ) {
        dsl.fetch("SELECT pg_advisory_xact_lock(?, ?)", PRODUCTS_LOCK, tenantId.hashCode())
    }

    fun ofProducts(dsl: DSLContext): List<ServiceProvider> =
        dsl
            .selectFrom(SERVICE_PROVIDERS)
            .where(SERVICE_PROVIDERS.PRODUCT_ID.isNotNull)
            .orderBy(SERVICE_PROVIDERS.ID)
            .fetch()
            .map { toSp(dsl, it) }

    /** Everything a product decides. The assignments and NameIDs hang on the id, which stays. */
    fun saveProduct(
        dsl: DSLContext,
        sp: ServiceProvider,
    ) {
        versioned.execute(
            dsl,
            sp.id,
            sp.version,
            settingsOf(sp) +
                mapOf(
                    SERVICE_PROVIDERS.NAME to sp.name,
                    SERVICE_PROVIDERS.SIGNING_CERTIFICATES to sp.signingCertificates.toTypedArray(),
                    SERVICE_PROVIDERS.AUTHN_REQUESTS_SIGNED to sp.authnRequestsSigned,
                    SERVICE_PROVIDERS.ENABLED to sp.enabled,
                ),
        )
        dsl.deleteFrom(SP_ACS_ENDPOINTS).where(SP_ACS_ENDPOINTS.SP_ID.eq(sp.id)).execute()
        addEndpoints(dsl, sp)
    }

    fun disable(
        dsl: DSLContext,
        sp: ServiceProvider,
    ) {
        versioned.execute(dsl, sp.id, sp.version, mapOf(SERVICE_PROVIDERS.ENABLED to false))
    }

    fun find(
        dsl: DSLContext,
        id: UUID,
    ): ServiceProvider? =
        dsl
            .selectFrom(SERVICE_PROVIDERS)
            .where(SERVICE_PROVIDERS.ID.eq(id))
            .fetchOne()
            ?.let { toSp(dsl, it) }

    fun findByEntityId(
        dsl: DSLContext,
        entityId: String,
    ): ServiceProvider? =
        dsl
            .selectFrom(SERVICE_PROVIDERS)
            .where(SERVICE_PROVIDERS.ENTITY_ID.eq(entityId))
            .fetchOne()
            ?.let { toSp(dsl, it) }

    fun all(dsl: DSLContext): List<ServiceProvider> =
        dsl
            .selectFrom(SERVICE_PROVIDERS)
            .orderBy(SERVICE_PROVIDERS.NAME, SERVICE_PROVIDERS.ID)
            .fetch()
            .map { toSp(dsl, it) }

    fun save(
        dsl: DSLContext,
        sp: ServiceProvider,
    ): Long =
        versioned.execute(
            dsl,
            sp.id,
            sp.version,
            settingsOf(sp),
        )

    private fun settingsOf(sp: ServiceProvider): Map<Field<*>, Any?> =
        mapOf(
            SERVICE_PROVIDERS.NAME_ID_FORMAT to sp.settings.nameIdFormat.name,
            SERVICE_PROVIDERS.SIGNED_PART to sp.settings.signedPart.name,
            SERVICE_PROVIDERS.SIGNATURE_ALGORITHM to sp.settings.signatureAlgorithm.name,
            SERVICE_PROVIDERS.RELEASED_ATTRIBUTES to sp.settings.attributes.names(),
        )

    private fun Set<SamlAttribute>.names(): Array<String> = map { it.name }.sorted().toTypedArray()

    /** Assignments and endpoints go with it by FK. */
    fun delete(
        dsl: DSLContext,
        id: UUID,
    ): Boolean = dsl.deleteFrom(SERVICE_PROVIDERS).where(SERVICE_PROVIDERS.ID.eq(id)).execute() == 1

    private fun toSp(
        dsl: DSLContext,
        row: ServiceProvidersRecord,
    ): ServiceProvider {
        val acs =
            dsl
                .selectFrom(SP_ACS_ENDPOINTS)
                .where(SP_ACS_ENDPOINTS.SP_ID.eq(row.id))
                .orderBy(SP_ACS_ENDPOINTS.ACS_INDEX)
                .fetch { AcsEndpoint(it.acsIndex!!, AcsUrl.of(it.url!!), it.isDefault!!) }
        return ServiceProvider(
            row.id!!,
            row.entityId!!,
            row.name!!,
            acs,
            row.signingCertificates!!.map { it!! },
            row.authnRequestsSigned!!,
            SpSettings(
                NameIdFormat.valueOf(row.nameIdFormat!!),
                SignedPart.valueOf(row.signedPart!!),
                SignatureAlgorithm.valueOf(row.signatureAlgorithm!!),
                row.releasedAttributes!!.map { SamlAttribute.valueOf(it!!) }.toSet(),
            ),
            row.version!!,
            row.productId,
            row.enabled!!,
        )
    }
}

package idp.tenancy.adapters.persistence

import idp.db.jooq.platform.tables.TenantDomains.TENANT_DOMAINS
import idp.db.jooq.platform.tables.Tenants.TENANTS
import idp.sharedkernel.persistence.VersionedUpdate
import idp.sharedkernel.tenant.Entitlements
import idp.sharedkernel.tenant.StoredEntitlements
import idp.sharedkernel.tenant.TenantStatus
import idp.tenancy.application.HeldProduct
import idp.tenancy.application.ListedCursor
import idp.tenancy.application.ListedTenant
import idp.tenancy.application.TenantFilter
import idp.tenancy.domain.ProductState
import idp.tenancy.domain.Tenant
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Record
import org.jooq.impl.DSL
import java.time.ZoneOffset
import java.util.UUID

/** The first of its domains, as [Tenants.domainOf] gives it. Null once the tenant has none. */
private val ADDRESS =
    DSL
        .field(
            DSL
                .select(DSL.min(TENANT_DOMAINS.DOMAIN))
                .from(TENANT_DOMAINS)
                .where(TENANT_DOMAINS.TENANT_ID.eq(TENANTS.ID)),
        ).`as`("address")

internal class Tenants {
    private val versioned = VersionedUpdate(TENANTS, TENANTS.ID, TENANTS.VERSION)
    private val entitlements = TenantEntitlements()
    private val storedEntitlements = StoredEntitlements(TENANTS.ID)
    private val products = TenantProducts()

    fun add(
        dsl: DSLContext,
        tenant: Tenant,
    ) {
        val plan = tenant.entitlements.plan
        dsl
            .insertInto(TENANTS)
            .set(TENANTS.ID, tenant.id)
            .set(TENANTS.NAME, tenant.name)
            .set(TENANTS.STATUS, tenant.status.name)
            .set(TENANTS.PLAN, plan.name)
            .execute()
        entitlements.save(dsl, tenant.id, Entitlements(plan), tenant.entitlements)
        products.save(dsl, tenant.id, emptySet(), tenant.products.keys)
    }

    fun find(
        dsl: DSLContext,
        id: UUID,
    ): Tenant? = select(dsl, TENANTS.ID.eq(id)).singleOrNull()

    fun withKek(
        dsl: DSLContext,
        statuses: Collection<TenantStatus>,
    ): List<Tenant> = select(dsl, TENANTS.STATUS.`in`(statuses.map { it.name }), TENANTS.KEK_URI.isNotNull)

    /** Up to [limit] tenants that [filter] keeps, the newest first. */
    fun page(
        dsl: DSLContext,
        filter: TenantFilter,
        limit: Int,
        before: ListedCursor?,
    ): List<ListedTenant> =
        dsl
            .select(TENANTS.ID, TENANTS.NAME, TENANTS.STATUS, TENANTS.PLAN, TENANTS.CREATED_AT, ADDRESS, HELD_PRODUCTS)
            .from(TENANTS)
            .where(
                listOfNotNull(
                    filter.text?.let(::named),
                    filter.statuses.takeIf { it.isNotEmpty() }?.let { statuses -> TENANTS.STATUS.`in`(statuses.map { it.name }) },
                    filter.plan?.let { TENANTS.PLAN.eq(it.name) },
                    before?.let {
                        DSL.row(TENANTS.CREATED_AT, TENANTS.ID).lessThan(it.createdAt.atOffset(ZoneOffset.UTC), it.id)
                    },
                ),
            ).orderBy(TENANTS.CREATED_AT.desc(), TENANTS.ID.desc())
            .limit(limit)
            .fetch { row ->
                val id = row[TENANTS.ID]!!
                ListedTenant(
                    id,
                    row[TENANTS.NAME]!!,
                    row[ADDRESS],
                    TenantStatus.valueOf(row[TENANTS.STATUS]!!),
                    Entitlements.stored(id, row[TENANTS.PLAN]!!, emptyList(), emptyMap()).plan,
                    products.of(row).map { (productId, state) -> HeldProduct(productId, state.name) },
                    row[TENANTS.CREATED_AT]!!.toInstant(),
                )
            }

    /**
     * [text] is a part of the name or of the subdomain, or the address from its start, as copied from a browser. The base domain is in
     * every address, so a part of it finds nobody.
     */
    private fun named(text: String): Condition {
        val address = if ("://" in text) text.substringAfter("://").substringBefore('/') else text
        val subdomain = DSL.splitPart(TENANT_DOMAINS.DOMAIN, ".", 1)
        val byAddress =
            if (address.isEmpty()) {
                DSL.noCondition()
            } else {
                TENANTS.ID.`in`(
                    DSL
                        .select(TENANT_DOMAINS.TENANT_ID)
                        .from(TENANT_DOMAINS)
                        .where(subdomain.containsIgnoreCase(address).or(TENANT_DOMAINS.DOMAIN.startsWithIgnoreCase(address))),
                )
            }
        return TENANTS.NAME.containsIgnoreCase(text).or(byAddress)
    }

    private fun select(
        dsl: DSLContext,
        vararg conditions: Condition,
    ): List<Tenant> =
        dsl
            .select(listOf(TENANTS.asterisk()) + storedEntitlements.fields + HELD_PRODUCTS)
            .from(TENANTS)
            .where(*conditions)
            .orderBy(TENANTS.ID)
            .fetch(::tenant)

    private fun tenant(record: Record): Tenant {
        val row = record.into(TENANTS)
        return Tenant(
            row.id!!,
            row.name!!,
            TenantStatus.valueOf(row.status!!),
            row.version!!,
            row.provisioningStep,
            row.kekUri,
            row.offboardingAfter?.toInstant(),
            row.previousKekUri,
            row.previousKekDestroyAfter?.toInstant(),
            storedEntitlements.of(record, row.id!!, row.plan!!),
            products.of(record),
        )
    }

    fun save(
        dsl: DSLContext,
        tenant: Tenant,
    ): Long =
        versioned.execute(
            dsl,
            tenant.id,
            tenant.version,
            mapOf(
                TENANTS.STATUS to tenant.status.name,
                TENANTS.PROVISIONING_STEP to tenant.provisioningStep,
                TENANTS.KEK_URI to tenant.kekUri,
                TENANTS.OFFBOARDING_AFTER to tenant.offboardingAfter?.atOffset(ZoneOffset.UTC),
                TENANTS.PREVIOUS_KEK_URI to tenant.previousKekUri,
                TENANTS.PREVIOUS_KEK_DESTROY_AFTER to tenant.previousKekDestroyAfter?.atOffset(ZoneOffset.UTC),
            ),
        )

    /** Bumps the version, so of two operators changing the same tenant at once only one wins. */
    fun saveEntitlements(
        dsl: DSLContext,
        tenant: Tenant,
        before: Entitlements,
        heldBefore: Set<UUID> = tenant.products.keys,
    ): Long {
        val plan = tenant.entitlements.plan
        val changes = if (plan == before.plan) emptyMap() else mapOf(TENANTS.PLAN to plan.name)
        val version = versioned.execute(dsl, tenant.id, tenant.version, changes)
        entitlements.save(dsl, tenant.id, before, tenant.entitlements)
        products.save(dsl, tenant.id, heldBefore, tenant.products.keys)
        return version
    }

    /** The tenants that hold the product and whose schema exists, for a change that reaches all of them. */
    fun holding(
        dsl: DSLContext,
        productId: UUID,
    ): List<Tenant> =
        select(
            dsl,
            TENANTS.STATUS.`in`(TenantStatus.ACTIVE.name, TenantStatus.SUSPENDED.name, TenantStatus.OFFBOARDING.name),
            TENANTS.ID.`in`(products.holders(productId)),
        )

    fun saveProductState(
        dsl: DSLContext,
        tenantId: UUID,
        productId: UUID,
        state: ProductState,
    ) = products.saveState(dsl, tenantId, productId, state)

    fun domainExists(
        dsl: DSLContext,
        domain: String,
    ): Boolean = dsl.fetchExists(TENANT_DOMAINS, TENANT_DOMAINS.DOMAIN.eq(domain))

    fun domainOf(
        dsl: DSLContext,
        tenantId: UUID,
    ): String? =
        dsl
            .select(TENANT_DOMAINS.DOMAIN)
            .from(TENANT_DOMAINS)
            .where(TENANT_DOMAINS.TENANT_ID.eq(tenantId))
            .orderBy(TENANT_DOMAINS.DOMAIN)
            .limit(1)
            .fetchOne(TENANT_DOMAINS.DOMAIN)

    /** False when the domain already belongs to someone. */
    fun addDomain(
        dsl: DSLContext,
        domain: String,
        tenantId: UUID,
    ): Boolean =
        dsl
            .insertInto(TENANT_DOMAINS)
            .set(TENANT_DOMAINS.DOMAIN, domain)
            .set(TENANT_DOMAINS.TENANT_ID, tenantId)
            .onConflictDoNothing()
            .execute() == 1
}

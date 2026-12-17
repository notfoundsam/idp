package idp.sharedkernel.tenant

import idp.db.jooq.platform.tables.TenantFeatureGrants.TENANT_FEATURE_GRANTS
import idp.db.jooq.platform.tables.TenantLimitOverrides.TENANT_LIMIT_OVERRIDES
import org.jooq.Field
import org.jooq.Record
import org.jooq.impl.DSL
import java.util.UUID

/**
 * The grants and overrides of the tenant whose id [tenantId] selects, as fields of the query that reads the tenant itself, so one
 * statement reads both. Shared by the resolver of `app` and the tenancy context that changes them.
 */
class StoredEntitlements(
    tenantId: Field<UUID?>,
) {
    private val grants =
        DSL
            .multiset(
                DSL
                    .select(TENANT_FEATURE_GRANTS.FEATURE)
                    .from(TENANT_FEATURE_GRANTS)
                    .where(TENANT_FEATURE_GRANTS.TENANT_ID.eq(tenantId)),
            ).`as`("grants")

    private val overrides =
        DSL
            .multiset(
                DSL
                    .select(TENANT_LIMIT_OVERRIDES.LIMIT_NAME, TENANT_LIMIT_OVERRIDES.VALUE)
                    .from(TENANT_LIMIT_OVERRIDES)
                    .where(TENANT_LIMIT_OVERRIDES.TENANT_ID.eq(tenantId)),
            ).`as`("overrides")

    val fields: List<Field<*>> = listOf(grants, overrides)

    fun of(
        record: Record,
        tenantId: UUID,
        plan: String,
    ): Entitlements =
        Entitlements.stored(
            tenantId,
            plan,
            record[grants].map { checkNotNull(it.value1()) },
            record[overrides].associate { checkNotNull(it.value1()) to checkNotNull(it.value2()) },
        )
}

package idp.tenancy.adapters.persistence

import idp.db.jooq.platform.tables.TenantFeatureGrants.TENANT_FEATURE_GRANTS
import idp.db.jooq.platform.tables.TenantLimitOverrides.TENANT_LIMIT_OVERRIDES
import idp.sharedkernel.tenant.Entitlements
import org.jooq.DSLContext
import java.util.UUID

/**
 * Writes one row at a time, so a name only a newer release knows survives a change made by this one. The tenant's version is bumped
 * first, so no other change inserts the same grant meanwhile.
 */
internal class TenantEntitlements {
    fun save(
        dsl: DSLContext,
        tenantId: UUID,
        before: Entitlements,
        after: Entitlements,
    ) {
        (after.grants - before.grants).forEach {
            dsl
                .insertInto(TENANT_FEATURE_GRANTS)
                .set(TENANT_FEATURE_GRANTS.TENANT_ID, tenantId)
                .set(TENANT_FEATURE_GRANTS.FEATURE, it.name)
                .execute()
        }
        (before.grants - after.grants).forEach {
            dsl
                .deleteFrom(TENANT_FEATURE_GRANTS)
                .where(TENANT_FEATURE_GRANTS.TENANT_ID.eq(tenantId), TENANT_FEATURE_GRANTS.FEATURE.eq(it.name))
                .execute()
        }
        after.overrides.filter { (limit, value) -> before.overrides[limit] != value }.forEach { (limit, value) ->
            dsl
                .insertInto(TENANT_LIMIT_OVERRIDES)
                .set(TENANT_LIMIT_OVERRIDES.TENANT_ID, tenantId)
                .set(TENANT_LIMIT_OVERRIDES.LIMIT_NAME, limit.name)
                .set(TENANT_LIMIT_OVERRIDES.VALUE, value)
                .onConflict(TENANT_LIMIT_OVERRIDES.TENANT_ID, TENANT_LIMIT_OVERRIDES.LIMIT_NAME)
                .doUpdate()
                .set(TENANT_LIMIT_OVERRIDES.VALUE, value)
                .execute()
        }
        (before.overrides.keys - after.overrides.keys).forEach {
            dsl
                .deleteFrom(TENANT_LIMIT_OVERRIDES)
                .where(TENANT_LIMIT_OVERRIDES.TENANT_ID.eq(tenantId), TENANT_LIMIT_OVERRIDES.LIMIT_NAME.eq(it.name))
                .execute()
        }
    }
}

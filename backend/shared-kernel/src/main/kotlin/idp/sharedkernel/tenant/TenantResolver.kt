package idp.sharedkernel.tenant

import com.github.benmanes.caffeine.cache.Caffeine
import com.github.benmanes.caffeine.cache.Ticker
import idp.db.jooq.platform.tables.TenantDomains.TENANT_DOMAINS
import idp.db.jooq.platform.tables.TenantFeatureGrants.TENANT_FEATURE_GRANTS
import idp.db.jooq.platform.tables.TenantLimitOverrides.TENANT_LIMIT_OVERRIDES
import idp.db.jooq.platform.tables.Tenants.TENANTS
import org.jooq.DSLContext
import java.time.Duration
import java.util.Optional
import java.util.UUID

private const val MAX_HOST_LENGTH = 253
private const val MAX_CACHED_HOSTS = 10_000L

enum class TenantStatus {
    REQUESTED,
    APPROVED,
    PROVISIONING,
    ACTIVE,
    SUSPENDED,
    OFFBOARDING,
    DELETED,
}

data class ResolvedTenant(
    val id: UUID,
    val status: TenantStatus,
    val kekUri: String?,
    val name: String,
    val entitlements: Entitlements,
) {
    fun context() = TenantContext(id, kekUri)
}

/** The TTL is the longest a suspended tenant keeps working, and misses are cached so a host flood cannot reach the database. */
class TenantResolver(
    private val platform: PlatformTransaction,
    ttl: Duration,
    ticker: Ticker = Ticker.systemTicker(),
) {
    private val cache =
        Caffeine
            .newBuilder()
            .maximumSize(MAX_CACHED_HOSTS)
            .expireAfterWrite(ttl)
            .ticker(ticker)
            .build<String, Optional<ResolvedTenant>>()

    fun resolve(host: String): ResolvedTenant? {
        if (host.length > MAX_HOST_LENGTH) return null
        return cache.get(host.lowercase()) { Optional.ofNullable(load(it)) }.orElse(null)
    }

    private fun load(host: String): ResolvedTenant? =
        platform.execute { dsl ->
            dsl
                .select(TENANTS.ID, TENANTS.STATUS, TENANTS.KEK_URI, TENANTS.NAME, TENANTS.PLAN)
                .from(TENANT_DOMAINS)
                .join(TENANTS)
                .on(TENANTS.ID.eq(TENANT_DOMAINS.TENANT_ID))
                .where(TENANT_DOMAINS.DOMAIN.eq(host))
                .fetchOne()
                ?.let { (id, status, kekUri, name, plan) ->
                    ResolvedTenant(id, TenantStatus.valueOf(status), kekUri, name, entitlements(dsl, id, plan))
                }
        }

    private fun entitlements(
        dsl: DSLContext,
        tenantId: UUID,
        plan: String,
    ): Entitlements {
        val grants =
            dsl
                .select(TENANT_FEATURE_GRANTS.FEATURE)
                .from(TENANT_FEATURE_GRANTS)
                .where(TENANT_FEATURE_GRANTS.TENANT_ID.eq(tenantId))
                .fetch(TENANT_FEATURE_GRANTS.FEATURE)
        val overrides =
            dsl
                .select(TENANT_LIMIT_OVERRIDES.LIMIT_NAME, TENANT_LIMIT_OVERRIDES.VALUE)
                .from(TENANT_LIMIT_OVERRIDES)
                .where(TENANT_LIMIT_OVERRIDES.TENANT_ID.eq(tenantId))
                .fetchMap(TENANT_LIMIT_OVERRIDES.LIMIT_NAME, TENANT_LIMIT_OVERRIDES.VALUE)
        return Entitlements.stored(tenantId, plan, grants, overrides)
    }
}

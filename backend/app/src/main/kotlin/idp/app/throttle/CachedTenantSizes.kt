package idp.app.throttle

import com.github.benmanes.caffeine.cache.Caffeine
import com.github.benmanes.caffeine.cache.Ticker
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.throttle.TenantSize
import idp.sharedkernel.throttle.TenantSizes
import java.time.Duration
import java.util.UUID

private const val MAX_CACHED_TENANTS = 10_000L

/**
 * Sizes the budget of unknown devices. A size a few minutes old is close enough, a change of the policy too, and a flood of new
 * devices then costs no query per request.
 */
class CachedTenantSizes(
    private val source: () -> TenantSize,
    ttl: Duration,
    ticker: Ticker = Ticker.systemTicker(),
) : TenantSizes {
    private val cache =
        Caffeine
            .newBuilder()
            .maximumSize(MAX_CACHED_TENANTS)
            .expireAfterWrite(ttl)
            .ticker(ticker)
            .build<UUID, TenantSize>()

    override fun size(): TenantSize = cache.get(TenantContext.current().tenantId) { source() }
}

package idp.app.throttle

import com.github.benmanes.caffeine.cache.Caffeine
import com.github.benmanes.caffeine.cache.Ticker
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.throttle.TenantUsers
import java.time.Duration
import java.util.UUID

private const val MAX_CACHED_TENANTS = 10_000L

/**
 * Sizes the budget of unknown devices. A count a few minutes old is close enough, and a flood of new devices then costs no query
 * per request.
 */
class CachedTenantUsers(
    private val source: () -> Long,
    ttl: Duration,
    ticker: Ticker = Ticker.systemTicker(),
) : TenantUsers {
    private val cache =
        Caffeine
            .newBuilder()
            .maximumSize(MAX_CACHED_TENANTS)
            .expireAfterWrite(ttl)
            .ticker(ticker)
            .build<UUID, Long>()

    override fun count(): Long = cache.get(TenantContext.current().tenantId) { source() }
}

package idp.app.web

import com.github.benmanes.caffeine.cache.Caffeine
import com.github.benmanes.caffeine.cache.Ticker
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.web.ClientIp
import java.time.Duration
import java.util.HexFormat
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

private const val MAX_REMEMBERED = 100_000L
private const val MAX_UNKNOWN_PER_ADDRESS = 30
private val WINDOW: Duration = Duration.ofMinutes(1)

/**
 * Keeps a flood of made-up device cookies off Postgres, since the device is looked up before a limit can refuse the request. A token
 * with no live row stays unknown for [window] without a query: no login adopts a token the tenant does not know. An address that
 * presented [maxUnknown] unknown tokens in [window] gets no lookup until the window ends, so its browsers count as unknown and are
 * limited by that address. Each instance counts on its own.
 */
class DeviceLookups(
    private val lookup: (ByteArray) -> Set<UUID>,
    private val maxUnknown: Int = MAX_UNKNOWN_PER_ADDRESS,
    window: Duration = WINDOW,
    ticker: Ticker = Ticker.systemTicker(),
) {
    private val unknownTokens =
        Caffeine
            .newBuilder()
            .maximumSize(MAX_REMEMBERED)
            .expireAfterWrite(window)
            .ticker(ticker)
            .build<String, Boolean>()
    private val unknownByAddress =
        Caffeine
            .newBuilder()
            .maximumSize(MAX_REMEMBERED)
            .expireAfterWrite(window)
            .ticker(ticker)
            .build<String, AtomicInteger>()

    /** The users for whom the device whose token hashes to [tokenHash] is trusted in the current tenant. */
    fun trustedUsers(tokenHash: ByteArray): Set<UUID> {
        val tenant = TenantContext.current().tenantId
        val token = "$tenant/${HexFormat.of().formatHex(tokenHash)}"
        if (unknownTokens.getIfPresent(token) != null) return emptySet()
        val address = "$tenant/${checkNotNull(ClientIp.currentOrNull()) { "No client address in the current scope" }.address}"
        if ((unknownByAddress.getIfPresent(address)?.get() ?: 0) >= maxUnknown) return emptySet()
        return lookup(tokenHash).also { users ->
            if (users.isEmpty()) {
                unknownTokens.put(token, true)
                unknownByAddress.get(address) { AtomicInteger() }.incrementAndGet()
            }
        }
    }
}

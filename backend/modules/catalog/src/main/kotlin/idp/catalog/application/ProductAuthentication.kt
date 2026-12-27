package idp.catalog.application

import com.github.benmanes.caffeine.cache.Caffeine
import com.github.benmanes.caffeine.cache.Ticker
import idp.catalog.adapters.crypto.ProductTokens
import idp.catalog.adapters.crypto.TokenRefused
import idp.catalog.adapters.persistence.Products
import idp.catalog.domain.Product
import idp.sharedkernel.tenant.PlatformTransaction
import java.time.Clock
import java.time.Duration
import java.util.UUID

sealed interface ProductLogin {
    /** A [suspended] product proved who it is and may do nothing. */
    data class Accepted(
        val productId: UUID,
        val suspended: Boolean,
    ) : ProductLogin

    /** [fault] is for the log: a caller who learns it learns how to do better. */
    data class Refused(
        val fault: String,
    ) : ProductLogin
}

/**
 * Tells which product calls. The whole catalog is cached for [ttl], which is the longest a revoked key keeps working, so a flood of
 * tokens of unknown issuers costs no query.
 */
class ProductAuthentication(
    private val transaction: PlatformTransaction,
    ttl: Duration,
    clock: Clock = Clock.systemUTC(),
    ticker: Ticker = Ticker.systemTicker(),
) {
    private val products = Products()
    private val tokens = ProductTokens(clock)

    private val cache =
        Caffeine
            .newBuilder()
            .expireAfterWrite(ttl)
            .ticker(ticker)
            .build<Unit, Map<UUID, Product>>()

    /** [audience] is the origin of the tenant the request came to, so a token for one tenant opens no other. */
    fun authenticate(
        token: String,
        audience: String,
    ): ProductLogin =
        try {
            val product = tokens.verify(token, audience, catalog()::get)
            ProductLogin.Accepted(product.id, suspended = product.suspendedAt != null)
        } catch (refused: TokenRefused) {
            ProductLogin.Refused(refused.fault.name.lowercase())
        }

    private fun catalog(): Map<UUID, Product> = cache.get(Unit) { transaction.execute { dsl -> products.list(dsl).associateBy { it.id } } }
}

package idp.sharedkernel.throttle

import java.time.Duration

sealed interface RateDecision {
    data object Allowed : RateDecision

    data class Rejected(
        val retryAfter: Duration,
    ) : RateDecision
}

/** [budget] is the budget of the tenant that refused, null for any other limit. */
class TooManyRequestsException(
    val retryAfter: Duration,
    val budget: ThrottleBudget? = null,
) : RuntimeException("Too many requests")

enum class GateClaim {
    /** This call set the key. */
    CLAIMED,

    /** The key was set already, by this instance or another. */
    TAKEN,

    /** The store could not tell, so nobody claims. */
    UNAVAILABLE,
}

/** A key that one caller of all instances sets, and that stays set for a period. */
fun interface ThrottleGate {
    fun claim(
        key: String,
        period: Duration,
    ): GateClaim
}

interface RateLimiter {
    fun acquire(
        key: String,
        limit: ThrottleLimit,
    ): RateDecision
}

/** For an environment whose every request comes from one address, such as the e2e tests. The limits keep their periods. */
class ScaledRateLimiter(
    private val limiter: RateLimiter,
    private val factor: Long,
) : RateLimiter,
    AutoCloseable {
    init {
        require(factor >= 1) { "A throttle multiplier below 1 is refused: $factor" }
    }

    override fun acquire(
        key: String,
        limit: ThrottleLimit,
    ): RateDecision = limiter.acquire(key, ThrottleLimit(Math.multiplyExact(limit.capacity, factor), limit.period))

    override fun close() {
        (limiter as? AutoCloseable)?.close()
    }
}

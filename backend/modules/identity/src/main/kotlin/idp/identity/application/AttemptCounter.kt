package idp.identity.application

import idp.identity.domain.credential.AttemptDelay
import java.time.Instant

/** The failures one counter has seen and the moment the next attempt may come. */
class Attempts(
    val failed: Int,
    val nextAttemptAt: Instant?,
)

/**
 * A delay counter of one factor that the caller keeps instead of the credential's own, such as that of a trusted device. The rule of
 * the delay stays here: the caller only stores what this module computes.
 */
interface AttemptCounter {
    /** Null when the counter is gone, as when its device lost the trust meanwhile. */
    fun current(): Attempts?

    /** Stores [nextAttemptAt] and one more failure only while the counter still holds [seen], so of parallel attempts one goes on. */
    fun claim(
        seen: Attempts,
        nextAttemptAt: Instant?,
    ): Boolean

    fun clear()
}

/** Counts the attempt before the check, as the credential counters do, so a crash or a parallel burst wins no free guess. */
internal fun AttemptCounter.claimAt(now: Instant): Boolean {
    val seen = current() ?: return false
    if (seen.nextAttemptAt?.let(now::isBefore) == true) return false
    return claim(seen, AttemptDelay.nextAttemptAfterFailure(seen.failed, now))
}

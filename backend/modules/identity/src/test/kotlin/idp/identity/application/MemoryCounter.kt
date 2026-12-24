package idp.identity.application

import java.time.Instant

/** A counter of the caller, as a trusted device keeps one, held in memory. [gone] stands for a device that lost its trust. */
internal class MemoryCounter : AttemptCounter {
    @Volatile var attempts = Attempts(0, null)

    @Volatile var gone = false

    @Volatile var cleared = 0

    override fun current(): Attempts? = attempts.takeUnless { gone }

    @Synchronized
    override fun claim(
        seen: Attempts,
        nextAttemptAt: Instant?,
    ): Boolean {
        if (gone || attempts.failed != seen.failed) return false
        attempts = Attempts(seen.failed + 1, nextAttemptAt)
        return true
    }

    override fun clear() {
        attempts = Attempts(0, null)
        cleared++
    }
}

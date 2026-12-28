package idp.outbound.domain

import idp.outbound.application.ConnectionNotChecked
import idp.outbound.application.ProvisioningProblem
import idp.sharedkernel.domain.ServiceUrl
import java.time.Duration
import java.time.Instant
import java.util.UUID

private val FIRST_WAIT: Duration = Duration.ofMinutes(1)
private val LONGEST_WAIT: Duration = Duration.ofHours(1)
private val WARN_AFTER: Duration = Duration.ofDays(1)

internal class Failure(
    val problem: ProvisioningProblem,
    val since: Instant,
)

/**
 * How the IdP reaches the accounts of one Service Provider, and how far it is with them. At most one event of a sync is on its way, the
 * one that carries [turn], so taking the next number makes every event before it do nothing.
 */
internal class Connection(
    val spId: UUID,
    url: ServiceUrl? = null,
    tokenCiphertext: ByteArray? = null,
    enabled: Boolean = false,
    patches: Boolean = true,
    checkedAt: Instant? = null,
    problem: ProvisioningProblem? = null,
    problemSince: Instant? = null,
    warnedAt: Instant? = null,
    failures: Int = 0,
    syncedAt: Instant? = null,
    queued: Boolean = false,
    dirty: Boolean = false,
    turn: Long = 0,
    val version: Long = 0,
    erringSince: Instant? = null,
) {
    var url = url
        private set
    var tokenCiphertext = tokenCiphertext
        private set
    var enabled = enabled
        private set
    var patches = patches
        private set
    var checkedAt = checkedAt
        private set
    var problem = problem
        private set
    var problemSince = problemSince
        private set
    var warnedAt = warnedAt
        private set
    var failures = failures
        private set
    var syncedAt = syncedAt
        private set
    var queued = queued
        private set
    var dirty = dirty
        private set
    var turn = turn
        private set
    var erringSince = erringSince
        private set

    /** True when the address is another one: then nothing known of the accounts holds, and the admin turns the sync on again. */
    fun connect(
        url: ServiceUrl,
        tokenCiphertext: ByteArray,
    ): Boolean {
        val moved = url != this.url
        this.url = url
        this.tokenCiphertext = tokenCiphertext
        checkedAt = null
        clearProblem()
        rest()
        if (moved) {
            enabled = false
            syncedAt = null
        }
        return moved
    }

    /**
     * Follows the address of a product. True when it is another one: then nothing known of the accounts holds. The sync stays on, as the
     * operators who moved the product answer for the new address.
     */
    fun follow(url: ServiceUrl): Boolean {
        if (url == this.url) return false
        this.url = url
        checkedAt = null
        syncedAt = null
        clearProblem()
        return true
    }

    fun recheck() {
        checkedAt = null
        clearProblem()
    }

    fun checked(
        patches: Boolean,
        now: Instant,
    ) {
        this.patches = patches
        checkedAt = now
        clearProblem()
    }

    fun checkFailed(
        problem: ProvisioningProblem,
        now: Instant,
    ) = note(problem, now)

    /** Nobody gave the address of a [product], so there is nothing to try before, and its first turn checks it. */
    fun enable(product: Boolean = false) {
        if (checkedAt == null && !product) throw ConnectionNotChecked(spId)
        enabled = true
    }

    /** Ends a turn under way too, which finds its number gone. */
    fun pause() {
        enabled = false
        clearProblem()
        rest()
    }

    /** True when an event has to go out for it. While one is on its way, that one looks again instead. One set for a retry is overtaken. */
    fun request(): Boolean {
        if (!enabled) return false
        dirty = queued
        if (queued) return false
        next()
        return true
    }

    /** Goes past a wait, and past an event that got lost. */
    fun requestNow() {
        check(enabled) { "A paused connection syncs nothing" }
        dirty = false
        next()
    }

    fun awaits(turn: Long): Boolean = enabled && this.turn == turn

    /** What changes from here on needs another look. */
    fun begin() {
        dirty = false
    }

    /** Asks for the next turn, which carries [turn] from here on. */
    fun next() {
        queued = true
        turn++
    }

    /** As [next], for accounts that failed alone: a change of anybody else does not wait for them. */
    fun retry() {
        queued = false
        turn++
    }

    fun worked() = clearProblem()

    /** No call of a turn worked, and the service answered an account with an error of its own. */
    fun erred(now: Instant) {
        erringSince = erringSince ?: now
    }

    /** What the service fails with now, and since when. Null while it works, and for one that is left alone, whatever failed before. */
    fun failure(): Failure? {
        val stopped = problem?.takeIf { queued }?.let { Failure(it, checkNotNull(problemSince)) }
        val erring = erringSince?.let { Failure(ProvisioningProblem.SERVER_ERROR, it) }
        return listOfNotNull(stopped, erring).minByOrNull { it.since }
    }

    fun settled(now: Instant) {
        syncedAt = now
        rest()
    }

    /** For a tenant or a Service Provider that is not served now. Whoever makes them so again asks for a sync. */
    fun rest() {
        queued = false
        dirty = false
        erringSince = null
        turn++
    }

    /** How long to wait before the next try. A service that names a time is heard, up to the longest wait. */
    fun failed(
        problem: ProvisioningProblem?,
        retryAfter: Duration?,
        now: Instant,
    ): Duration {
        failures++
        problem?.let { note(it, now) }
        val usual = FIRST_WAIT.multipliedBy(1L shl (failures - 1).coerceAtMost(6)).coerceAtMost(LONGEST_WAIT)
        return maxOf(usual, retryAfter ?: Duration.ZERO).coerceAtMost(LONGEST_WAIT)
    }

    /** True once for each problem that lasted [WARN_AFTER]: whoever leaves meanwhile keeps their account, and an admin should know. */
    fun warn(now: Instant): Boolean {
        val since = problemSince ?: return false
        if (warnedAt != null || since.plus(WARN_AFTER) > now) return false
        warnedAt = now
        return true
    }

    private fun note(
        problem: ProvisioningProblem,
        now: Instant,
    ) {
        this.problem = problem
        problemSince = problemSince ?: now
    }

    private fun clearProblem() {
        problem = null
        problemSince = null
        warnedAt = null
        erringSince = null
        failures = 0
    }
}

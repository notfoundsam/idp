package idp.operators.application

import org.springframework.jdbc.core.JdbcTemplate
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal const val LOCK_WAIT_SECONDS = 30L
private const val POLL_MILLIS = 20L

internal fun JdbcTemplate.waitingForLock(): Boolean =
    queryForObject(
        "SELECT exists (SELECT FROM pg_locks l JOIN pg_stat_activity a ON a.pid = l.pid " +
            "WHERE NOT l.granted AND a.datname = current_database())",
        Boolean::class.java,
    ) == true

/** Polls rather than sleeps a fixed time, since the Docker VM may stall for seconds. True once a transaction waits for a lock. */
internal fun JdbcTemplate.awaitLockWait(): Boolean {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(LOCK_WAIT_SECONDS)
    while (!waitingForLock() && System.nanoTime() < deadline) Thread.sleep(POLL_MILLIS)
    return waitingForLock()
}

/**
 * [clock], except that its first reading comes back only once another transaction waits for a lock. A service stays where it read the
 * clock, holding what it holds by then, until the call it races with waits for it.
 */
internal class ClockPausedUntilLockWait(
    private val clock: Clock,
    private val sql: JdbcTemplate,
) : Clock() {
    val reached = CountDownLatch(1)

    @Volatile
    var waited = false
        private set

    private val first = AtomicBoolean(true)

    override fun instant(): Instant {
        val now = clock.instant()
        if (first.compareAndSet(true, false)) {
            reached.countDown()
            waited = sql.awaitLockWait()
        }
        return now
    }

    override fun getZone(): ZoneId = clock.zone

    override fun withZone(zone: ZoneId?): Clock = this
}

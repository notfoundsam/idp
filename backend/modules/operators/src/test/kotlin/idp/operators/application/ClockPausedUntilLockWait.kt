package idp.operators.application

import idp.sharedkernel.testing.awaitLockWaits
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean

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
            waited = sql.awaitLockWaits()
        }
        return now
    }

    override fun getZone(): ZoneId = clock.zone

    override fun withZone(zone: ZoneId?): Clock = this
}

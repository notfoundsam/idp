package idp.sharedkernel.testing

import org.springframework.jdbc.core.JdbcTemplate
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

const val LOCK_WAIT_SECONDS = 30L
private const val POLL_MILLIS = 20L

/** How many sessions of this database wait for a lock. */
fun JdbcTemplate.lockWaits(): Int =
    queryForObject(
        "SELECT count(DISTINCT l.pid) FROM pg_locks l JOIN pg_stat_activity a ON a.pid = l.pid " +
            "WHERE NOT l.granted AND a.datname = current_database()",
        Int::class.java,
    ) ?: 0

/**
 * Polls rather than sleeps a fixed time, since the Docker VM may stall for seconds. True once [count] sessions wait for a lock. Stops
 * early once [done] holds, as a call that never waits does.
 */
fun JdbcTemplate.awaitLockWaits(
    count: Int = 1,
    done: () -> Boolean = { false },
): Boolean {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(LOCK_WAIT_SECONDS)
    while (lockWaits() < count && !done() && System.nanoTime() < deadline) Thread.sleep(POLL_MILLIS)
    return lockWaits() >= count
}

/** Starts [call] beside the open transaction of the caller, and comes back once it waits for a lock that one holds. */
fun <T> JdbcTemplate.startWaiting(call: () -> T): CompletableFuture<Result<T>> =
    CompletableFuture.supplyAsync { runCatching(call) }.also { started ->
        check(awaitLockWaits { started.isDone }) { "The call waited for no lock" }
    }

fun <T> CompletableFuture<Result<T>>.outcome(): Result<T> = get(LOCK_WAIT_SECONDS, TimeUnit.SECONDS)

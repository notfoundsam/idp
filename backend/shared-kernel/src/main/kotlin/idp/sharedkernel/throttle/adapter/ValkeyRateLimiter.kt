package idp.sharedkernel.throttle.adapter

import idp.sharedkernel.throttle.GateClaim
import idp.sharedkernel.throttle.RateDecision
import idp.sharedkernel.throttle.RateLimiter
import idp.sharedkernel.throttle.ThrottleGate
import idp.sharedkernel.throttle.ThrottleLimit
import io.lettuce.core.ClientOptions
import io.lettuce.core.RedisClient
import io.lettuce.core.RedisNoScriptException
import io.lettuce.core.RedisURI
import io.lettuce.core.ScriptOutputType
import io.lettuce.core.SetArgs
import io.lettuce.core.SocketOptions
import io.lettuce.core.SslOptions
import io.lettuce.core.SslVerifyMode
import io.lettuce.core.TimeoutOptions
import io.lettuce.core.api.StatefulRedisConnection
import io.lettuce.core.codec.Base16
import io.lettuce.core.codec.ByteArrayCodec
import io.lettuce.core.codec.RedisCodec
import io.lettuce.core.codec.StringCodec
import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.MeterRegistry
import org.slf4j.LoggerFactory
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.time.Clock
import java.time.Duration
import java.time.temporal.ChronoUnit
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.TrustManagerFactory

private const val FAILURES = "idp.throttle.failures"
private const val CLOSED = 0L
private val TLS_PROTOCOLS = arrayOf("TLSv1.3", "TLSv1.2")
private val GATE_VALUE = byteArrayOf(1)

/**
 * A bucket that starts full and refills evenly, kept as the moment it will be full again, in microseconds of the clock of Valkey. Takes
 * one token and answers 0, or takes none and answers the microseconds until the next one. Valkey runs a script alone, so callers of one
 * bucket neither read a stale count nor have to try again.
 */
private val TAKE_TOKEN =
    """
    local time = redis.call('TIME')
    local now = tonumber(time[1]) * 1000000 + tonumber(time[2])
    local period = tonumber(ARGV[1])
    local full = tonumber(redis.call('GET', KEYS[1]) or '') or now
    full = math.min(math.max(full, now), now + period) + tonumber(ARGV[2])
    if full > now + period then return full - now - period end
    redis.call('SET', KEYS[1], string.format('%.0f', full), 'PX', math.ceil((full - now) / 1000))
    return 0
    """.trimIndent().toByteArray()

private val log = LoggerFactory.getLogger(ValkeyRateLimiter::class.java)

/** Admits one probe at a time while open, so a dead server costs one timeout per cooldown and not one per request. */
private class Breaker(
    private val cooldown: Duration,
    private val clock: Clock,
) {
    // Starts as an expired cooldown, so the first caller makes the connection and concurrent ones do not queue behind it.
    private val openUntil = AtomicLong(clock.millis())

    fun admits(): Boolean {
        val until = openUntil.get()
        if (until == CLOSED) return true
        val now = clock.millis()
        return now >= until && openUntil.compareAndSet(until, now + cooldown.toMillis())
    }

    fun open() = openUntil.set(clock.millis() + cooldown.toMillis())

    fun close() = openUntil.set(CLOSED)
}

/** A `rediss://` server is trusted through the certificates of [tlsCa] alone, and its name must match the URL. */
private fun tlsOptions(tlsCa: String): SslOptions {
    val certificates =
        try {
            CertificateFactory.getInstance("X.509").generateCertificates(tlsCa.byteInputStream())
        } catch (failure: CertificateException) {
            throw IllegalArgumentException("VALKEY_TLS_CA holds no certificate", failure)
        }
    require(certificates.isNotEmpty()) { "VALKEY_TLS_CA holds no certificate" }
    val anchors =
        KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            certificates.forEachIndexed { index, certificate -> setCertificateEntry("ca-$index", certificate) }
        }
    val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(anchors) }
    return SslOptions
        .builder()
        .jdkSslProvider()
        .trustManager(trust)
        .protocols(*TLS_PROTOCOLS)
        .build()
}

/**
 * Fails open: Postgres keeps the counters that must not be lost, and this limiter only sheds load. Its gates sit behind the same
 * breaker and claim nothing while Valkey is away.
 * Connecting has its own timeout: TLS and AUTH on a cold JVM outlast a command, and only one probe waits for them.
 */
class ValkeyRateLimiter(
    url: String,
    private val timeout: Duration,
    connectTimeout: Duration,
    cooldown: Duration,
    registry: MeterRegistry,
    clock: Clock = Clock.systemUTC(),
    password: String = "",
    tlsCa: String = "",
) : RateLimiter,
    ThrottleGate,
    AutoCloseable {
    private val uri: RedisURI =
        RedisURI.create(url).also {
            it.setTimeout(connectTimeout)
            if (password.isNotEmpty()) it.setAuthentication(password)
            if (it.isSsl) it.setVerifyPeer(SslVerifyMode.FULL)
        }

    init {
        require(uri.isSsl == tlsCa.isNotBlank()) {
            if (uri.isSsl) "A rediss:// VALKEY_URL needs VALKEY_TLS_CA" else "VALKEY_TLS_CA needs a rediss:// VALKEY_URL"
        }
    }

    private val client: RedisClient =
        RedisClient.create().also {
            it.options =
                ClientOptions
                    .builder()
                    .disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS)
                    .socketOptions(SocketOptions.builder().connectTimeout(connectTimeout).build())
                    .timeoutOptions(TimeoutOptions.enabled(timeout))
                    .apply { if (uri.isSsl) sslOptions(tlsOptions(tlsCa)) }
                    .build()
        }
    private val breaker = Breaker(cooldown, clock)
    private val failures: Counter = registry.counter(FAILURES)
    private val scriptHash: String = Base16.digest(TAKE_TOKEN)

    @Volatile
    private var connection: StatefulRedisConnection<String, ByteArray>? = null

    override fun acquire(
        key: String,
        limit: ThrottleLimit,
    ): RateDecision {
        if (!breaker.admits()) return RateDecision.Allowed
        return try {
            val wait = take("$key:${limit.capacity}:${limit.period.toMillis()}", limit)
            breaker.close()
            if (wait == 0L) RateDecision.Allowed else RateDecision.Rejected(Duration.of(wait, ChronoUnit.MICROS))
        } catch (failure: RuntimeException) {
            failed(failure)
            RateDecision.Allowed
        }
    }

    override fun claim(
        key: String,
        period: Duration,
    ): GateClaim {
        if (!breaker.admits()) return GateClaim.UNAVAILABLE
        return try {
            val set = connection().sync().set(key, GATE_VALUE, SetArgs.Builder.nx().px(period.toMillis()))
            breaker.close()
            if (set == null) GateClaim.TAKEN else GateClaim.CLAIMED
        } catch (failure: RuntimeException) {
            failed(failure)
            GateClaim.UNAVAILABLE
        }
    }

    private fun failed(failure: RuntimeException) {
        log.warn("Rate limits are off: Valkey failed with {}", failure.javaClass.simpleName)
        failures.increment()
        breaker.open()
    }

    /** Connects on first use, so `app` starts without Valkey. Only a breaker probe can get here unconnected. */
    private fun connection(): StatefulRedisConnection<String, ByteArray> =
        connection ?: client.connect(RedisCodec.of(StringCodec.UTF8, ByteArrayCodec.INSTANCE), uri).also { connection = it }

    /** How long to wait for a token, in microseconds, and 0 when this call took one. The limit is part of [key], so a changed one counts anew. */
    private fun take(
        key: String,
        limit: ThrottleLimit,
    ): Long {
        val period = TimeUnit.MICROSECONDS.convert(limit.period)
        val arguments = arrayOf(period, maxOf(period / limit.capacity, 1)).map { "$it".toByteArray() }.toTypedArray()
        val commands = connection().sync()
        return try {
            commands.evalsha(scriptHash, ScriptOutputType.INTEGER, arrayOf(key), *arguments)
        } catch (_: RedisNoScriptException) {
            commands.eval(TAKE_TOKEN, ScriptOutputType.INTEGER, arrayOf(key), *arguments)
        }
    }

    override fun close() {
        connection?.close()
        client.shutdown(Duration.ZERO, timeout)
    }
}

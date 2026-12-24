package idp.app.web

import com.github.benmanes.caffeine.cache.Ticker
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.web.ClientIp
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import java.time.Duration
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

private const val MAX_UNKNOWN = 3
private val WINDOW: Duration = Duration.ofMinutes(1)

private class MovableTicker : Ticker {
    val nanos = AtomicLong()

    override fun read(): Long = nanos.get()

    fun advance(duration: Duration) {
        nanos.addAndGet(duration.toNanos())
    }
}

private fun hash(seed: Int) = ByteArray(32) { seed.toByte() }

class DeviceLookupsTest :
    FunSpec({
        val acme = TenantContext(UUID.randomUUID(), null)
        val globex = TenantContext(UUID.randomUUID(), null)
        val user = UUID.randomUUID()
        val known = hash(0)

        /** Looks up as a request from [address] in [tenant] would, and counts what reached the database. */
        class Lookups {
            val ticker = MovableTicker()
            val asked = mutableListOf<List<Byte>>()
            val lookups =
                DeviceLookups(
                    { tokenHash ->
                        asked += tokenHash.toList()
                        if (tokenHash.contentEquals(known)) setOf(user) else emptySet()
                    },
                    MAX_UNKNOWN,
                    WINDOW,
                    ticker,
                )

            fun trusted(
                tokenHash: ByteArray,
                address: String = "198.51.100.1",
                tenant: TenantContext = acme,
            ): Set<UUID> = TenantContext.with(tenant) { ClientIp.with(ClientIp(address)) { lookups.trustedUsers(tokenHash) } }
        }

        test("a known token is read on every request") {
            val lookups = Lookups()

            repeat(2) { lookups.trusted(known) shouldBe setOf(user) }

            lookups.asked.size shouldBe 2
        }

        test("an unknown token is read once in a window, and again after it") {
            val lookups = Lookups()

            repeat(2) { lookups.trusted(hash(1)).shouldBeEmpty() }
            lookups.asked.size shouldBe 1

            lookups.ticker.advance(WINDOW)
            lookups.trusted(hash(1)).shouldBeEmpty()
            lookups.asked.size shouldBe 2
        }

        test("an address that made up enough tokens is read no more until the window ends, other addresses and tenants are") {
            val lookups = Lookups()
            (1..MAX_UNKNOWN).forEach { lookups.trusted(hash(it)).shouldBeEmpty() }

            lookups.trusted(hash(MAX_UNKNOWN + 1)).shouldBeEmpty()
            lookups.trusted(known).shouldBeEmpty()
            lookups.asked.size shouldBe MAX_UNKNOWN

            lookups.trusted(known, address = "198.51.100.2") shouldBe setOf(user)
            lookups.trusted(known, tenant = globex) shouldBe setOf(user)
            lookups.ticker.advance(WINDOW)
            lookups.trusted(known) shouldBe setOf(user)
        }

        test("a token unknown in one tenant is still read in another") {
            val lookups = Lookups()

            lookups.trusted(hash(1)).shouldBeEmpty()
            lookups.trusted(hash(1), tenant = globex).shouldBeEmpty()

            lookups.asked.size shouldBe 2
        }

        test("a lookup without a client address fails instead of sharing one bucket among all callers of the tenant") {
            val lookups = Lookups()

            shouldThrow<IllegalStateException> { TenantContext.with(acme) { lookups.lookups.trustedUsers(hash(1)) } }
            lookups.asked.shouldBeEmpty()
        }
    })

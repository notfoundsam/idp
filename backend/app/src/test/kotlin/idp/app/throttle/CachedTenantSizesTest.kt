package idp.app.throttle

import com.github.benmanes.caffeine.cache.Ticker
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.throttle.TenantSize
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.Duration
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

private val TTL: Duration = Duration.ofMinutes(10)

private class MovableTicker : Ticker {
    val nanos = AtomicLong()

    override fun read(): Long = nanos.get()

    fun advance(duration: Duration) {
        nanos.addAndGet(duration.toNanos())
    }
}

class CachedTenantSizesTest :
    FunSpec({
        val acme = TenantContext(UUID.randomUUID(), null)
        val globex = TenantContext(UUID.randomUUID(), null)

        test("the size is read once per tenant and kept until it expires") {
            val ticker = MovableTicker()
            val counts = mutableMapOf(acme.tenantId to 30L, globex.tenantId to 50_000L)
            var reads = 0
            val sizes =
                CachedTenantSizes(
                    {
                        reads++
                        TenantSize(counts.getValue(TenantContext.current().tenantId))
                    },
                    TTL,
                    ticker,
                )

            TenantContext.with(acme) { sizes.size() } shouldBe TenantSize(30)
            TenantContext.with(globex) { sizes.size() } shouldBe TenantSize(50_000)
            counts[acme.tenantId] = 31

            ticker.advance(TTL.minusSeconds(1))
            TenantContext.with(acme) { sizes.size() } shouldBe TenantSize(30)
            reads shouldBe 2

            ticker.advance(Duration.ofSeconds(1))
            TenantContext.with(acme) { sizes.size() } shouldBe TenantSize(31)
            reads shouldBe 3
        }
    })

package idp.catalog.application

import idp.catalog.adapters.persistence.Outages
import idp.sharedkernel.outbox.NewEvent
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.tenant.PlatformTransaction
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

private val TELL_AFTER: Duration = Duration.ofHours(1)
private val TELL_AGAIN_AFTER: Duration = Duration.ofDays(1)

/** One tenant whose accounts the product does not take. [problem] is a name that whoever calls the product gives it. */
class AccountsFailure(
    val productId: UUID,
    val problem: String,
    val since: Instant,
)

/** What the operators are told: how many [tenants] it is so far, [since] when the first of them, and the [problem] of most. */
data class ProductOutage(
    val product: String,
    val tenants: Int,
    val since: Instant,
    val problem: String,
)

/** Tells the operators of a product that takes no accounts, which no admin of a tenant can repair. */
class ProductOutages(
    private val transaction: PlatformTransaction,
    private val outbox: OutboxPublisher,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val outages = Outages()

    /**
     * [failures] are those of every tenant now, so a product without any, however short, works again. A failure counts once it lasted
     * [TELL_AFTER]. An outage is told once, and again when it reached another tenant since or began anew there, [TELL_AGAIN_AFTER] at
     * the earliest: tenants find out one by one, as somebody changes there.
     */
    fun report(failures: List<AccountsFailure>) {
        val now = clock.instant()
        val lasting = failures.filter { it.since <= now - TELL_AFTER }.groupBy { it.productId }
        transaction.execute { dsl ->
            outages.endAllBut(dsl, failures.map { it.productId }.toSet())
            lasting.forEach { (productId, failing) ->
                val latest = failing.maxOf { it.since } + TELL_AFTER
                val told = outages.tell(dsl, productId, now, now - TELL_AGAIN_AFTER, latest) ?: return@forEach
                val problem =
                    failing
                        .groupingBy { it.problem }
                        .eachCount()
                        .maxBy { it.value }
                        .key
                val outage = ProductOutage(told.name, failing.size, failing.minOf { it.since }, problem)
                outbox.publish(dsl, NewEvent(CatalogEvents.PRODUCT_AGGREGATE, productId, told.version, CatalogEvents.OUTAGE, outage))
            }
        }
    }
}

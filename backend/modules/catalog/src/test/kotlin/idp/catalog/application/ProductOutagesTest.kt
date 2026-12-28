package idp.catalog.application

import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.testing.MovableClock
import idp.sharedkernel.testing.TestDatabase
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import org.springframework.jdbc.core.JdbcTemplate
import tools.jackson.databind.json.JsonMapper
import java.time.Duration
import java.time.Instant
import java.util.UUID

private const val DOWN = "UNREACHABLE"
private const val REFUSES = "UNAUTHORIZED"

private class Told(
    val productId: UUID,
    val product: String,
    val tenants: Int,
    val since: Instant,
    val problem: String,
)

private class Catalog {
    val database = TestDatabase.migrated()
    val sql = JdbcTemplate(database.owner())
    val clock = MovableClock()
    val outages = ProductOutages(PlatformTransaction(database.role("worker_runtime")), OutboxPublisher(clock), clock)

    fun product(name: String = "Wiki"): UUID {
        val id = UUID.randomUUID()
        sql.update(
            """
            INSERT INTO platform.catalog_products (id, name, entity_id, acs_url, signing_certificates, authn_requests_signed,
                released_attributes, signed_part, signature_algorithm, scim_url, version, created_at)
            VALUES (?, ?, ?, 'https://wiki.test/acs', '{}', false, '{}', 'ASSERTION', 'RSA_PSS_SHA256', 'https://wiki.test/scim', 7, now())
            """,
            id,
            name,
            "https://$id.test",
        )
        return id
    }

    fun set(
        product: UUID,
        change: String,
    ) = sql.update("UPDATE platform.catalog_products SET $change WHERE id = ?", product)

    /** Since [minutes] ago, on the clock of the test. */
    fun failing(
        product: UUID,
        minutes: Long,
        problem: String = DOWN,
    ) = AccountsFailure(product, problem, clock.instant().minus(Duration.ofMinutes(minutes)))

    /** The mails this report asks for. */
    fun report(vararg failures: AccountsFailure): List<Told> {
        sql.update("DELETE FROM platform.outbox")
        outages.report(failures.toList())
        return sql.query("SELECT aggregate_id, payload, event_type, aggregate_version FROM platform.outbox") { row, _ ->
            row.getString(3) shouldBe CatalogEvents.OUTAGE
            row.getLong(4) shouldBe 7
            val payload = JsonMapper.builder().build().readTree(row.getString(2))
            Told(
                row.getObject(1, UUID::class.java),
                payload.path("product").asString(),
                payload.path("tenants").asInt(),
                Instant.parse(payload.path("since").asString()),
                payload.path("problem").asString(),
            )
        }
    }
}

class ProductOutagesTest :
    FunSpec({
        test("an outage is told after an hour, in one event for all its tenants, with its start and the reason of most") {
            Catalog().run {
                val wiki = product()
                report(failing(wiki, minutes = 59)).shouldBeEmpty()

                val first = failing(wiki, minutes = 90, problem = REFUSES)
                val told = report(failing(wiki, minutes = 70), first, failing(wiki, minutes = 61), failing(wiki, minutes = 5, REFUSES))

                told shouldHaveSize 1
                told.single().run {
                    listOf(productId, product, tenants, since, problem) shouldBe listOf(wiki, "Wiki", 3, first.since, DOWN)
                }
            }
        }

        test("the same tenants are told once, however long it lasts, and another one a day later at the earliest") {
            Catalog().run {
                val wiki = product()
                val first = failing(wiki, minutes = 90)
                report(first) shouldHaveSize 1
                report(first).shouldBeEmpty()

                clock.offset += Duration.ofHours(23)
                val second = failing(wiki, minutes = 120)
                report(first, second).shouldBeEmpty()

                clock.offset += Duration.ofMinutes(61)
                report(first).shouldBeEmpty()
                report(first, second).single().run { tenants to since } shouldBe (2 to first.since)

                clock.offset += Duration.ofDays(3)
                report(first, second).shouldBeEmpty()
            }
        }

        test("a tenant that failed for less than an hour at the last mail is told by the next") {
            Catalog().run {
                val wiki = product()
                val first = failing(wiki, minutes = 90)
                val young = failing(wiki, minutes = 30)
                report(first, young).single().tenants shouldBe 1

                clock.offset += Duration.ofHours(25)
                report(first, young).single().tenants shouldBe 2
            }
        }

        test("once every tenant works again, the next outage is told without waiting for a day") {
            Catalog().run {
                val wiki = product()
                report(failing(wiki, minutes = 90)) shouldHaveSize 1
                report().shouldBeEmpty()

                clock.offset += Duration.ofHours(2)
                report(failing(wiki, minutes = 61)) shouldHaveSize 1
            }
        }

        test("a failure that begins anew whenever something else worked is told once a day") {
            Catalog().run {
                val wiki = product()
                report(failing(wiki, minutes = 90)) shouldHaveSize 1

                report(failing(wiki, minutes = 1)).shouldBeEmpty()
                clock.offset += Duration.ofHours(2)
                report(failing(wiki, minutes = 90)).shouldBeEmpty()

                clock.offset += Duration.ofHours(23)
                report(failing(wiki, minutes = 90)) shouldHaveSize 1
            }
        }

        test("each product is told by itself, and one that is stopped, takes no accounts or is gone is not") {
            Catalog().run {
                val names = listOf("Wiki", "Board", "Stopped", "Silent")
                val (wiki, board, stopped, silent) = names.map(::product)
                set(stopped, "suspended_at = now()")
                set(silent, "scim_url = NULL")

                val told = report(*listOf(wiki, board, stopped, silent, UUID.randomUUID()).map { failing(it, minutes = 90) }.toTypedArray())

                told.map { it.product } shouldContainExactlyInAnyOrder listOf("Wiki", "Board")
                report(failing(wiki, minutes = 90)).shouldBeEmpty()
                report(failing(wiki, minutes = 90), failing(board, minutes = 90)).map { it.productId } shouldBe listOf(board)
            }
        }
    })

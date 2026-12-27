package idp.worker.handlers

import idp.audit.application.OperatorAuditService
import idp.catalog.application.CatalogEvents
import idp.catalog.application.CatalogService
import idp.catalog.application.ProductSettings
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.outbox.IdempotentHandler
import idp.sharedkernel.outbox.OutboxDispatcher
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantTransaction
import idp.sharedkernel.testing.MovableClock
import idp.sharedkernel.testing.TestDatabase
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Duration
import java.util.UUID

private val DELAY: Duration = Duration.ofHours(24)

/** A database of its own with nothing else polling its outbox, so each test dispatches by hand, on a clock it moves. */
private class Catalog(
    private var counts: Boolean = true,
) {
    val database = TestDatabase.migrated()
    val jdbc = JdbcTemplate(database.owner())
    val clock = MovableClock()
    private val worker = database.role("worker_runtime")
    private val workerPlatform = PlatformTransaction(worker)
    val ops = catalogOn(PlatformTransaction(database.role("ops_runtime")))
    val approver = Actor.Operator(UUID.randomUUID().toString())

    private fun catalogOn(platform: PlatformTransaction) =
        CatalogService(platform, OperatorAuditService(platform), OutboxPublisher(clock), 1, DELAY, clock)

    private val outbox =
        OutboxDispatcher(
            workerPlatform,
            IdempotentHandler(TenantTransaction(worker)),
            listOf(CatalogChangeDueHandler(catalogOn(workerPlatform)) { _, _ -> counts }),
            clock,
            retryDelay = Duration.ofSeconds(1),
        )

    fun scheduled(): UUID {
        val author = Actor.Operator(UUID.randomUUID().toString())
        val id = ops.submitRegister("https://wiki.test", ProductSettings("Wiki", "https://wiki.test/acs"), null, author)
        ops.approveChange(id, approver) { _, _ -> true }
        return id
    }

    /** The alerts go first, so only the due event counts: `OperatorAlertMailHandlerTest` proves them. */
    fun dispatch(): Int {
        jdbc.update("DELETE FROM platform.outbox WHERE event_type = ?", CatalogEvents.ALERT)
        return outbox.dispatch()
    }

    fun due() {
        clock.offset += DELAY.plusMinutes(1)
    }

    fun leave() {
        counts = false
    }

    fun redeliver() {
        jdbc.update("UPDATE platform.outbox SET status = 'PENDING', available_at = now() - interval '1 day'")
    }

    fun event(): String =
        jdbc.queryForObject(
            "SELECT status || ' ' || attempts FROM platform.outbox WHERE event_type = ?",
            String::class.java,
            CatalogEvents.CHANGE_DUE,
        )!!

    fun status(id: UUID): String? = ops.change(id)?.status
}

class CatalogChangeDueHandlerTest :
    FunSpec({
        test("applies a change once its delay ran out, recorded under its last approver") {
            Catalog().run {
                val id = scheduled()
                dispatch() shouldBe 0
                due()

                dispatch() shouldBe 1

                status(id) shouldBe "APPROVED"
                ops.products().single().entityId shouldBe "https://wiki.test"
                jdbc
                    .queryForMap(
                        "SELECT actor, details::text AS details FROM platform.operator_audit WHERE action = 'catalog_change.applied'",
                    ).run {
                        get("actor") shouldBe approver.name
                        get("details").toString() shouldContain "\"applied_by\": \"worker\""
                    }
            }
        }

        test("an event delivered too early goes back to the outbox") {
            Catalog().run {
                val id = scheduled()
                redeliver()

                dispatch() shouldBe 1

                event() shouldBe "PENDING 1"
                status(id) shouldBe "SCHEDULED"
            }
        }

        test("a change whose approver left fails, and its event is done") {
            Catalog().run {
                val id = scheduled()
                due()
                leave()

                dispatch() shouldBe 1

                event().substringBefore(' ') shouldBe "DONE"
                status(id) shouldBe "FAILED"
                ops.products().size shouldBe 0
            }
        }

        test("a vetoed change and a second delivery do nothing") {
            Catalog().run {
                val id = scheduled()
                ops.vetoChange(id, "no", approver)
                due()
                dispatch() shouldBe 1
                status(id) shouldBe "VETOED"

                redeliver()
                dispatch() shouldBe 1
                ops.products().size shouldBe 0
            }
        }
    })

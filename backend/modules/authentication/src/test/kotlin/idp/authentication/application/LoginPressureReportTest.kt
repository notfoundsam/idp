package idp.authentication.application

import idp.identity.application.IdentityService
import idp.identity.application.PasskeyService
import idp.identity.application.TotpService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.crypto.adapter.OpenBaoKeyManagementService
import idp.sharedkernel.outbox.OutboxEvent
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.tenant.TenantTransaction
import idp.sharedkernel.testing.MovableClock
import idp.sharedkernel.testing.TestDatabase
import idp.sharedkernel.testing.TestOpenBao
import idp.sharedkernel.throttle.ThrottleBudget
import idp.sharedkernel.throttle.ThrottleSteps
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ranges.shouldBeIn
import io.kotest.matchers.shouldBe
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

private class PressureAudit : AuditLog {
    val changes = CopyOnWriteArrayList<AuditRecord>()
    var failing = false

    override fun recordChange(record: AuditRecord) {
        check(!failing) { "The journal is down" }
        changes += record
    }

    override fun recordDenial(record: AuditRecord) = Unit
}

private class Rollback : RuntimeException()

class LoginPressureReportTest :
    FunSpec({
        val clock = MovableClock()
        val database = TestDatabase.migrated()
        val sql = JdbcTemplate(database.owner())
        val kms = OpenBaoKeyManagementService(TestOpenBao.address, TestOpenBao.TOKEN)
        val runtime = database.pooled("app_runtime")
        val transaction = TenantTransaction(runtime)
        val keys = KeyHierarchy(kms, transaction, PlatformTransaction(runtime), Duration.ofMinutes(1))
        val audit = PressureAudit()
        val service =
            AuthenticationService(
                transaction,
                keys,
                audit,
                IdentityService(transaction, keys, audit, OutboxPublisher(), clock),
                TotpService(transaction, keys, audit, clock),
                PasskeyService(transaction, audit, clock),
                clock,
                outbox = OutboxPublisher(clock),
            )

        fun tenant(): TenantContext {
            val id = database.tenantSchema()
            sql.update("INSERT INTO platform.tenants (id, name, status) VALUES (?, 'tenant', 'ACTIVE')", id)
            return TenantContext(id, null)
        }

        fun events(tenant: TenantContext): List<Map<String, Any?>> =
            sql.queryForList(
                "SELECT aggregate_type, aggregate_id, event_type, payload::text AS payload FROM platform.outbox WHERE tenant_id = ?",
                tenant.tenantId,
            )

        beforeEach {
            audit.changes.clear()
            audit.failing = false
        }

        test("a report records login.pressure by the system with the budget and the steps, and publishes the event") {
            val tenant = tenant()
            val before = clock.instant()

            TenantContext.with(tenant) { service.reportLoginPressure(ThrottleBudget.UNKNOWN, ThrottleSteps.CREDENTIAL) }

            val after = clock.instant()
            audit.changes.shouldContainExactly(
                AuditRecord(
                    Actor.System,
                    "login.pressure",
                    AuditTarget.tenant(tenant.tenantId),
                    details = mapOf("budget" to "unknown", "steps" to "credential"),
                ),
            )
            val event = events(tenant).also { it shouldHaveSize 1 }.single()
            event["aggregate_type"] shouldBe AuthenticationEvents.LOGIN_AGGREGATE
            event["aggregate_id"] shouldBe tenant.tenantId
            event["event_type"] shouldBe AuthenticationEvents.LOGIN_PRESSURE
            val delivered =
                OutboxEvent(
                    id = UUID.randomUUID(),
                    tenantId = tenant.tenantId,
                    aggregateType = AuthenticationEvents.LOGIN_AGGREGATE,
                    aggregateId = tenant.tenantId,
                    aggregateVersion = 0,
                    eventType = AuthenticationEvents.LOGIN_PRESSURE,
                    correlationId = UUID.randomUUID(),
                    causationId = null,
                    attempts = 0,
                    json = event["payload"] as String,
                )
            val alert = delivered.payload<LoginPressureAlert>()
            alert.budget shouldBe LoginPressureAlert.Budget.UNKNOWN
            alert.steps shouldBe LoginPressureAlert.Steps.CREDENTIAL
            alert.at shouldBeIn before..after
        }

        test("each budget and kind of steps is named in lower case") {
            val tenant = tenant()

            TenantContext.with(tenant) { service.reportLoginPressure(ThrottleBudget.KNOWN, ThrottleSteps.MAIL) }

            audit.changes.single().details shouldBe mapOf("budget" to "known", "steps" to "mail")
        }

        test("a report commits on its own, even when the transaction around it rolls back") {
            val tenant = tenant()

            shouldThrow<Rollback> {
                TenantContext.with(tenant) {
                    transaction.execute {
                        service.reportLoginPressure(ThrottleBudget.UNKNOWN, ThrottleSteps.NAVIGATION)
                        throw Rollback()
                    }
                }
            }

            events(tenant) shouldHaveSize 1
        }

        test("the journal entry and the event commit together, so a failed entry publishes nothing") {
            val tenant = tenant()
            audit.failing = true

            shouldThrow<IllegalStateException> {
                TenantContext.with(tenant) { service.reportLoginPressure(ThrottleBudget.UNKNOWN, ThrottleSteps.CREDENTIAL) }
            }

            events(tenant).shouldBeEmpty()
        }

        test("a report belongs to the tenant of the scope") {
            val acme = tenant()
            val globex = tenant()

            TenantContext.with(acme) { service.reportLoginPressure(ThrottleBudget.UNKNOWN, ThrottleSteps.CREDENTIAL) }

            events(acme) shouldHaveSize 1
            events(globex).shouldBeEmpty()
            audit.changes.single().target shouldBe AuditTarget.tenant(acme.tenantId)
            UUID.fromString(events(acme).single()["aggregate_id"].toString()) shouldBe acme.tenantId
        }
    })

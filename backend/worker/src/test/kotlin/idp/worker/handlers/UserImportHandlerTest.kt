package idp.worker.handlers

import idp.audit.application.AuditService
import idp.identity.application.GroupService
import idp.identity.application.IdentityEvents
import idp.identity.application.IdentityService
import idp.identity.application.UserImportEvents
import idp.identity.application.UserImportReason
import idp.identity.application.UserImportService
import idp.identity.application.UserImportStatus
import idp.identity.application.UserImportView
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.crypto.FieldCipher
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.crypto.adapter.OpenBaoKeyManagementService
import idp.sharedkernel.migration.TenantSchema
import idp.sharedkernel.outbox.EventHandler
import idp.sharedkernel.outbox.IdempotentHandler
import idp.sharedkernel.outbox.OutboxDispatcher
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.tenant.TenantTransaction
import idp.sharedkernel.testing.MovableClock
import idp.sharedkernel.testing.TestDatabase
import idp.sharedkernel.testing.TestOpenBao
import idp.tenancy.application.TenancyService
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Duration
import java.util.UUID

private val ADMIN = Actor.User(UUID.randomUUID())
private val PAUSE = Duration.ofSeconds(10)

/** The outbox, the plan of the tenant and the import as `worker` runs them, on a clock the test moves. */
private class ImportingWorker(
    plan: String = "HUB",
) {
    private val database = TestDatabase.migrated()
    val jdbc = JdbcTemplate(database.owner())
    private val kms = OpenBaoKeyManagementService(TestOpenBao.address, TestOpenBao.TOKEN)
    private val runtime = database.role("worker_runtime")
    private val transaction = TenantTransaction(runtime)
    private val platform = PlatformTransaction(runtime)
    private val keys = KeyHierarchy(kms, transaction, platform, Duration.ofMinutes(1))
    private val audit = AuditService(transaction, keys)
    val clock = MovableClock()
    private val outbox = OutboxPublisher(clock)
    val identity = IdentityService(transaction, keys, audit, outbox, clock)
    private val groups = GroupService(transaction, audit, clock)
    val imports = UserImportService(transaction, keys, audit, outbox, identity, groups, clock, batchSize = 2, pause = PAUSE)
    private val contacts = FieldCipher.platform(kms, kms.createKey("platform-${UUID.randomUUID()}"))
    private val tenancy = TenancyService(platform, audit, outbox, contacts, "idp.test")
    private val id = database.tenantSchema()
    private val kek = kms.createKey("tenant-${UUID.randomUUID()}")

    /** Fails the next batch after its work is done and before it commits. */
    var crash = false
    private val handlers: List<EventHandler> =
        listOf(
            UserImportHandler("user-import-check", UserImportEvents.CHECK_DUE, tenancy, imports, imports::check),
            UserImportHandler("user-import-batch", UserImportEvents.BATCH_DUE, tenancy, imports) { import, version ->
                imports.applyNext(import, version)
                if (crash) {
                    crash = false
                    error("the worker crashed")
                }
            },
        )

    init {
        jdbc.update("INSERT INTO platform.tenants (id, name, status, plan, kek_uri) VALUES (?, 'Acme', 'ACTIVE', ?, ?)", id, plan, kek)
        acting { keys.createTenantKey() }
    }

    fun <T> acting(block: () -> T): T = TenantContext.with(TenantContext(id, kek), block)

    fun dispatch(): Int = OutboxDispatcher(platform, IdempotentHandler(transaction), handlers, clock).dispatch()

    fun later(duration: Duration = PAUSE) {
        clock.offset = clock.offset.plus(duration)
    }

    fun started(vararg users: String): UUID {
        val import = acting { imports.upload(("email\n" + users.joinToString("\n") { "$it@acme.test" }).toByteArray(), ADMIN) }
        dispatch()
        acting { imports.start(import, ADMIN) }
        return import
    }

    fun latest(): UserImportView = acting { imports.latest() }.shouldNotBeNull()

    fun users(): Int = count("\"${TenantSchema(id).name}\".users")

    fun invitations(): Int = count("platform.outbox WHERE event_type = '${IdentityEvents.INVITED}'")

    fun dead(): Int = count("platform.outbox WHERE status = 'DEAD'")

    fun tenant(change: String) = jdbc.update("UPDATE platform.tenants SET $change WHERE id = ?", id)

    private fun count(from: String): Int = jdbc.queryForObject("SELECT count(*) FROM $from", Int::class.java)!!
}

class UserImportHandlerTest :
    FunSpec({
        test("the outbox carries an import from the upload to its end, one batch at a time with a pause between them") {
            ImportingWorker().run {
                started("ada", "bob", "carol")
                latest().status shouldBe UserImportStatus.APPLYING

                dispatch()
                users() shouldBe 2
                dispatch()
                users() shouldBe 2
                later()
                dispatch()

                users() shouldBe 3
                latest().status shouldBe UserImportStatus.DONE
            }
        }

        test("a batch that crashes leaves nothing behind and is done once when it comes again") {
            ImportingWorker().run {
                started("ada", "bob", "carol")
                crash = true
                dispatch()
                users() shouldBe 0
                invitations() shouldBe 0

                later(Duration.ofMinutes(1))
                dispatch()
                users() shouldBe 2
                later()
                dispatch()

                latest().report.shouldNotBeNull().run { listOf(done, newUsers) } shouldBe listOf(3, 3)
                invitations() shouldBe 3
            }
        }

        test("the user limit of the plan holds in worker") {
            ImportingWorker().run {
                val tenant = jdbc.queryForObject("SELECT id FROM platform.tenants", UUID::class.java)
                jdbc.update("INSERT INTO platform.tenant_limit_overrides (tenant_id, limit_name, value) VALUES (?, 'MAX_USERS', 1)", tenant)
                started("ada", "bob")
                dispatch()

                users() shouldBe 1
                latest().report.shouldNotBeNull().refused shouldBe 1
            }
        }

        test("a downgrade or a suspension between two batches ends the import, keeps what it did, and leaves no dead event") {
            listOf("plan = 'FREE'", "status = 'SUSPENDED'").forEach { change ->
                ImportingWorker().run {
                    started("ada", "bob", "carol")
                    dispatch()
                    tenant(change)
                    later()
                    dispatch()

                    latest().run { status to reason } shouldBe (UserImportStatus.CANCELLED to UserImportReason.UNAVAILABLE)
                    users() shouldBe 2
                    dead() shouldBe 0
                }
            }
        }
    })

package idp.worker.handlers

import idp.audit.application.AuditService
import idp.federation.application.FederationEvents
import idp.federation.application.FederationService
import idp.federation.spMetadata
import idp.identity.application.AccessLinkService
import idp.identity.application.GroupEvents
import idp.identity.application.GroupService
import idp.identity.application.IdentityEvents
import idp.identity.application.IdentityService
import idp.identity.application.ProfileChange
import idp.outbound.application.ConnectionView
import idp.outbound.application.Egress
import idp.outbound.application.OutboundEvents
import idp.outbound.application.OutboundService
import idp.outbound.application.OutboundSync
import idp.outbound.application.ProvisioningProblem
import idp.outbound.testing.FakeScimServer
import idp.outbound.testing.ScimAnswer
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.crypto.FieldCipher
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.crypto.adapter.OpenBaoKeyManagementService
import idp.sharedkernel.migration.TenantSchema
import idp.sharedkernel.observability.Failures
import idp.sharedkernel.outbox.IdempotentHandler
import idp.sharedkernel.outbox.OutboxDispatcher
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.scheduling.JobLocks
import idp.sharedkernel.scheduling.JobScheduler
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.tenant.TenantTransaction
import idp.sharedkernel.testing.MovableClock
import idp.sharedkernel.testing.TestDatabase
import idp.sharedkernel.testing.TestOpenBao
import idp.tenancy.application.TenancyEvents
import idp.tenancy.application.TenancyService
import idp.worker.OutboundJob
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Duration
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors

private val ADMIN = Actor.User(UUID.randomUUID())
private const val ADA = "ada@acme.test"
private const val BOB = "bob@acme.test"

/** Both dispatchers of `worker` as [idp.worker.OutboundConfiguration] wires them, on a clock the test moves. */
private class CallingWorker(
    val server: FakeScimServer,
) {
    private val database = TestDatabase.migrated()
    val jdbc = JdbcTemplate(database.owner())
    private val kms = OpenBaoKeyManagementService(TestOpenBao.address, TestOpenBao.TOKEN)
    private val runtime = database.role("worker_runtime")
    val transaction = TenantTransaction(runtime)
    private val platform = PlatformTransaction(runtime)
    private val keys = KeyHierarchy(kms, transaction, platform, Duration.ofMinutes(1))
    val audit = AuditService(transaction, keys)
    val clock = MovableClock()
    private val outbox = OutboxPublisher(clock)
    val identity = IdentityService(transaction, keys, audit, outbox, clock)
    val groups = GroupService(transaction, audit, clock)
    val federation = FederationService(transaction, keys, audit, identity, clock)
    private val egress = Egress(proxy = null, allowLocal = true, deployed = false)
    val outbound = OutboundService(transaction, keys, audit, outbox, federation, egress, clock)
    val sync = OutboundSync(transaction, keys, audit, identity, federation, outbound, { null }, egress, clock, turnSize = 2)
    private val contacts = FieldCipher.platform(kms, kms.createKey("platform-${UUID.randomUUID()}"))
    private val tenancy = TenancyService(platform, audit, outbox, contacts, "idp.test")
    private val id = database.tenantSchema()
    private val kek = kms.createKey("tenant-${UUID.randomUUID()}")

    private val requests =
        listOf(
            IdentityEvents.CHANGED,
            IdentityEvents.EMAIL_CHANGED,
            IdentityEvents.ERASED,
            GroupEvents.MEMBERS_CHANGED,
            TenancyEvents.ENTITLEMENTS_CHANGED,
            TenancyEvents.RESUMED,
        ).map { OutboundRequestHandler(it, outbound) } +
            OutboundRequestHandler(FederationEvents.SP_ACCESS_CHANGED) { outbound.request(it.aggregateId) }
    private val calls =
        listOf(
            OutboundCallHandler(OutboundEvents.SYNC_DUE, tenancy, sync::turn, sync::skip),
            OutboundCallHandler(OutboundEvents.CHECK_DUE, tenancy, sync::check),
        )
    private val main = OutboxDispatcher(platform, IdempotentHandler(transaction), requests, clock, except = OutboundEvents.CALLING)
    val calling = OutboxDispatcher(platform, IdempotentHandler(transaction), calls, clock, batchSize = 1, only = OutboundEvents.CALLING)
    private val nightly = JobScheduler(listOf(OutboundJob(tenancy, outbound, Failures())), JobLocks(platform))

    init {
        jdbc.update("INSERT INTO platform.tenants (id, name, status, plan, kek_uri) VALUES (?, 'Acme', 'ACTIVE', 'HUB', ?)", id, kek)
        acting { keys.createTenantKey() }
    }

    fun <T> acting(block: () -> T): T = TenantContext.with(TenantContext(id, kek), block)

    fun user(email: String): UUID = acting { identity.invite(email, UserRole.USER, ADMIN) }

    fun connected(vararg users: UUID): UUID {
        val sp =
            acting {
                federation.registerServiceProvider("Wiki", spMetadata().toByteArray(), ADMIN).also {
                    federation.assign(it, users.toList(), ADMIN)
                    outbound.connect(it, server.url, "service-token", ADMIN)
                }
            }
        settle()
        acting { outbound.enable(sp, ADMIN) }
        settle()
        return sp
    }

    /** Everything due within the next seconds, by both dispatchers in turn. */
    fun settle() {
        clock.offset += Duration.ofSeconds(3)
        while (main.dispatch() + calling.dispatch() > 0) clock.offset += Duration.ofSeconds(3)
    }

    fun night() = nightly.tick()

    fun tenant(change: String) = jdbc.update("UPDATE platform.tenants SET $change WHERE id = ?", id)

    fun announce(type: String) =
        acting { transaction.execute { outbox.publish(it, idp.sharedkernel.outbox.NewEvent("tenant", id, 1, type)) } }

    fun view(sp: UUID): ConnectionView = acting { outbound.connection(sp) }.shouldNotBeNull()

    fun active(): Set<String> = server.accounts().filterValues { it.path("active").asBoolean() }.keys

    fun count(
        from: String,
        schema: Boolean = false,
    ): Int = jdbc.queryForObject("SELECT count(*) FROM ${if (schema) "\"${TenantSchema(id).name}\".$from" else from}", Int::class.java)!!
}

class OutboundHandlersTest :
    FunSpec({
        fun worker(block: CallingWorker.() -> Unit) = FakeScimServer().use { CallingWorker(it).block() }

        test("every change of people and access reaches the service by its event") {
            worker {
                val ada = user(ADA)
                val bob = user(BOB)
                val sp = connected(ada)
                active() shouldBe setOf(ADA)

                val sales = acting { groups.create("Sales", null, ADMIN) }
                acting { federation.assignGroups(sp, listOf(sales), ADMIN) }
                acting { groups.addMembers(sales, listOf(bob), ADMIN) }
                settle()
                active() shouldBe setOf(ADA, BOB)

                acting { groups.removeMembers(sales, listOf(bob), ADMIN) }
                acting { identity.updateProfile(ada, ProfileChange("Ada", null), ADMIN) }
                settle()
                active() shouldBe setOf(ADA)
                server
                    .accounts()
                    .getValue(ADA)
                    .path("displayName")
                    .asString() shouldBe "Ada"

                acting { identity.eraseUser(ada, ADMIN) }
                settle()
                server.accounts().keys shouldBe setOf(BOB)
                count("platform.outbox WHERE status <> 'DONE'") shouldBe 0
            }
        }

        test("a user without an email comes to the service once they confirm one") {
            worker {
                val ada = acting { identity.invite(null, UserRole.USER, ADMIN, username = "ada") }
                val sp = connected(ada, user(BOB))
                active() shouldBe setOf(BOB)
                view(sp).problems.map { it.userId to it.problem } shouldBe listOf(ada to ProvisioningProblem.NO_EMAIL)

                acting {
                    val link = AccessLinkService(transaction, identity, audit, clock).issueActivations(setOf(ada), ADMIN).single()
                    identity.acceptInvitation(link.token, Actor.Anonymous)
                    identity.requestEmailChange(ada, ADA, Actor.User(ada))
                    identity.confirmEmailChange(checkNotNull(identity.issueEmailChange(ada, Actor.System)))
                }
                settle()

                active() shouldBe setOf(ADA, BOB)
                view(sp).problemCount shouldBe 0
                count("platform.outbox WHERE status <> 'DONE'") shouldBe 0
            }
        }

        test("a downgrade and a suspension stop the calls, and the way back syncs what happened meanwhile") {
            worker {
                val ada = user(ADA)
                val sp = connected(ada)
                listOf(
                    Triple("plan = 'FREE'", "plan = 'HUB'", TenancyEvents.ENTITLEMENTS_CHANGED),
                    Triple("status = 'SUSPENDED'", "status = 'ACTIVE'", TenancyEvents.RESUMED),
                ).forEach { (stop, resume, event) ->
                    tenant(stop)
                    server.calls.clear()
                    acting { federation.unassign(sp, listOf(ada), ADMIN) }
                    settle()
                    night()
                    settle()
                    server.calls.size shouldBe 0
                    view(sp).run { listOf(enabled, working, problem) } shouldBe listOf(true, false, null)

                    tenant(resume)
                    announce(event)
                    settle()
                    active() shouldBe emptySet()
                    acting { federation.assign(sp, listOf(ada), ADMIN) }
                    settle()
                    active() shouldBe setOf(ADA)
                }
            }
        }

        test("a downgrade in the middle of a sync stops it after the turn") {
            worker {
                val sp = connected()
                acting { federation.assign(sp, List(6) { user("user$it@acme.test") }, ADMIN) }
                server.answer = {
                    tenant("plan = 'FREE'")
                    null
                }
                settle()
                server.count("POST") shouldBe 2
                view(sp).working shouldBe false
            }
        }

        test("a service that fails for a day leaves no dead event, and hears of everything once it is back") {
            worker {
                val ada = user(ADA)
                val sp = connected(ada)
                server.answer = { ScimAnswer(500) }
                acting { federation.unassign(sp, listOf(ada), ADMIN) }

                repeat(48) {
                    settle()
                    clock.offset += Duration.ofMinutes(30)
                }

                count("platform.outbox WHERE status = 'DEAD'") shouldBe 0
                active() shouldBe setOf(ADA)
                server.answer = { null }
                clock.offset += Duration.ofHours(1)
                settle()
                active() shouldBe emptySet()
            }
        }

        test("the night finds what no event told, and frees a connection whose event got lost") {
            worker {
                val ada = user(ADA)
                val sp = connected(ada)
                acting { federation.unassign(sp, listOf(ada), ADMIN) }
                acting { outbound.requestAll() }
                jdbc.update("DELETE FROM platform.outbox")
                settle()
                active() shouldBe setOf(ADA)

                night()
                settle()

                active() shouldBe emptySet()
            }
        }

        test("two workers share the turns of one connection and create nobody twice") {
            worker {
                val sp = connected()
                acting { federation.assign(sp, List(12) { user("user$it@acme.test") }, ADMIN) }
                acting { outbound.requestAll() }
                clock.offset += Duration.ofSeconds(3)
                val workers = Executors.newFixedThreadPool(4)
                try {
                    workers
                        .invokeAll(List(4) { Callable { repeat(40) { if (calling.dispatch() == 0) Thread.sleep(20) } } })
                        .forEach { it.get() }
                } finally {
                    workers.shutdownNow()
                }

                active().size shouldBe 12
                server.count("POST") shouldBe 12
            }
        }

        test("a tenant that is deleted meanwhile is left alone") {
            worker {
                val sp = connected(user(ADA))
                acting { outbound.syncAgain(sp, ADMIN) }
                tenant("status = 'DELETED', kek_uri = NULL")
                server.calls.clear()

                settle()

                server.calls.size shouldBe 0
                count("platform.outbox WHERE status = 'PENDING'") shouldBe 0
            }
        }
    })

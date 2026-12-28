package idp.sharedkernel.outbox

import idp.db.jooq.platform.tables.Outbox.OUTBOX
import idp.sharedkernel.migration.TenantSchema
import idp.sharedkernel.migration.query
import idp.sharedkernel.migration.update
import idp.sharedkernel.observability.Failures
import idp.sharedkernel.persistence.VersionConflictException
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.tenant.TenantTransaction
import idp.sharedkernel.testing.MovableClock
import idp.sharedkernel.testing.TestDatabase
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.jooq.exception.DataAccessException
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource
import kotlin.concurrent.thread

private val LEASE: Duration = Duration.ofMinutes(5)
private val RETRY_DELAY: Duration = Duration.ofSeconds(30)
private const val MAX_ATTEMPTS = 3
private const val WAIT_SECONDS = 60L

private class Recording(
    override val eventType: String = "created",
    override val scope: EventScope = EventScope.TENANT,
    override val name: String = "recording",
    private val action: (OutboxEvent) -> Unit = {},
) : EventHandler {
    val seen = CopyOnWriteArrayList<OutboxEvent>()

    override fun handle(event: OutboxEvent) {
        seen += event
        action(event)
    }
}

private data class SignedUpV1(
    val userId: UUID,
)

private data class SignedUpV2(
    val userId: UUID,
    val invitedBy: UUID? = null,
)

private fun event(
    type: String = "created",
    version: Long = 1,
    payload: Any = emptyMap<String, Any>(),
) = NewEvent("user", UUID.randomUUID(), version, type, payload)

private class Outbox {
    val database = TestDatabase.migrated()
    val owner = database.owner()
    val worker = database.role("worker_runtime")
    val a: UUID = database.tenantSchema()
    val b: UUID = database.tenantSchema()
    val clock = MovableClock()
    val publisher = OutboxPublisher(clock)
    val tenants = TenantTransaction(worker)
    val platform = PlatformTransaction(worker)
    val handlerCalls = AtomicInteger()
    val registry = SimpleMeterRegistry()

    init {
        listOf(a, b).forEach { id ->
            owner.update("INSERT INTO platform.tenants (id, name, status, kek_uri) VALUES ('$id', 'tenant', 'ACTIVE', 'kek-$id')")
            owner.update("""CREATE TABLE "${TenantSchema(id).name}".fixture (id int)""")
        }
    }

    fun dispatcher(
        vararg handlers: EventHandler,
        batchSize: Int = 100,
        source: DataSource = worker,
        only: Set<String> = emptySet(),
        except: Set<String> = emptySet(),
    ) = OutboxDispatcher(
        PlatformTransaction(source),
        IdempotentHandler(TenantTransaction(source)),
        handlers.toList(),
        clock,
        batchSize,
        LEASE,
        RETRY_DELAY,
        MAX_ATTEMPTS,
        Failures(registry),
        only,
        except,
    )

    fun failures(): Double =
        registry
            .find("idp.failures")
            .tags("source", "outbox")
            .counter()
            ?.count() ?: 0.0

    fun <T> inTenant(
        id: UUID,
        block: () -> T,
    ): T = TenantContext.with(TenantContext(id, kekUri = null), block)

    fun publish(
        tenant: UUID,
        event: NewEvent = event(),
    ) {
        inTenant(tenant) { tenants.execute { publisher.publish(it, event) } }
    }

    fun publishPlatform(event: NewEvent = event()) {
        platform.execute { publisher.publish(it, event) }
    }

    fun status(): String = owner.query("SELECT status FROM platform.outbox")

    fun attempts(): String = owner.query("SELECT attempts FROM platform.outbox")

    fun processed(tenant: UUID): String = owner.query("""SELECT count(*) FROM "${TenantSchema(tenant).name}".processed_events""")

    fun fixtureRows(tenant: UUID): String = owner.query("""SELECT count(*) FROM "${TenantSchema(tenant).name}".fixture""")

    fun redeliver() {
        owner.update("UPDATE platform.outbox SET status = 'PENDING', attempts = 0, available_at = '${clock.instant()}'")
    }

    fun afterRetryDelay() {
        clock.offset += RETRY_DELAY.multipliedBy(1L shl MAX_ATTEMPTS)
    }
}

class OutboxDispatcherTest :
    FunSpec({
        context("publishing") {
            test("a rolled back transaction publishes nothing") {
                Outbox().run {
                    shouldThrow<IllegalArgumentException> {
                        inTenant(a) {
                            tenants.execute {
                                publisher.publish(it, event())
                                throw IllegalArgumentException("stop")
                            }
                        }
                    }

                    owner.query("SELECT count(*) FROM platform.outbox") shouldBe "0"
                }
            }

            test("an event cannot be published outside a transaction") {
                Outbox().run {
                    val dsl = platform.execute { it }

                    shouldThrow<IllegalStateException> { publisher.publish(dsl, event()) }

                    owner.query("SELECT count(*) FROM platform.outbox") shouldBe "0"
                }
            }

            test("the event carries the tenant and the aggregate version") {
                Outbox().run {
                    val handler = Recording()
                    val published = event(version = 7)
                    publish(a, published)

                    dispatcher(handler).dispatch()

                    handler.seen.single().run {
                        tenantId shouldBe a
                        aggregateId shouldBe published.aggregateId
                        aggregateVersion shouldBe 7
                        causationId.shouldBeNull()
                    }
                }
            }

            test("a tenant role cannot publish for another tenant or for nobody") {
                Outbox().run {
                    fun insert(tenant: String) =
                        """
                        INSERT INTO platform.outbox (id, tenant_id, aggregate_type, aggregate_id, aggregate_version, event_type, correlation_id)
                        VALUES (gen_random_uuid(), $tenant, 'user', gen_random_uuid(), 1, 'created', gen_random_uuid())
                        """

                    listOf("'$b'", "NULL").forEach { tenant ->
                        shouldThrow<DataAccessException> {
                            inTenant(a) { tenants.execute { it.execute(insert(tenant)) } }
                        }.message shouldContain "row-level security"
                    }
                    inTenant(a) { tenants.execute { it.execute(insert("'$a'")) } }

                    owner.query("SELECT tenant_id FROM platform.outbox") shouldBe a.toString()
                }
            }

            test("ops_runtime publishes but does not read") {
                Outbox().run {
                    val ops = PlatformTransaction(database.role("ops_runtime"))

                    ops.execute { publisher.publish(it, event()) }
                    inTenant(a) { ops.execute { publisher.publish(it, event()) } }

                    owner.query("SELECT count(*) FROM platform.outbox") shouldBe "2"
                    shouldThrow<DataAccessException> {
                        ops.execute { it.fetchCount(OUTBOX) }
                    }.message shouldContain "permission denied"
                }
            }

            test("a new event is due by the clock the dispatcher reads, though the database runs ahead of it") {
                Outbox().run {
                    clock.offset = Duration.ofHours(-1)
                    publish(a)

                    dispatcher(Recording()).dispatch() shouldBe 1
                }
            }

            test("an event with a time of its own waits until then") {
                Outbox().run {
                    val handler = Recording()
                    val later = clock.instant().plus(Duration.ofDays(30))
                    publish(a, event().copy(availableAt = later))

                    dispatcher(handler).dispatch() shouldBe 0
                    clock.offset += Duration.ofDays(30)
                    dispatcher(handler).dispatch() shouldBe 1

                    handler.seen shouldHaveSize 1
                }
            }

            test("worker_runtime reads the events of every tenant") {
                Outbox().run {
                    publish(a)
                    publish(b)
                    publishPlatform()

                    platform.execute { it.fetchCount(OUTBOX) } shouldBe 3
                }
            }
        }

        context("claiming") {
            test("two workers never run the same event") {
                Outbox().run {
                    repeat(40) { publish(if (it % 2 == 0) a else b) }
                    val handler = Recording(scope = EventScope.PLATFORM)
                    val pooled = database.role("worker_runtime")
                    val start = CyclicBarrier(2)

                    val workers =
                        List(2) {
                            val dispatcher = dispatcher(handler, batchSize = 5, source = pooled)
                            thread(isDaemon = true) {
                                start.await(WAIT_SECONDS, TimeUnit.SECONDS)
                                while (dispatcher.dispatch() > 0) Unit
                            }
                        }
                    workers.forEach { it.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS)) }

                    workers.map { it.isAlive } shouldBe listOf(false, false)
                    handler.seen shouldHaveSize 40
                    handler.seen.map { it.id }.toSet() shouldHaveSize 40
                    owner.query("SELECT count(*) FROM platform.outbox WHERE status = 'DONE'") shouldBe "40"
                }
            }

            test("a worker skips an event another one holds") {
                Outbox().run {
                    publish(a)
                    publish(b)
                    val handler = Recording(scope = EventScope.PLATFORM)
                    val held =
                        owner.connection.use { connection ->
                            connection.autoCommit = false
                            val id =
                                connection.createStatement().use { statement ->
                                    statement
                                        .executeQuery("SELECT id FROM platform.outbox WHERE tenant_id = '$a' FOR UPDATE")
                                        .use { rows ->
                                            rows.next()
                                            rows.getString(1)
                                        }
                                }

                            dispatcher(handler).dispatch() shouldBe 1
                            connection.rollback()
                            id
                        }

                    handler.seen.single().tenantId shouldBe b
                    owner.query("SELECT status FROM platform.outbox WHERE id = '$held'") shouldBe "PENDING"
                }
            }

            test("a busy tenant does not hold back the others") {
                Outbox().run {
                    repeat(20) { publish(a) }
                    publish(b)
                    publishPlatform()
                    val handler = Recording(scope = EventScope.PLATFORM)

                    dispatcher(handler, batchSize = 3).dispatch()

                    handler.seen.map { it.tenantId } shouldContainExactlyInAnyOrder listOf(a, b, null)
                }
            }

            test("a claimed event comes back after the lease and the late worker does not overwrite the new claim") {
                Outbox().run {
                    publish(a)
                    val second = Recording(scope = EventScope.PLATFORM)
                    val first =
                        Recording(scope = EventScope.PLATFORM) {
                            dispatcher(second).dispatch() shouldBe 0
                            clock.offset = LEASE.plusSeconds(1)
                            dispatcher(second).dispatch() shouldBe 1
                            throw IllegalArgumentException("the first worker fails late")
                        }

                    dispatcher(first).dispatch()

                    second.seen shouldHaveSize 1
                    status() shouldBe "DONE"
                    attempts() shouldBe "2"
                }
            }
        }

        context("idempotency") {
            test("a repeated delivery does not run the handler twice") {
                Outbox().run {
                    publish(a)
                    val handler = Recording()

                    dispatcher(handler).dispatch()
                    redeliver()
                    dispatcher(handler).dispatch()

                    handler.seen shouldHaveSize 1
                    processed(a) shouldBe "1"
                    processed(b) shouldBe "0"
                    status() shouldBe "DONE"
                }
            }

            test("processed_events commits together with the handler") {
                Outbox().run {
                    publish(a)
                    var fail = true
                    val handler =
                        Recording {
                            tenants.execute { it.execute("INSERT INTO fixture VALUES (1)") }
                            if (fail) throw IllegalArgumentException("stop")
                        }

                    dispatcher(handler).dispatch()

                    processed(a) shouldBe "0"
                    fixtureRows(a) shouldBe "0"

                    fail = false
                    afterRetryDelay()
                    dispatcher(handler).dispatch()

                    processed(a) shouldBe "1"
                    fixtureRows(a) shouldBe "1"
                }
            }

            test("a retry skips the handlers that already finished") {
                Outbox().run {
                    publish(a)
                    var fail = true
                    val finished = Recording(name = "finished")
                    val failing = Recording(name = "failing") { if (fail) throw IllegalArgumentException("stop") }
                    val dispatcher = dispatcher(finished, failing)

                    dispatcher.dispatch()
                    fail = false
                    afterRetryDelay()
                    dispatcher.dispatch()

                    finished.seen shouldHaveSize 1
                    failing.seen shouldHaveSize 2
                    status() shouldBe "DONE"
                }
            }

            test("two handlers with one name are rejected") {
                Outbox().run {
                    shouldThrow<IllegalArgumentException> { dispatcher(Recording(), Recording()) }
                }
            }

            test("the redelivery window covers a lease for every attempt and every retry delay") {
                Outbox().run {
                    dispatcher().redeliveryWindow shouldBe LEASE.multipliedBy(3).plus(RETRY_DELAY.multipliedBy(3))
                }
            }
        }

        context("retries") {
            test("a failing event waits for its delay and goes dead at the limit") {
                Outbox().run {
                    publish(a)
                    val handler = Recording { throw IllegalArgumentException("stop") }
                    val dispatcher = dispatcher(handler)

                    dispatcher.dispatch() shouldBe 1
                    status() shouldBe "PENDING"
                    attempts() shouldBe "1"

                    dispatcher.dispatch() shouldBe 0
                    handler.seen shouldHaveSize 1

                    repeat(MAX_ATTEMPTS - 1) {
                        afterRetryDelay()
                        dispatcher.dispatch() shouldBe 1
                    }
                    status() shouldBe "DEAD"

                    afterRetryDelay()
                    dispatcher.dispatch() shouldBe 0
                    handler.seen shouldHaveSize MAX_ATTEMPTS
                }
            }

            test("every failed attempt counts as a failure of the outbox, and a success counts nothing") {
                Outbox().run {
                    publish(a)
                    var fails = true
                    val dispatcher = dispatcher(Recording { if (fails) throw IllegalArgumentException("stop") })

                    dispatcher.dispatch()
                    failures() shouldBe 1.0

                    fails = false
                    afterRetryDelay()
                    dispatcher.dispatch() shouldBe 1
                    status() shouldBe "DONE"
                    failures() shouldBe 1.0
                }
            }

            test("an event that took every attempt down with its worker goes dead without running") {
                Outbox().run {
                    publish(a)
                    owner.update("UPDATE platform.outbox SET attempts = $MAX_ATTEMPTS")
                    val handler = Recording()

                    dispatcher(handler).dispatch() shouldBe 0

                    handler.seen shouldHaveSize 0
                    status() shouldBe "DEAD"
                }
            }

            test("an event nobody handles is finished") {
                Outbox().run {
                    publish(a, event("ignored"))

                    dispatcher(Recording()).dispatch()

                    status() shouldBe "DONE"
                }
            }
        }

        context("version conflict") {
            fun conflict(): Nothing = throw VersionConflictException("tenants", "row", 1)

            test("a platform handler runs again and the event finishes") {
                Outbox().run {
                    publishPlatform()
                    val handler =
                        Recording(scope = EventScope.PLATFORM) {
                            if (handlerCalls.incrementAndGet() < IdempotentHandler.CONFLICT_ATTEMPTS) conflict()
                        }

                    dispatcher(handler).dispatch()

                    handler.seen shouldHaveSize IdempotentHandler.CONFLICT_ATTEMPTS
                    status() shouldBe "DONE"
                    attempts() shouldBe "1"
                }
            }

            test("a tenant handler keeps no row of the attempt that lost") {
                Outbox().run {
                    publish(a)
                    val handler =
                        Recording {
                            tenants.join { it.execute("""INSERT INTO fixture VALUES (1)""") }
                            if (handlerCalls.incrementAndGet() == 1) conflict()
                        }

                    dispatcher(handler).dispatch()

                    handler.seen shouldHaveSize 2
                    fixtureRows(a) shouldBe "1"
                    processed(a) shouldBe "1"
                    status() shouldBe "DONE"
                }
            }

            test("the retries are limited and the event goes back to the queue") {
                Outbox().run {
                    publishPlatform()
                    val handler = Recording(scope = EventScope.PLATFORM) { conflict() }

                    dispatcher(handler).dispatch()

                    handler.seen shouldHaveSize IdempotentHandler.CONFLICT_ATTEMPTS
                    status() shouldBe "PENDING"
                    attempts() shouldBe "1"
                }
            }

            test("any other failure is not repeated at once") {
                Outbox().run {
                    publishPlatform()
                    val handler = Recording(scope = EventScope.PLATFORM) { throw IllegalStateException("broken") }

                    dispatcher(handler).dispatch()

                    handler.seen shouldHaveSize 1
                    status() shouldBe "PENDING"
                }
            }
        }

        context("scope of a handler") {
            test("the worker restores the tenant from the event") {
                Outbox().run {
                    publish(a)
                    publish(b)
                    val seen = CopyOnWriteArrayList<Pair<TenantContext, String>>()
                    val handler =
                        Recording {
                            val role = tenants.execute { dsl -> dsl.fetchOne("SELECT current_user")!!.get(0).toString() }
                            seen += TenantContext.current() to role
                        }

                    dispatcher(handler).dispatch()

                    seen shouldContainExactlyInAnyOrder
                        listOf(
                            TenantContext(a, "kek-$a") to TenantSchema(a).name,
                            TenantContext(b, "kek-$b") to TenantSchema(b).name,
                        )
                    TenantContext.currentOrNull().shouldBeNull()
                }
            }

            test("a tenant handler fails on an event without a tenant") {
                Outbox().run {
                    publishPlatform()
                    val handler = Recording()

                    dispatcher(handler).dispatch()

                    handler.seen shouldHaveSize 0
                    status() shouldBe "PENDING"
                    attempts() shouldBe "1"
                }
            }

            test("a platform handler runs for a tenant without a schema, outside its context") {
                Outbox().run {
                    val provisioning = UUID.randomUUID()
                    owner.update("INSERT INTO platform.tenants (id, name, status) VALUES ('$provisioning', 'new', 'PROVISIONING')")
                    inTenant(provisioning) { platform.execute { publisher.publish(it, event()) } }
                    val contexts = CopyOnWriteArrayList<TenantContext?>()
                    val handler = Recording(scope = EventScope.PLATFORM) { contexts += TenantContext.currentOrNull() }

                    dispatcher(handler).dispatch()

                    handler.seen.single().tenantId shouldBe provisioning
                    contexts.single().shouldBeNull()
                    status() shouldBe "DONE"
                }
            }

            test("an event of a deleted tenant finishes without its tenant handlers, and the platform ones still run") {
                Outbox().run {
                    publish(a)
                    owner.update("""DROP SCHEMA "${TenantSchema(a).name}" CASCADE""")
                    owner.update("UPDATE platform.tenants SET status = 'DELETED' WHERE id = '$a'")
                    val tenant = Recording()
                    val platform = Recording(scope = EventScope.PLATFORM, name = "platform")

                    dispatcher(tenant, platform).dispatch()

                    tenant.seen shouldHaveSize 0
                    platform.seen shouldHaveSize 1
                    status() shouldBe "DONE"
                }
            }

            test("an event of a tenant whose schema went before its status is retried") {
                Outbox().run {
                    publish(a)
                    owner.update("""DROP SCHEMA "${TenantSchema(a).name}" CASCADE""")

                    dispatcher(Recording()).dispatch()

                    status() shouldBe "PENDING"
                    attempts() shouldBe "1"
                }
            }
        }

        context("event chain") {
            test("a reaction inherits the correlation and names its cause") {
                Outbox().run {
                    val reacted = Recording(eventType = "reacted", name = "reacted")
                    val publishing =
                        Recording(name = "publishing") {
                            tenants.execute { dsl -> publisher.publish(dsl, event("reacted")) }
                        }
                    publish(a)

                    dispatcher(publishing, reacted).dispatch()
                    dispatcher(publishing, reacted).dispatch()

                    val cause = publishing.seen.single()
                    reacted.seen.single().run {
                        correlationId shouldBe cause.correlationId
                        causationId shouldBe cause.id
                    }
                }
            }

            test("the chain ends with the handler") {
                Outbox().run {
                    publish(a)
                    dispatcher(Recording()).dispatch()
                    publish(b)
                    val handler = Recording()

                    dispatcher(handler).dispatch()

                    handler.seen
                        .single()
                        .causationId
                        .shouldBeNull()
                }
            }

            test("separate root events get separate correlations") {
                Outbox().run {
                    publish(a)
                    publish(a)
                    val handler = Recording()

                    dispatcher(handler).dispatch()

                    handler.seen.map { it.correlationId }.toSet() shouldHaveSize 2
                }
            }
        }

        context("two dispatchers that share the outbox") {
            test("each takes its own events, and leaves the others where they are") {
                Outbox().run {
                    publish(a, event("call"))
                    publish(a, event("created"))
                    publish(b, event("call"))
                    val calls = Recording(eventType = "call")
                    val rest = Recording()
                    val calling = dispatcher(calls, batchSize = 1, only = setOf("call"))

                    dispatcher(rest, except = setOf("call")).dispatch() shouldBe 1
                    List(3) { calling.dispatch() } shouldBe listOf(1, 1, 0)

                    rest.seen.map { it.eventType } shouldBe listOf("created")
                    calls.seen.map { it.tenantId }.toSet() shouldBe setOf(a, b)
                    owner.query("SELECT count(*) FROM platform.outbox WHERE status = 'DONE'") shouldBe "3"
                }
            }

            test("a handler nobody would ever call is refused at the start") {
                Outbox().run {
                    shouldThrow<IllegalArgumentException> { dispatcher(Recording(), only = setOf("call")) }
                    shouldThrow<IllegalArgumentException> { dispatcher(Recording(eventType = "call"), except = setOf("call")) }
                }
            }

            test("the lag of the calls is apart") {
                Outbox().run {
                    publish(a, event("call"))
                    publish(a, event("created"))
                    val now = clock.instant()
                    owner.update("UPDATE platform.outbox SET available_at = '${now.minusSeconds(600)}' WHERE event_type = 'call'")
                    owner.update("UPDATE platform.outbox SET available_at = '${now.minusSeconds(60)}' WHERE event_type = 'created'")
                    val metrics = OutboxMetrics(platform, clock, calling = setOf("call"))
                    val registry = SimpleMeterRegistry()

                    metrics.bindTo(registry)

                    metrics.lag().toSeconds() shouldBe 60
                    metrics.callingLag().toSeconds() shouldBe 600
                    (registry.get("idp.outbound.lag").gauge().value() >= 600) shouldBe true
                }
            }
        }

        context("metrics") {
            test("the lag counts from the most overdue available_at, not from the age of a row") {
                Outbox().run {
                    publish(a)
                    publish(b)
                    val now = clock.instant()
                    owner.update(
                        "UPDATE platform.outbox SET available_at = '${now.minusSeconds(600)}', created_at = '${now.minusSeconds(3600)}'",
                    )
                    owner.update("UPDATE platform.outbox SET available_at = '${now.minusSeconds(60)}' WHERE tenant_id = '$b'")

                    OutboxMetrics(platform, clock).lag().toSeconds() shouldBe Duration.ofMinutes(10).toSeconds()
                }
            }

            test("an event planned for later, a claimed one and a finished one do not lag") {
                Outbox().run {
                    publish(a)
                    publish(b)
                    publish(a)
                    val now = clock.instant()
                    owner.update("UPDATE platform.outbox SET available_at = '${now.plus(Duration.ofDays(30))}'")
                    owner.update(
                        "UPDATE platform.outbox SET available_at = '${now.minusSeconds(60)}', status = 'DONE' WHERE tenant_id = '$b'",
                    )

                    OutboxMetrics(platform, clock).lag() shouldBe Duration.ZERO
                }
            }

            test("a dead event is counted, and the gauges reach the registry") {
                Outbox().run {
                    publish(a)
                    publish(b)
                    owner.update("UPDATE platform.outbox SET status = 'DEAD' WHERE tenant_id = '$a'")
                    owner.update("UPDATE platform.outbox SET available_at = '${clock.instant().plus(Duration.ofDays(1))}'")
                    val registry = SimpleMeterRegistry()

                    OutboxMetrics(platform, clock).bindTo(registry)

                    registry.get("idp.outbox.dead").gauge().value() shouldBe 1.0
                    registry.get("idp.outbox.lag").gauge().value() shouldBe 0.0
                }
            }
        }

        context("payload") {
            test("a handler ignores fields it does not know") {
                Outbox().run {
                    val user = UUID.randomUUID()
                    publish(a, event(payload = SignedUpV2(user, invitedBy = UUID.randomUUID())))
                    val handler = Recording()

                    dispatcher(handler).dispatch()

                    handler.seen.single().payload<SignedUpV1>() shouldBe SignedUpV1(user)
                }
            }

            test("an old event without a new field is still handled") {
                Outbox().run {
                    val user = UUID.randomUUID()
                    publish(a, event(payload = SignedUpV1(user)))
                    val handler = Recording()

                    dispatcher(handler).dispatch()

                    handler.seen.single().payload<SignedUpV2>() shouldBe SignedUpV2(user)
                }
            }
        }
    })

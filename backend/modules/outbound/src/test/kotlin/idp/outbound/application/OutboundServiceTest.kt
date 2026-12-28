package idp.outbound.application

import idp.federation.application.ServiceProviderNotFound
import idp.outbound.ADMIN
import idp.outbound.Outbound
import idp.outbound.TOKEN
import idp.outbound.testing.FakeScimServer
import idp.outbound.testing.ScimAnswer
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.migration.TenantSchema
import idp.sharedkernel.testing.Plaintext
import idp.sharedkernel.testing.scan
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class OutboundServiceTest :
    FunSpec({
        test("an address is tried by the worker, and only a good answer lets the admin turn the sync on") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val sp = serviceProvider()

                    connect(sp, server, token = "wrong")
                    view(sp).run { listOf(url, enabled, checkedAt, problem) } shouldBe listOf(server.url, false, null, null)
                    server.calls.shouldBeEmpty()
                    run()
                    view(sp).problem shouldBe ProvisioningProblem.UNAUTHORIZED
                    shouldThrow<ConnectionNotChecked> { acting { service.enable(sp, ADMIN) } }

                    connect(sp, server)
                    run()
                    view(sp).run { (checkedAt != null) to problem } shouldBe (true to null)
                    acting { service.enable(sp, ADMIN) }
                    view(sp).enabled shouldBe true

                    audit.changes.map { it.action } shouldBe
                        listOf("provisioning.connected", "provisioning.connected", "provisioning.enabled")
                    audit.changes.first() shouldBe
                        AuditRecord(
                            ADMIN,
                            "provisioning.connected",
                            AuditTarget.serviceProvider(sp),
                            details = mapOf("host" to "127.0.0.1"),
                        )
                }
            }
        }

        test("a check of an address that is replaced meanwhile says nothing") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val sp = serviceProvider()
                    connect(sp, server)
                    val old = due().single()
                    connect(sp, server, token = "wrong")

                    take(old)

                    view(sp).checkedAt.shouldBeNull()
                    server.calls.shouldBeEmpty()
                }
            }
        }

        test("the admin has it checked again, and a sync that is on starts over with a good answer") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val sp = connected(server, user("ada@acme.test"))
                    server.answer = { ScimAnswer(401) }
                    acting { service.checkAgain(sp) }
                    run()
                    view(sp).run { listOf(enabled, checkedAt, problem) } shouldBe listOf(true, null, ProvisioningProblem.UNAUTHORIZED)

                    server.answer = { null }
                    acting { service.checkAgain(sp) }
                    due().map { it.type } shouldBe listOf(OutboundEvents.CHECK_DUE)
                    run()
                    view(sp).run { listOf(checkedAt != null, problem) } shouldBe listOf(true, null)
                }
            }
        }

        test("addresses and tokens nobody could use are refused, and so is a Service Provider that is not there") {
            Outbound().run {
                val sp = serviceProvider()

                fun refused(
                    url: String = "https://service.example.com",
                    token: String = TOKEN,
                    spId: UUID = sp,
                ) = shouldThrow<RuntimeException> { acting { service.connect(spId, url, token, ADMIN) } }::class

                refused(url = "ftp://service.example.com") shouldBe InvalidServiceAddress::class
                listOf("", "two words", "line\nbreak", "ключ", "a".repeat(4097)).forEach {
                    refused(token = it) shouldBe InvalidServiceToken::class
                }
                refused(spId = UUID.randomUUID()) shouldBe ServiceProviderNotFound::class
                refused(spId = product()) shouldBe ConnectedByProduct::class
                shouldThrow<ConnectionNotFound> { acting { service.enable(sp, ADMIN) } }
                acting { service.connection(sp) }.shouldBeNull()
            }
        }

        test("neither the token, the user nor the ID of an account can be read in the database, also where the ID is the address") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val id = "grace.hopper@acme.test"
                    server.add(id, id = "remote-$id")
                    val sp = connected(server, user(id, "Grace Hopper"))
                    view(sp).activeAccounts shouldBe 1

                    val stored =
                        database.scan(
                            listOf("token" to TOKEN, "address" to id, "name" to "Grace Hopper").map { Plaintext.text(it.first, it.second) },
                        )

                    stored.findings.shouldBeEmpty()
                    listOf("scim_connections", "scim_accounts").forEach {
                        stored.rows["${TenantSchema(tenant.tenantId).name}.$it"] shouldBe 1
                    }
                    view(sp).toString() shouldNotContain TOKEN
                }
            }
        }

        test("requests that meet publish one event, and a paused connection none") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val sp = connected(server)
                    due().shouldBeEmpty()
                    val callers = Executors.newFixedThreadPool(6)

                    try {
                        callers.invokeAll(List(12) { Callable { acting { service.request(sp) } } }).forEach { it.get() }
                    } finally {
                        callers.shutdownNow()
                    }

                    due() shouldHaveSize 1
                    acting { service.pause(sp, ADMIN) }
                    acting { service.request(sp) }
                    due() shouldHaveSize 1
                    run()
                    server.calls.count { it.path.startsWith("/Users") && "count=1" !in it.path } shouldBe 0
                }
            }
        }

        test("another address forgets the accounts and stops, and another token alone goes on") {
            FakeScimServer(token = "new").use { other ->
                FakeScimServer().use { server ->
                    Outbound().run {
                        val sp = connected(server, user("ada@acme.test"))
                        connect(sp, server)
                        run()
                        view(sp).run { listOf(enabled, activeAccounts) } shouldBe listOf(true, 1)

                        connect(sp, other, token = "new")
                        view(sp).run { listOf(enabled, activeAccounts, syncedAt) } shouldBe listOf(false, 0, null)
                        run()
                        acting { service.enable(sp, ADMIN) }
                        run()
                        other.accounts().keys shouldBe setOf("ada@acme.test")
                    }
                }
            }
        }

        test("a removed connection leaves the accounts in the service, and goes with its Service Provider") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val sp = connected(server, user("ada@acme.test"))
                    acting { service.remove(sp, ADMIN) }
                    acting { service.connection(sp) }.shouldBeNull()
                    server
                        .accounts()
                        .getValue("ada@acme.test")
                        .path("active")
                        .asBoolean() shouldBe true

                    val another = connected(server, user("bob@acme.test"))
                    acting { federation.removeServiceProvider(another, ADMIN) }
                    listOf("scim_connections", "scim_accounts").forEach {
                        sql.queryForObject("SELECT count(*) FROM ${table(it)}", Int::class.java) shouldBe 0
                    }
                    run()
                }
            }
        }

        test("a paused connection cannot be told to sync, and pausing or enabling twice is said once") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val sp = connected(server)
                    acting { service.enable(sp, ADMIN) }
                    repeat(2) { acting { service.pause(sp, ADMIN) } }
                    shouldThrow<ConnectionPaused> { acting { service.syncAgain(sp, ADMIN) } }
                    audit.changes.map { it.action } shouldBe
                        listOf("provisioning.connected", "provisioning.enabled", "provisioning.paused")
                }
            }
        }
    })

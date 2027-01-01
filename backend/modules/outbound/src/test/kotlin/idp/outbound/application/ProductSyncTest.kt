package idp.outbound.application

import idp.identity.application.DirectoryChange
import idp.outbound.ADMIN
import idp.outbound.Outbound
import idp.outbound.testing.FakeScimServer
import idp.outbound.testing.ScimAnswer
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.time.Duration
import java.util.UUID

private const val ADA = "ada@acme.test"
private const val BOB = "bob@acme.test"

private fun FakeScimServer.activeOnes(): Set<String> = accounts().filterValues { it.path("active").asBoolean() }.keys

/** One of our products, turned on for [users] without an address or a token. */
private fun Outbound.enabledProduct(
    server: FakeScimServer,
    vararg users: UUID,
): UUID {
    val sp = product()
    takesAccounts(sp, server)
    assign(sp, *users)
    acting { service.enable(sp, ADMIN) }
    run()
    return sp
}

class ProductSyncTest :
    FunSpec({
        test("a product is turned on with nothing to type, and its first turn tries it") {
            FakeScimServer(patches = false).use { server ->
                Outbound().run {
                    val ada = user(ADA, "Ada")
                    val sp = enabledProduct(server, ada)

                    server.calls.map { "${it.method} ${it.path.substringBefore('?')}" } shouldBe
                        listOf("GET /ServiceProviderConfig", "GET /Users", "POST /Users")
                    view(sp).run { listOf(enabled, working, problem, activeAccounts) } shouldBe listOf(true, false, null, 1)
                    view(sp).checkedAt.shouldNotBeNull()
                    audit.changes.map { it.action }.filter { it.startsWith("provisioning.") } shouldBe
                        listOf("provisioning.enabled", "provisioning.account_created")

                    rename(ada, "Countess")
                    changed()
                    server.count("PATCH") shouldBe 0
                    server.count("PUT") shouldBe 1
                }
            }
        }

        test("every turn takes the token of now, and none is kept") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val ada = user(ADA)
                    val sp = enabledProduct(server, ada)
                    takesAccounts(sp, server, token = "next")
                    server.accepts = { it == "next" }

                    rename(ada, "Ada")
                    changed()

                    view(sp).problem.shouldBeNull()
                    sql.queryForObject("SELECT token_ciphertext FROM ${table("scim_connections")}", ByteArray::class.java).shouldBeNull()
                }
            }
        }

        test("a product that does not answer is tried again, and starts once it does") {
            FakeScimServer().use { server ->
                Outbound().run {
                    server.answer = { ScimAnswer(404) }
                    val sp = enabledProduct(server, user(ADA))
                    view(sp).run { enabled to problem } shouldBe (true to ProvisioningProblem.NOT_FOUND)
                    server.count("POST") shouldBe 0

                    server.answer = { null }
                    clock.offset += Duration.ofMinutes(2)
                    run()

                    view(sp).problem.shouldBeNull()
                    server.activeOnes() shouldBe setOf(ADA)
                }
            }
        }

        test("a product that fails is told with its reason and start, until it works, is paused or is not served any more") {
            FakeScimServer().use { server ->
                Outbound().run {
                    fun failing() = acting { service.failingProducts() }.map { it.productId to it.problem }
                    val sp = enabledProduct(server, user(ADA))
                    val product = products.keys.single()
                    val expected = listOf(product to ProvisioningProblem.UNAUTHORIZED)
                    failing().shouldBeEmpty()

                    fun fail() {
                        server.answer = { ScimAnswer(401) }
                        acting { service.syncAgain(sp, ADMIN) }
                        run()
                    }
                    fail()
                    failing() shouldBe expected
                    acting { service.failingProducts() }.single().since shouldBe view(sp).problemSince

                    server.answer = { null }
                    clock.offset += Duration.ofMinutes(2)
                    run()
                    failing().shouldBeEmpty()

                    fail()
                    acting { service.pause(sp, ADMIN) }
                    failing().shouldBeEmpty()

                    acting { service.enable(sp, ADMIN) }
                    run()
                    failing() shouldBe expected
                    products.clear()
                    clock.offset += Duration.ofHours(1)
                    run()
                    failing().shouldBeEmpty()
                }
            }
        }

        test("a product that answers a few accounts with an error fails for the operators, and the admins see the accounts alone") {
            FakeScimServer().use { server ->
                Outbound().run {
                    fun failing() = acting { service.failingProducts() }
                    val sp = enabledProduct(server)
                    server.answer = { if (it.method == "POST") ScimAnswer(500) else null }
                    assign(sp, user(ADA), user(BOB))
                    changed()

                    val since = failing().single().run { since.also { problem shouldBe ProvisioningProblem.SERVER_ERROR } }
                    view(sp).run { problem to problemCount } shouldBe (null to 2)
                    clock.offset += Duration.ofHours(2)
                    run()
                    failing().single().since shouldBe since

                    server.answer = { if (it.method == "POST" && it.isOf(ADA)) ScimAnswer(500) else null }
                    clock.offset += Duration.ofHours(2)
                    take(due().single())
                    failing().shouldBeEmpty()

                    clock.offset += Duration.ofHours(2)
                    run()
                    (failing().single().since > since) shouldBe true
                    products.clear()
                    clock.offset += Duration.ofHours(2)
                    run()
                    failing().shouldBeEmpty()
                }
            }
        }

        test("a product that refuses an account is right to, and does not fail") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val sp = enabledProduct(server)
                    server.answer = { if (it.method == "POST") ScimAnswer(400) else null }
                    assign(sp, user(ADA))
                    changed()

                    view(sp).problemCount shouldBe 1
                    acting { service.failingProducts() }.shouldBeEmpty()
                }
            }
        }

        test("a service that a tenant connected itself is no product, however it fails") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val sp = connected(server, user(ADA))
                    server.answer = { ScimAnswer(401) }
                    acting { service.syncAgain(sp, ADMIN) }
                    run()

                    view(sp).problem shouldBe ProvisioningProblem.UNAUTHORIZED
                    acting { service.failingProducts() }.shouldBeEmpty()
                }
            }
        }

        test("whom the product brought itself it knows by the subject, also under an address they had before") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val ada = user(ADA)
                    val bob = user(BOB)
                    val sp = product()
                    takesAccounts(sp, server)
                    val subjects = acting { listOf(ada, bob).map { federation.admit(sp, it, ADMIN) } }
                    val known = server.add("former@acme.test", attributes = mapOf("externalId" to subjects.first()))
                    val sameName = server.add(BOB)

                    acting { service.enable(sp, ADMIN) }
                    run()

                    server.accounts().mapValues { it.value.path("id").asString() } shouldBe mapOf(ADA to known, BOB to sameName)
                    server.accounts().map { it.value.path("externalId").asString() }.toSet() shouldBe subjects.toSet()
                    provisioned() shouldBe listOf("linked", "linked")
                    view(sp).problemCount shouldBe 0
                }
            }
        }

        test("a user without an email has an account under the username, which follows each change of the logins") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val floor = nameless("00123")
                    val sp = enabledProduct(server, floor)

                    fun account() = server.accounts().values.single()
                    server.activeOnes() shouldBe setOf("00123")
                    account().has("emails") shouldBe false
                    account().path("externalId").asString() shouldBe acting { federation.subjectOf(sp, floor) }
                    view(sp).problemCount shouldBe 0

                    acting { identity.changeUsername(floor, "00124", ADMIN) }
                    changed()
                    server.activeOnes() shouldBe setOf("00124")

                    acting { directory.change(floor, DirectoryChange(login = ADA), ADMIN) }
                    changed()
                    server.activeOnes() shouldBe setOf(ADA)
                    account().path("emails").size() shouldBe 1

                    acting { directory.change(floor, DirectoryChange(login = "00124"), ADMIN) }
                    changed()
                    server.activeOnes() shouldBe setOf("00124")
                    account().has("emails") shouldBe false
                    server.count("POST") shouldBe 1

                    unassign(sp, floor)
                    changed()
                    server.activeOnes().shouldBeEmpty()

                    acting { identity.eraseUser(floor, ADMIN) }
                    changed()
                    server.accounts().size shouldBe 0
                }
            }
        }

        test("an account under the same username is taken over by the subject alone, as the number may be another person there") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val (ada, bob) = listOf("00123", "00456").map { nameless(it) }
                    val sp = product()
                    takesAccounts(sp, server)
                    val subject = acting { federation.admit(sp, ada, ADMIN) }
                    assign(sp, bob)
                    val known = server.add("former", attributes = mapOf("externalId" to subject))
                    val stranger = server.add("00456")

                    acting { service.enable(sp, ADMIN) }
                    run()

                    server.accounts().mapValues { it.value.path("id").asString() } shouldBe mapOf("00123" to known, "00456" to stranger)
                    server.accounts().getValue("00456").has("externalId") shouldBe false
                    view(sp).problems.map { it.userId to it.problem } shouldBe listOf(bob to ProvisioningProblem.CONFLICT)
                    view(sp).problem.shouldBeNull()
                    due().shouldBeEmpty()
                }
            }
        }

        test("another address of the product forgets the accounts and goes on there by itself") {
            FakeScimServer().use { old ->
                FakeScimServer().use { new ->
                    Outbound().run {
                        val ada = user(ADA)
                        val sp = enabledProduct(old, ada)
                        old.calls.clear()

                        takesAccounts(sp, new)
                        changed()

                        new.activeOnes() shouldBe setOf(ADA)
                        old.calls.shouldBeEmpty()
                        view(sp).run { listOf(enabled, activeAccounts, url) } shouldBe listOf(true, 1, new.url)
                    }
                }
            }
        }

        test("a product that takes no accounts any more is left alone, and hears of everything once it does again") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val ada = user(ADA)
                    val sp = enabledProduct(server, ada)
                    products.clear()
                    server.calls.clear()

                    unassign(sp, ada)
                    changed()

                    server.calls.shouldBeEmpty()
                    due().shouldBeEmpty()
                    view(sp).run { listOf(enabled, working, problem) } shouldBe listOf(true, false, null)

                    takesAccounts(sp, server)
                    changed()
                    server.activeOnes().shouldBeEmpty()
                }
            }
        }

        test("a stopped product is not called, and one that is not there cannot be turned on") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val sp = product(running = false)
                    takesAccounts(sp, server)

                    acting { service.enable(sp, ADMIN) }
                    run()

                    server.calls.shouldBeEmpty()
                    shouldThrow<ConnectionNotFound> { acting { service.enable(UUID.randomUUID(), ADMIN) } }
                }
            }
        }

        test("an admin pauses, sends again and removes it as any other, and tries no address") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val ada = user(ADA)
                    val sp = enabledProduct(server, ada)
                    shouldThrow<ConnectedByProduct> { acting { service.checkAgain(sp) } }

                    acting { service.syncAgain(sp, ADMIN) }
                    run()
                    server.count("PATCH") shouldBe 1

                    acting { service.pause(sp, ADMIN) }
                    unassign(sp, ada)
                    changed()
                    server.activeOnes() shouldBe setOf(ADA)

                    acting { service.remove(sp, ADMIN) }
                    acting { service.connection(sp) }.shouldBeNull()
                }
            }
        }
    })

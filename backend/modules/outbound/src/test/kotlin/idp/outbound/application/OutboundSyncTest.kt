package idp.outbound.application

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import idp.identity.application.DirectoryChange
import idp.outbound.ADMIN
import idp.outbound.Outbound
import idp.outbound.testing.FakeScimServer
import idp.outbound.testing.ScimAnswer
import idp.outbound.testing.ScimCall
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.security.UserRole
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldNotContain
import org.slf4j.LoggerFactory
import tools.jackson.databind.node.ObjectNode
import java.time.Duration

private const val ADA = "ada@acme.test"
private const val BOB = "bob@acme.test"

private fun FakeScimServer.activeOnes(): Set<String> = accounts().filterValues { it.path("active").asBoolean() }.keys

private fun FakeScimServer.nameOf(email: String): String = accounts().getValue(email).path("displayName").asString()

internal fun ScimCall.isOf(userName: String): Boolean = body?.path("userName")?.asString() == userName

class OutboundSyncTest :
    FunSpec({
        test("everybody with access gets an account, whoever comes later too, and it says who they are to this service alone") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val ada = user(ADA, "Ada Lovelace")
                    val bob = user(BOB)
                    user("eve@acme.test")
                    val sp = connected(server, ada)
                    server.accounts().keys shouldBe setOf(ADA)
                    server.nameOf(ADA) shouldBe "Ada Lovelace"
                    server
                        .accounts()
                        .getValue(ADA)
                        .path("externalId")
                        .asString() shouldBe acting { federation.subjectOf(sp, ada) }

                    val sales = acting { groups.create("Sales", null, ADMIN).also { groups.addMembers(it, listOf(bob), ADMIN) } }
                    acting { federation.assignGroups(sp, listOf(sales), ADMIN) }
                    changed()

                    server.activeOnes() shouldBe setOf(ADA, BOB)
                    provisioned() shouldBe listOf("created", "created")
                    view(sp).run { listOf(activeAccounts, problemCount, working) } shouldBe listOf(2, 0, false)
                    view(sp).syncedAt.shouldNotBeNull()
                }
            }
        }

        test("a new name or address reaches the same account, and nothing is sent when nothing changed") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val ada = user(ADA, "Ada")
                    connected(server, ada)
                    val id =
                        server
                            .accounts()
                            .getValue(ADA)
                            .path("id")
                            .asString()
                    server.calls.clear()
                    changed()
                    server.calls.shouldBeEmpty()

                    rename(ada, "Countess")
                    changed()

                    server.nameOf(ADA) shouldBe "Countess"
                    server
                        .accounts()
                        .getValue(ADA)
                        .path("id")
                        .asString() shouldBe id
                    server.calls.map { it.method } shouldBe listOf("PATCH")
                }
            }
        }

        test("a block and a lost access deactivate, the return activates the same account") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val ada = user(ADA)
                    val bob = user(BOB)
                    val sp = connected(server, ada, bob)
                    audit.changes.clear()
                    sql.update("UPDATE ${table("users")} SET status = 'ACTIVE', accepted = true")

                    acting { identity.block(ada, ADMIN) }
                    unassign(sp, bob)
                    changed()
                    server.activeOnes().shouldBeEmpty()
                    server.accounts().size shouldBe 2
                    view(sp).activeAccounts shouldBe 0

                    acting { identity.unblock(ada, ADMIN) }
                    assign(sp, bob)
                    changed()
                    server.activeOnes() shouldBe setOf(ADA, BOB)
                    server.count("POST") shouldBe 2
                    provisioned() shouldBe listOf("deactivated", "deactivated", "activated", "activated")
                }
            }
        }

        test("an erased user is deleted there too, and nothing of them is left here") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val ada = user(ADA)
                    val sp = connected(server, ada)

                    acting { identity.eraseUser(ada, ADMIN) }
                    changed()

                    server.accounts().size shouldBe 0
                    sql.queryForObject("SELECT count(*) FROM ${table("scim_accounts")}", Int::class.java) shouldBe 0
                    provisioned() shouldBe listOf("created", "deleted")
                    view(sp).problemCount shouldBe 0
                }
            }
        }

        test("a service that was down when somebody was erased hears of it later, for 30 days") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val ada = user(ADA)
                    val bob = user(BOB)
                    val sp = connected(server, ada, bob)
                    server.answer = { ScimAnswer(503) }
                    acting { identity.eraseUser(ada, ADMIN) }
                    changed()
                    view(sp).problem shouldBe ProvisioningProblem.SERVER_ERROR

                    server.answer = { null }
                    clock.offset += Duration.ofMinutes(2)
                    run()
                    server.accounts().keys shouldBe setOf(BOB)

                    server.answer = { ScimAnswer(503) }
                    acting { identity.eraseUser(bob, ADMIN) }
                    changed()
                    clock.offset += Duration.ofDays(31)
                    cleanUp()
                    sql.queryForObject("SELECT count(*) FROM ${table("scim_accounts")}", Int::class.java) shouldBe 0
                }
            }
        }

        test("a service that deletes nobody deactivates, once, and the admin sees it") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val ada = user(ADA)
                    val sp = connected(server, ada)
                    server.answer = { if (it.method == "DELETE") ScimAnswer(405) else null }

                    acting { identity.eraseUser(ada, ADMIN) }
                    changed()
                    changed()

                    server.activeOnes().shouldBeEmpty()
                    server.count("DELETE") shouldBe 1
                    view(sp).problems.single().run { userId to problem } shouldBe (ada to ProvisioningProblem.NOT_DELETED)
                    provisioned() shouldBe listOf("created", "deactivated")
                }
            }
        }

        test("an account that is there already is taken over, and leaves with the user") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val id = server.add("Ada@Acme.test", attributes = mapOf("title" to "Countess"))
                    val ada = user(ADA, "Ada Lovelace")

                    val sp = connected(server, ada)

                    val account = server.accounts().getValue(ADA)
                    listOf("id", "title", "displayName").map { account.path(it).asString() } shouldBe listOf(id, "Countess", "Ada Lovelace")
                    provisioned() shouldBe listOf("linked")
                    unassign(sp, ada)
                    changed()
                    server.activeOnes().shouldBeEmpty()
                }
            }
        }

        test("an account somebody deleted there comes back while it is wanted, and is let go when it is not") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val ada = user(ADA)
                    val bob = user(BOB)
                    val sp = connected(server, ada, bob)
                    server
                        .accounts()
                        .values
                        .map { it.path("id").asString() }
                        .forEach(server::remove)

                    rename(ada, "Ada")
                    unassign(sp, bob)
                    changed()

                    server.activeOnes() shouldBe setOf(ADA)
                    view(sp).run { listOf(activeAccounts, problemCount) } shouldBe listOf(1, 0)
                }
            }
        }

        test("a service without PATCH is written back whole") {
            FakeScimServer(patches = false).use { server ->
                Outbound().run {
                    val ada = user(ADA, "Ada")
                    val sp = connected(server, ada)
                    rename(ada, "Countess")
                    unassign(sp, ada)
                    changed()
                    server.activeOnes().shouldBeEmpty()
                    assign(sp, ada)
                    changed()
                    server.nameOf(ADA) shouldBe "Countess"
                    server.count("PATCH") shouldBe 0
                }
            }
        }

        test("a large service takes several turns, and those who leave go in the first") {
            FakeScimServer().use { server ->
                Outbound(turnSize = 3).run {
                    val ada = user(ADA)
                    val sp = connected(server, ada)
                    assign(sp, *Array(7) { user("user$it@acme.test") })
                    unassign(sp, ada)
                    server.calls.clear()

                    acting { service.requestAll() }
                    take(due().single())

                    server.calls shouldHaveSize 3
                    server.activeOnes() shouldHaveSize 2
                    (ADA in server.activeOnes()) shouldBe false
                    view(sp).working shouldBe true
                    run()
                    server.activeOnes() shouldHaveSize 7
                    view(sp).working shouldBe false
                }
            }
        }

        test("a slow service gives its place back in time") {
            FakeScimServer().use { server ->
                Outbound(turnTime = Duration.ofMinutes(1)).run {
                    val sp = connected(server)
                    assign(sp, *Array(5) { user("user$it@acme.test") })
                    server.answer = {
                        clock.offset += Duration.ofSeconds(40)
                        null
                    }
                    acting { service.requestAll() }

                    take(due().single())

                    server.count("POST") shouldBe 2
                    due() shouldHaveSize 1
                }
            }
        }

        test("a worker that stops ends its turn after one call and leaves the rest to another") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val sp = connected(server)
                    assign(sp, *Array(5) { user("user$it@acme.test") })
                    server.answer = {
                        sync.stopSoon()
                        null
                    }
                    acting { service.requestAll() }
                    take(due().single())

                    server.count("POST") shouldBe 1
                    due() shouldHaveSize 1
                }
            }
        }

        test("a service that is down is left alone longer each time, and goes on by itself once it is back") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val ada = user(ADA)
                    val sp = connected(server, ada)
                    server.answer = { ScimAnswer(503) }
                    rename(ada, "Ada")
                    changed()
                    server.calls.clear()

                    val waits =
                        List(3) {
                            val next = due().single()
                            val wait = Duration.between(clock.instant(), next.at.toInstant()).plusSeconds(5).toMinutes()
                            clock.offset += Duration.ofMinutes(wait).plusSeconds(5)
                            run()
                            wait
                        }
                    waits shouldBe listOf<Long>(1, 2, 4)
                    server.calls shouldHaveSize 3
                    view(sp).run { listOf(problem, working) } shouldBe listOf(ProvisioningProblem.SERVER_ERROR, true)

                    server.answer = { null }
                    clock.offset += Duration.ofMinutes(10)
                    run()
                    server.nameOf(ADA) shouldBe "Ada"
                    view(sp).run { listOf(problem, problemSince, problemCount, working) } shouldBe listOf(null, null, 0, false)
                }
            }
        }

        test("a service with a problem and nobody to send is asked whether it works again") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val ada = user(ADA)
                    val sp = connected(server)
                    server.answer = { ScimAnswer(401) }
                    assign(sp, ada)
                    changed()
                    unassign(sp, ada)
                    changed()
                    clock.offset += Duration.ofMinutes(2)
                    run()
                    view(sp).problem shouldBe ProvisioningProblem.UNAUTHORIZED

                    server.answer = { null }
                    clock.offset += Duration.ofHours(1)
                    run()
                    view(sp).run { listOf(problem, working) } shouldBe listOf(null, false)
                }
            }
        }

        test("a service that asks to wait is not asked before") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val ada = user(ADA)
                    connected(server, ada)
                    server.answer = { ScimAnswer(429, headers = mapOf("Retry-After" to "600")) }
                    rename(ada, "Ada")
                    changed()

                    Duration.between(clock.instant(), due().single().at.toInstant()) shouldBeGreaterThan Duration.ofMinutes(9)
                }
            }
        }

        test("one account the service refuses holds up nobody, and is tried again when the user changes or at night") {
            FakeScimServer().use { server ->
                Outbound().run {
                    server.answer = { if (it.method == "POST" && it.isOf(ADA)) ScimAnswer(400, "remote-detail") else null }
                    val ada = user(ADA)
                    val sp = connected(server, ada, user(BOB))

                    fun tries() = server.calls.count { it.isOf(ADA) }

                    server.activeOnes() shouldBe setOf(BOB)
                    view(sp).run { problems.map { it.userId to it.problem } to problem } shouldBe
                        (listOf(ada to ProvisioningProblem.REFUSED) to null)
                    changed()
                    tries() shouldBe 1
                    rename(ada, "Ada")
                    changed()
                    tries() shouldBe 2
                    acting { service.requestNightly() }
                    run()
                    tries() shouldBe 3

                    server.answer = { null }
                    rename(ada, "Ada Lovelace")
                    changed()
                    server.activeOnes() shouldBe setOf(ADA, BOB)
                    view(sp).problemCount shouldBe 0
                }
            }
        }

        test("one account the service stumbles over is retried later, and others do not wait for it") {
            FakeScimServer().use { server ->
                Outbound().run {
                    server.answer = { if (it.isOf(ADA)) ScimAnswer(500) else null }
                    val sp = connected(server, user(ADA), user(BOB))
                    view(sp).run { listOf(problem, problems.single().problem) } shouldBe listOf(null, ProvisioningProblem.SERVER_ERROR)
                    due() shouldHaveSize 1

                    assign(sp, user("eve@acme.test"))
                    changed()
                    server.activeOnes() shouldBe setOf(BOB, "eve@acme.test")

                    server.answer = { null }
                    clock.offset += Duration.ofHours(1)
                    run()
                    server.activeOnes() shouldHaveSize 3
                    due().shouldBeEmpty()
                }
            }
        }

        test("users without an email are named and not sent, do not count against the service, and follow once they have one") {
            FakeScimServer().use { server ->
                Outbound(turnSize = 5).run {
                    val nameless = List(12) { number -> acting { identity.invite(null, UserRole.USER, ADMIN, username = "user$number") } }
                    val sp = connected(server, *nameless.toTypedArray(), user(BOB))

                    server.activeOnes() shouldBe setOf(BOB)
                    server.count("POST") shouldBe 1
                    view(sp).run { problemCount to problem } shouldBe (12 to null)
                    view(sp).problems.map { it.problem }.toSet() shouldBe setOf(ProvisioningProblem.NO_EMAIL)
                    due().shouldBeEmpty()

                    val first = nameless.first()
                    acting {
                        identity.acceptInvitation(links.issueActivations(setOf(first), ADMIN).single().token, ADMIN)
                        identity.requestEmailChange(first, ADA, Actor.User(first))
                        identity.confirmEmailChange(checkNotNull(identity.issueEmailChange(first, Actor.System)))
                    }
                    changed()

                    server.activeOnes() shouldBe setOf(ADA, BOB)
                    view(sp).problemCount shouldBe 11
                }
            }
        }

        test("users without an email come after the accounts the service refused, so they do not crowd them out") {
            FakeScimServer().use { server ->
                Outbound().run {
                    server.answer = { if (it.method == "POST") ScimAnswer(400) else null }
                    val nameless = List(9) { number -> acting { identity.invite(null, UserRole.USER, ADMIN, username = "user$number") } }

                    val sp = connected(server, *nameless.toTypedArray(), user(ADA))

                    view(sp).problems.map { it.problem } shouldBe
                        listOf(ProvisioningProblem.REFUSED) + List(9) { ProvisioningProblem.NO_EMAIL }
                }
            }
        }

        test("a user without an email does not hide the problem of a service, which is asked instead") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val ada = user(ADA)
                    val sp = connected(server)
                    server.answer = { ScimAnswer(401) }
                    assign(sp, ada)
                    changed()
                    unassign(sp, ada)
                    assign(sp, acting { identity.invite(null, UserRole.USER, ADMIN, username = "ada") })
                    clock.offset += Duration.ofMinutes(2)
                    run()
                    view(sp).problem shouldBe ProvisioningProblem.UNAUTHORIZED

                    server.answer = { null }
                    clock.offset += Duration.ofHours(1)
                    run()
                    view(sp).run { listOf(problem, working) } shouldBe listOf(null, false)
                    server.activeOnes().shouldBeEmpty()
                }
            }
        }

        test("a service that refuses everybody is not asked about everybody") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val users = Array(15) { user("user$it@acme.test") }
                    val sp = connected(server)
                    server.answer = { if (it.method == "POST") ScimAnswer(403) else null }
                    assign(sp, *users)
                    changed()

                    server.count("POST") shouldBe 10
                    view(sp).problem shouldBe ProvisioningProblem.REFUSED
                }
            }
        }

        test("an account that is there and cannot be found is a conflict of that one") {
            FakeScimServer().use { server ->
                Outbound().run {
                    server.answer = { if (it.method == "POST" && it.isOf(ADA)) ScimAnswer(409) else null }
                    val sp = connected(server, user(ADA), user(BOB))
                    view(sp).problems.single().problem shouldBe ProvisioningProblem.CONFLICT
                    server.activeOnes() shouldBe setOf(BOB)
                }
            }
        }

        test("whoever gets the address of another user never gets their account") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val ada = user(ADA, "Ada")
                    val sp = connected(server, ada)
                    val id =
                        server
                            .accounts()
                            .getValue(ADA)
                            .path("id")
                            .asString()
                    server.answer = { if (it.method == "PATCH") ScimAnswer(400) else null }
                    acting { directory.change(ada, DirectoryChange(email = "countess@acme.test"), ADMIN) }
                    assign(sp, user(ADA, "Another Ada"))
                    changed()

                    view(sp).problems.map { it.problem } shouldContainExactlyInAnyOrder
                        listOf(ProvisioningProblem.REFUSED, ProvisioningProblem.CONFLICT)
                    server.nameOf(ADA) shouldBe "Ada"

                    server.answer = { null }
                    acting { service.requestNightly() }
                    run()
                    server.nameOf(ADA) shouldBe "Another Ada"
                    server
                        .accounts()
                        .getValue("countess@acme.test")
                        .path("id")
                        .asString() shouldBe id
                    view(sp).problemCount shouldBe 0
                }
            }
        }

        test("a change while a turn is at work is found by the next one") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val ada = user(ADA)
                    val sp = connected(server)
                    server.answer = { call ->
                        if (call.method == "POST") {
                            unassign(sp, ada)
                            acting { service.request(sp) }
                        }
                        null
                    }
                    assign(sp, ada)
                    changed()

                    server.accounts().size shouldBe 1
                    server.activeOnes().shouldBeEmpty()
                }
            }
        }

        test("a worker that dies after the call finds the account again") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val sp = connected(server, user(ADA))
                    sql.update("DELETE FROM ${table("scim_accounts")}")
                    val id =
                        server
                            .accounts()
                            .getValue(ADA)
                            .path("id")
                            .asString()

                    changed()

                    server
                        .accounts()
                        .getValue(ADA)
                        .path("id")
                        .asString() shouldBe id
                    view(sp).activeAccounts shouldBe 1
                }
            }
        }

        test("an event that comes twice, late or after a pause does nothing") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val sp = connected(server)
                    assign(sp, user(ADA))
                    acting { service.requestAll() }
                    val event = due().single()
                    take(event)
                    server.calls.clear()
                    deliver(event)
                    server.calls.shouldBeEmpty()

                    assign(sp, user(BOB))
                    acting { service.requestAll() }
                    val late = due().single()
                    acting { service.pause(sp, ADMIN) }
                    take(late)
                    server.calls.shouldBeEmpty()

                    acting { service.enable(sp, ADMIN) }
                    run()
                    server.activeOnes() shouldBe setOf(ADA, BOB)
                }
            }
        }

        test("a pause ends a turn under way") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val sp = connected(server)
                    assign(sp, *Array(5) { user("user$it@acme.test") })
                    server.answer = { call ->
                        if (call.method == "POST") acting { service.pause(sp, ADMIN) }
                        null
                    }
                    changed()

                    server.count("POST") shouldBe 1
                    due().shouldBeEmpty()
                    view(sp).activeAccounts shouldBe 1
                }
            }
        }

        test("a tenant that is not served and a stopped Service Provider are skipped until somebody asks again") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val sp = connected(server)
                    assign(sp, user(ADA))
                    acting { service.requestAll() }
                    val event = due().single()
                    acting { sync.skip(sp, event.version) }
                    take(event)
                    server.accounts().size shouldBe 0
                    due().shouldBeEmpty()

                    sql.update("UPDATE ${table("service_providers")} SET enabled = false")
                    changed()
                    server.accounts().size shouldBe 0
                    sql.update("UPDATE ${table("service_providers")} SET enabled = true")
                    changed()
                    server.accounts().size shouldBe 1
                }
            }
        }

        test("syncing again sends every account, and an address changed in the middle keeps nothing of the old service") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val sp = connected(server, user(ADA, "Ada"))
                    (server.accounts().getValue(ADA) as ObjectNode).put("displayName", "Mallory")
                    changed()
                    server.nameOf(ADA) shouldBe "Mallory"
                    acting { service.syncAgain(sp, ADMIN) }
                    run()
                    server.nameOf(ADA) shouldBe "Ada"

                    FakeScimServer().use { other ->
                        assign(sp, user(BOB))
                        server.answer = { call ->
                            if (call.method == "POST") connect(sp, other)
                            null
                        }
                        changed()
                        view(sp).run { listOf(url, enabled, activeAccounts) } shouldBe listOf(other.url, false, 0)
                    }
                }
            }
        }

        test("the subject of a user tells two services nothing in common") {
            FakeScimServer().use { one ->
                FakeScimServer().use { two ->
                    Outbound().run {
                        val ada = user(ADA)
                        connected(one, ada)
                        connected(two, ada)
                        val subjects =
                            listOf(one, two).map {
                                it
                                    .accounts()
                                    .getValue(ADA)
                                    .path("externalId")
                                    .asString()
                            }
                        subjects[0] shouldNotBe subjects[1]
                        (ada.toString() in subjects) shouldBe false
                    }
                }
            }
        }

        test("the logs name no address, no token and nothing the service said") {
            val lines = ListAppender<ILoggingEvent>().apply { start() }
            val root = LoggerFactory.getLogger("idp") as Logger
            root.addAppender(lines)
            try {
                FakeScimServer().use { server ->
                    Outbound().run {
                        server.answer =
                            { if (it.method == "POST") ScimAnswer(400, """{"detail":"remote-detail of ada@acme.test"}""") else null }
                        connected(server, user(ADA))
                        server.answer = { ScimAnswer(401, "remote-detail") }
                        rename(acting { identity.findByLogin(ADA) }!!.id, "Ada")
                        changed()
                    }
                }
            } finally {
                root.detachAppender(lines)
            }
            lines.list.size shouldBeGreaterThan 0
            lines.list.forEach { event ->
                listOf(ADA, "service-token", "remote-detail").forEach { event.formattedMessage shouldNotContain it }
                event.throwableProxy.shouldBeNull()
            }
        }

        test("two people who come and go at once end as the IdP wants them") {
            FakeScimServer().use { server ->
                Outbound().run {
                    val sp = connected(server, user(ADA))
                    val bob = user(BOB)
                    unassign(sp, acting { identity.findByLogin(ADA) }!!.id)
                    assign(sp, bob)
                    changed()
                    server.accounts().keys shouldContainExactlyInAnyOrder setOf(ADA, BOB)
                    server.activeOnes() shouldBe setOf(BOB)
                }
            }
        }
    })

package idp.outbound.adapters.http

import idp.outbound.application.Egress
import idp.outbound.application.ProvisioningProblem
import idp.outbound.testing.FakeScimServer
import idp.outbound.testing.ScimAnswer
import idp.sharedkernel.domain.ServiceUrl
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.datatest.withData
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import java.time.Duration

private class Failing(
    val answer: ScimAnswer,
    val problem: ProvisioningProblem,
    val stops: Boolean,
    val retryAfter: Duration? = null,
)

class ScimClientTest :
    FunSpec({
        val http = GuardedHttp(Egress(proxy = null, allowLocal = true, deployed = false))
        val client = ScimClient(http)
        val ada = ScimUser("subject-1", "ada@acme.test", "ada@acme.test", "Ada King Lovelace")
        afterSpec { http.close() }

        fun FakeScimServer.service(
            token: String = "service-token",
            patches: Boolean = true,
        ) = ScimService(checkNotNull(ServiceUrl.parse(url, local = true)), token, patches)

        test("an account carries what the IdP gives and nothing more") {
            FakeScimServer().use { server ->
                val id = client.create(server.service(), ada).shouldNotBeNull()

                val account = server.accounts().getValue("ada@acme.test")
                account.path("id").asString() shouldBe id
                account.propertyNames().toList() shouldContainExactlyInAnyOrder
                    listOf("schemas", "externalId", "userName", "displayName", "name", "emails", "active", "id")
                account.path("externalId").asString() shouldBe "subject-1"
                account.path("displayName").asString() shouldBe "Ada King Lovelace"
                account.path("name").toString() shouldBe
                    """{"formatted":"Ada King Lovelace","givenName":"Ada King","familyName":"Lovelace"}"""
                account.path("emails").toString() shouldBe """[{"value":"ada@acme.test","type":"work","primary":true}]"""
                account.path("active").asBoolean() shouldBe true
                server.calls.single().token shouldBe "service-token"
            }
        }

        test("one word is both names, and without a name the address stands in") {
            FakeScimServer().use { server ->
                client.create(server.service(), ScimUser("1", "a@acme.test", "a@acme.test", "Ada"))
                client.create(server.service(), ScimUser("2", "b@acme.test", "b@acme.test", name = null))

                val names = server.accounts().mapValues { (_, account) -> account.path("name").path("familyName").asString() }
                names shouldBe mapOf("a@acme.test" to "Ada", "b@acme.test" to "b@acme.test")
            }
        }

        test("an account of the same name is found in any case, with quotes in it, and only when it is one") {
            FakeScimServer().use { server ->
                val service = server.service()
                val id = server.add("Ada@Acme.test")
                val odd = server.add("""o"dd\one@acme.test""")

                client.create(service, ada).shouldBeNull()
                client.find(service, "ada@acme.test") shouldBe id
                client.find(service, """o"dd\one@acme.test""") shouldBe odd
                client.find(service, "nobody@acme.test").shouldBeNull()
                server.add("ada@acme.test")
                client.find(service, "ada@acme.test").shouldBeNull()
            }
        }

        test("a service that ignores the filter does not hand out a stranger") {
            FakeScimServer().use { server ->
                server.answer = { ScimAnswer(200, """{"totalResults":1,"Resources":[{"id":"7","userName":"eve@acme.test"}]}""") }
                client.find(server.service(), "ada@acme.test").shouldBeNull()
            }
        }

        listOf(true, false).forEach { patches ->
            test("changes, deactivates and deletes an account, ${if (patches) "by PATCH" else "by GET and PUT"}") {
                FakeScimServer(patches = patches).use { server ->
                    val service = server.service(patches = patches)
                    val id = server.add("old@acme.test", attributes = mapOf("title" to "Countess", "EXTERNALID" to "stale"))

                    client.check(service) shouldBe patches
                    client.update(service, id, ada) shouldBe true
                    val changed = server.accounts().getValue("ada@acme.test")
                    changed.path("title").asString() shouldBe "Countess"
                    changed.path("externalId").asString() shouldBe "subject-1"
                    if (!patches) changed.has("EXTERNALID") shouldBe false

                    client.deactivate(service, id) shouldBe true
                    server.accounts().getValue("ada@acme.test").let {
                        it.path("active").asBoolean() shouldBe false
                        it.path("title").asString() shouldBe "Countess"
                    }

                    client.delete(service, id) shouldBe true
                    server.accounts().size shouldBe 0
                    server.calls.map { it.method }.distinct() shouldContainExactly
                        if (patches) listOf("GET", "PATCH", "DELETE") else listOf("GET", "PUT", "DELETE")
                }
            }

            test("without an email an account has none, and loses the one it had, ${if (patches) "by PATCH" else "by GET and PUT"}") {
                FakeScimServer(patches = patches).use { server ->
                    val service = server.service(patches = patches)
                    val nameless = ScimUser("subject-1", "00123", email = null, name = null)
                    val id = client.create(service, nameless).shouldNotBeNull()

                    fun account() = server.accounts().values.single()
                    account().run { listOf(path("userName").asString(), path("displayName").asString()) } shouldBe listOf("00123", "00123")
                    account().has("emails") shouldBe false

                    client.update(service, id, ada) shouldBe true
                    account().has("emails") shouldBe true
                    repeat(2) { client.update(service, id, nameless) shouldBe true }
                    account().has("emails") shouldBe false
                    account().path("userName").asString() shouldBe "00123"
                }
            }

            test("an account that is gone is no failure, ${if (patches) "by PATCH" else "by GET and PUT"}") {
                FakeScimServer(patches = patches).use { server ->
                    val service = server.service(patches = patches)
                    client.update(service, "gone", ada) shouldBe false
                    client.deactivate(service, "gone") shouldBe false
                    client.delete(service, "gone") shouldBe true
                }
            }
        }

        test("an ID of the service stays one segment of the path") {
            FakeScimServer().use { server ->
                val id = server.add("ada@acme.test", id = "../Groups/1?x=a b")
                client.deactivate(server.service(), id) shouldBe true
                server.calls.single().path shouldBe "/Users/%2E%2E%2FGroups%2F1%3Fx%3Da%20b"
            }
        }

        test("a service that cannot delete says so") {
            FakeScimServer().use { server ->
                server.answer = { ScimAnswer(405) }
                client.delete(server.service(), "1") shouldBe false
            }
        }

        context("a call that fails") {
            withData(
                nameFn = { "${it.answer.status} ${it.answer.headers} is ${it.problem}" },
                Failing(ScimAnswer(400), ProvisioningProblem.REFUSED, stops = false),
                Failing(ScimAnswer(401), ProvisioningProblem.UNAUTHORIZED, stops = true),
                Failing(ScimAnswer(403), ProvisioningProblem.REFUSED, stops = false),
                Failing(ScimAnswer(404), ProvisioningProblem.NOT_FOUND, stops = true),
                Failing(ScimAnswer(500, "secret of the service"), ProvisioningProblem.SERVER_ERROR, stops = false),
                Failing(ScimAnswer(503), ProvisioningProblem.SERVER_ERROR, stops = true),
                Failing(ScimAnswer(301, headers = mapOf("Location" to "/x")), ProvisioningProblem.NOT_SCIM, stops = true),
                Failing(ScimAnswer(201, "<html>"), ProvisioningProblem.NOT_SCIM, stops = true),
                Failing(ScimAnswer(201, "{}"), ProvisioningProblem.NOT_SCIM, stops = true),
                Failing(ScimAnswer(429), ProvisioningProblem.THROTTLED, stops = true),
                Failing(
                    ScimAnswer(429, headers = mapOf("Retry-After" to "120")),
                    ProvisioningProblem.THROTTLED,
                    stops = true,
                    retryAfter = Duration.ofMinutes(2),
                ),
                Failing(ScimAnswer(429, headers = mapOf("Retry-After" to "-5")), ProvisioningProblem.THROTTLED, stops = true),
            ) { case ->
                FakeScimServer().use { server ->
                    server.answer = { case.answer }
                    val failure = shouldThrow<ServiceFailure> { client.create(server.service(), ada) }
                    failure.problem shouldBe case.problem
                    failure.stops shouldBe case.stops
                    failure.retryAfter shouldBe case.retryAfter
                    failure.stackTraceToString().let {
                        it shouldNotContain "secret"
                        it shouldNotContain "ada@"
                        it shouldNotContain "service-token"
                    }
                }
            }
        }

        context("the check") {
            test("needs a token the service takes, even when its configuration is public") {
                FakeScimServer().use { server ->
                    server.answer = { if (it.path == "/ServiceProviderConfig") ScimAnswer(200, "{}") else null }
                    client.check(server.service()) shouldBe true
                    shouldThrow<ServiceFailure> { client.check(server.service(token = "wrong")) }.problem shouldBe
                        ProvisioningProblem.UNAUTHORIZED
                }
            }

            test("does without a configuration, and not without a list of users") {
                FakeScimServer().use { server ->
                    server.answer = { if (it.path == "/ServiceProviderConfig") ScimAnswer(404) else null }
                    client.check(server.service()) shouldBe true
                    server.answer = { ScimAnswer(404) }
                    shouldThrow<ServiceFailure> { client.check(server.service()) }.problem shouldBe ProvisioningProblem.NOT_FOUND
                    server.answer = { ScimAnswer(200, """{"hello":"world"}""") }
                    shouldThrow<ServiceFailure> { client.check(server.service()) }.problem shouldBe ProvisioningProblem.NOT_SCIM
                }
            }
        }
    })

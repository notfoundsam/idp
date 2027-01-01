package idp.app.admin

import idp.app.login.Browser
import idp.app.login.LoginEnvironment
import idp.app.login.TestTenant
import idp.app.login.text
import idp.federation.TestSp
import idp.federation.application.FederationService
import idp.identity.application.AccessLinkService
import idp.identity.application.DirectoryTokenService
import idp.identity.application.GroupService
import idp.outbound.application.OutboundService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.tenant.Plan
import idp.sharedkernel.testing.OpenApiContract
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import tools.jackson.databind.JsonNode
import java.io.File
import java.util.UUID

private const val OVERVIEW = "/api/admin/overview"

/** `globex` stays as a new organisation is, and the tests fill `acme`. */
class AdminOverviewApiTest :
    FunSpec({
        val environment = LoginEnvironment()
        val application = environment.start()
        val acme = environment.acme
        val globex = environment.globex
        val federation = application.getBean(FederationService::class.java)
        listOf(acme, globex).forEach { tenant -> tenant.acting { federation.createIdentity(tenant.host) } }

        afterSpec { application.close() }

        fun admin(
            name: String,
            tenant: TestTenant = acme,
        ) = environment.signedIn(application, "$name@${tenant.host}", tenant).browser

        fun member(
            name: String,
            status: String = "ACTIVE",
        ): UUID = with(environment) { application.user("$name@${acme.host}", password = null, status = status, role = UserRole.USER) }

        fun service(name: String): UUID =
            acme.acting {
                val metadata = TestSp("https://${UUID.randomUUID()}.example/saml").metadata().toByteArray()
                federation.registerServiceProvider(name, metadata, Actor.System)
            }

        fun Browser.overview(): JsonNode {
            val reply = get(OVERVIEW)
            reply.status shouldBe 200
            val contract = OpenApiContract(File("../../contracts/openapi/admin.yaml"))
            contract.shouldMatch(reply.json(), contract.schema("Overview"))
            return reply.json()
        }

        test("a new organisation has its admin and nothing that needs them") {
            val overview = admin("first", globex).overview()

            overview.get("users").run { listOf("INVITED", "ACTIVE", "BLOCKED").map { get(it).asLong() } } shouldBe listOf(0L, 1L, 0L)
            overview.get("activeAdmins").asInt() shouldBe 1
            listOf("awaitingLink", "groups", "serviceProviders").map { overview.get(it).asInt() } shouldBe listOf(0, 0, 0)
            overview.get("accessGiven").asBoolean() shouldBe false
            overview.get("rotationStarted").asBoolean() shouldBe false
            listOf("expiringTokens", "failingServices").map { overview.get(it).size() } shouldBe listOf(0, 0)
        }

        test("counts what the organisation has, and a group opens a service as an assignment does") {
            val browser = admin("counter")
            val before = browser.overview()
            member("counted-active")
            member("counted-invited", "INVITED")
            member("counted-blocked", "BLOCKED")
            val group = acme.acting { application.getBean(GroupService::class.java).create("Counted", null, Actor.System) }
            val sp = service("Counted wiki")
            browser.overview().get("accessGiven").asBoolean() shouldBe false
            acme.acting { federation.assignGroups(sp, listOf(group), Actor.System) }

            val after = browser.overview()

            listOf("INVITED", "ACTIVE", "BLOCKED").forEach {
                after.get("users").get(it).asLong() shouldBe before.get("users").get(it).asLong() + 1
            }
            after.get("activeAdmins").asInt() shouldBe before.get("activeAdmins").asInt()
            after.get("groups").asInt() shouldBe before.get("groups").asInt() + 1
            after.get("serviceProviders").asInt() shouldBe before.get("serviceProviders").asInt() + 1
            after.get("accessGiven").asBoolean() shouldBe true
        }

        test("counts who waits for a link of an admin until they hold one that works, on either plan") {
            val browser = admin("linker")
            val waiting =
                List(
                    2,
                ) { with(environment) { application.user(email = null, password = null, status = "INVITED", username = "waiting-$it") } }
            member("mailed", "INVITED")

            fun awaiting() = browser.overview().get("awaitingLink").asInt()

            awaiting() shouldBe 2
            acme.acting { application.getBean(AccessLinkService::class.java).issueActivations(setOf(waiting.first()), Actor.System) }
            awaiting() shouldBe 1
            environment.sql.update("UPDATE ${acme.table("invitations")} SET expires_at = now() - interval '1 day'")
            environment.entitle(acme, Plan.FREE)
            awaiting() shouldBe 2
            environment.entitle(acme, Plan.HUB)
        }

        test("names a token that ends soon, a service that fails and a rotation left open") {
            val browser = admin("warned")
            val tokens = application.getBean(DirectoryTokenService::class.java)
            val soon = acme.acting { tokens.create("Okta", 30, Actor.System) }.token.id
            acme.acting { tokens.create("Entra", 30, Actor.System) }
            environment.sql.update("UPDATE ${acme.table("directory_tokens")} SET expires_at = now() + interval '3 days' WHERE id = ?", soon)
            val sp = service("Failing wiki")
            acme.acting { application.getBean(OutboundService::class.java).connect(sp, "https://scim.example/v2", "token", Actor.System) }
            environment.sql.update(
                "UPDATE ${acme.table("scim_connections")} SET enabled = true, erring_since = now() WHERE sp_id = ?",
                sp,
            )
            acme.acting { federation.startKeyRotation(Actor.System) }

            val overview = browser.overview()

            overview.get("expiringTokens").values().map { it.text("name") } shouldContainExactly listOf("Okta")
            overview.get("failingServices").values().map { it.text("name") } shouldContainExactly listOf("Failing wiki")
            overview.get("rotationStarted").asBoolean() shouldBe true
        }

        test("shows the last five changes by name and leaves the routine to the audit log") {
            val browser = admin("reader")
            val user = member("changed")
            browser.get("/api/admin/users").status shouldBe 200
            browser.put("/api/admin/users/$user/role", roleBody(UserRole.TENANT_ADMIN)).status shouldBe 204

            val overview = browser.overview()
            val events = overview.get("events").values().toList()

            events.size shouldBe 5
            events.first().run {
                text("action") shouldBe "user.role_changed"
                text("actorName") shouldBe "reader@${acme.host}"
            }
            overview.get("names").text("$user") shouldBe "changed@${acme.host}"
            events.map { it.text("action") }.run {
                this shouldNotContain "users.listed"
                this shouldNotContain "login.succeeded"
            }
        }

        test("is refused to a user, to an admin of another tenant and without a session") {
            val user = environment.signedIn(application, "onlooker@${acme.host}", acme, UserRole.USER).browser
            val foreign = Browser(application, acme.host).apply { cookies.putAll(admin("foreign", globex).cookies) }

            user.get(OVERVIEW).status shouldBe 403
            foreign.get(OVERVIEW).status shouldBe 401
            Browser(application).get(OVERVIEW).status shouldBe 401
        }
    })

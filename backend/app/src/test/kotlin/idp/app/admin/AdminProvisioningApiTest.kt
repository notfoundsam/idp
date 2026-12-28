package idp.app.admin

import idp.app.login.ACME
import idp.app.login.Browser
import idp.app.login.GLOBEX
import idp.app.login.LoginEnvironment
import idp.app.login.text
import idp.app.product.Products
import idp.federation.TestSp
import idp.federation.application.FederationService
import idp.outbound.application.OutboundEvents
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.tenant.Plan
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import tools.jackson.databind.JsonNode
import java.util.UUID

private const val SERVICE = "https://service.example/scim/v2"
private const val TOKEN = "a-secret-of-the-service"

private fun path(
    sp: Any,
    action: String = "",
) = "/api/admin/service-providers/$sp/provisioning$action"

private fun body(
    url: String = SERVICE,
    token: String = TOKEN,
) = """{"url":"$url","token":"$token"}"""

private val PAID = listOf("/check", "/activation", "/sync")
private val FREE = listOf("/pause")

class AdminProvisioningApiTest :
    FunSpec({
        val environment = LoginEnvironment()
        val application = environment.start("--idp.tenants.cache-ttl=0s")
        val acme = environment.acme
        val federation = application.getBean(FederationService::class.java)
        val products = Products(environment, application)

        afterSpec { application.close() }

        fun admin(name: String) = environment.signedIn(application, "$name@acme.test")

        fun service(): UUID =
            acme.acting {
                val metadata = TestSp("https://scim-${UUID.randomUUID()}.example/saml").metadata().toByteArray()
                federation.registerServiceProvider("Wiki", metadata, Actor.System)
            }

        fun Browser.read(sp: UUID): JsonNode = get(path(sp)).also { it.status shouldBe 200 }.json()

        /** What `worker` finds when the service answers to its token. */
        fun answered(sp: UUID) =
            environment.sql.update("UPDATE ${acme.table("scim_connections")} SET checked_at = now() WHERE sp_id = ?", sp)

        fun events(sp: UUID): List<String?> =
            environment.sql.queryForList(
                "SELECT event_type FROM platform.outbox WHERE aggregate_id = ? AND event_type LIKE 'outbound.%' ORDER BY available_at",
                String::class.java,
                sp,
            )

        test(
            "an admin connects a service, turns the sync on once it answered, pauses and removes it, and each step is theirs in the journal",
        ) {
            val (browser, admin) = admin("connecting")
            val (_, member) = environment.signedIn(application, "synced@acme.test", role = UserRole.USER)
            val sp = service()
            acme.acting { federation.assign(sp, listOf(member), Actor.System) }

            browser.read(sp).run {
                listOf(text("address"), get("connection").isNull, get("people").asInt()) shouldBe listOf("ADMIN", true, 1)
            }
            browser.put(path(sp), body()).status shouldBe 204
            browser.read(sp).get("connection").run {
                text("url") shouldBe SERVICE
                listOf("enabled", "working").map { get(it).asBoolean() } shouldBe listOf(false, false)
                listOf("checkedAt", "problem").map { get(it).isNull } shouldBe listOf(true, true)
            }
            browser.post(path(sp, "/activation")).status shouldBe 409
            answered(sp)
            browser.post(path(sp, "/activation")).status shouldBe 204
            browser.read(sp).get("connection").run { listOf("enabled", "working").map { get(it).asBoolean() } } shouldBe listOf(true, true)
            events(sp) shouldBe listOf(OutboundEvents.CHECK_DUE, OutboundEvents.SYNC_DUE)
            browser.post(path(sp, "/sync")).status shouldBe 204
            browser.post(path(sp, "/pause")).status shouldBe 204
            browser.post(path(sp, "/sync")).status shouldBe 409
            browser.delete(path(sp)).status shouldBe 204
            browser.read(sp).get("connection").isNull shouldBe true

            with(environment) { application.audit() }
                .filter { it.actor == Actor.User(admin) && it.target == AuditTarget.serviceProvider(sp) }
                .map { it.action } shouldBe
                listOf("removed", "paused", "sync_requested", "enabled", "connected").map { "provisioning.$it" }
        }

        test("a product is turned on without an address, and takes none from an admin") {
            val (browser, admin) = admin("product-owner")
            val board = products.ready("Board")
            products.takesAccounts(board, "https://board.example/scim")
            val sp = checkNotNull(acme.acting { federation.runningProduct(board.id) })

            browser.read(sp).run { text("address") to get("connection").isNull } shouldBe ("PRODUCT" to true)
            browser.put(path(sp), body()).status shouldBe 409
            browser.post(path(sp, "/activation")).status shouldBe 204
            browser.post(path(sp, "/check")).status shouldBe 409
            browser.read(sp).get("connection").run {
                listOf("enabled", "working").map { get(it).asBoolean() } shouldBe listOf(true, true)
                get("url").isNull shouldBe true
            }
            events(sp) shouldBe listOf(OutboundEvents.SYNC_DUE)
            listOf("/sync", "/pause").forEach { browser.post(path(sp, it)).status shouldBe 204 }
            browser.delete(path(sp)).status shouldBe 204

            with(environment) { application.audit() }
                .filter { it.actor == Actor.User(admin) && it.target == AuditTarget.serviceProvider(sp) }
                .map { it.action } shouldBe listOf("removed", "paused", "sync_requested", "enabled").map { "provisioning.$it" }
        }

        test("a product that takes no accounts, or is stopped, is not turned on, and says so") {
            val (browser, _) = admin("product-refused")
            val notes = products.ready("Notes")
            val sp = checkNotNull(acme.acting { federation.runningProduct(notes.id) })

            browser.read(sp).text("address") shouldBe "NONE"
            browser.post(path(sp, "/activation")).status shouldBe 409

            products.takesAccounts(notes, "https://notes.example/scim")
            browser.read(sp).text("address") shouldBe "PRODUCT"
            environment.sql.update("UPDATE platform.catalog_products SET suspended_at = now() WHERE id = ?", notes.id)
            browser.read(sp).text("address") shouldBe "NONE"
            browser.post(path(sp, "/activation")).status shouldBe 409
            browser.read(sp).get("connection").isNull shouldBe true
        }

        test("no answer and no line of the journal holds the token") {
            val (browser, _) = admin("discreet")
            val sp = service()

            val connected = browser.put(path(sp), body())

            listOf(
                connected.body,
                browser.get(path(sp)).body,
                browser.get("/api/admin/audit?targetType=SERVICE_PROVIDER&targetId=$sp").body,
            ).forEach { it shouldNotContain TOKEN }
        }

        test("another address needs the token, and one nobody outside could reach is refused") {
            val (browser, _) = admin("moving")
            val sp = service()

            browser.put(path(sp), """{"url":"$SERVICE"}""").status shouldBe 400
            listOf(
                "http://service.example",
                "https://10.0.0.1/scim",
                "https://localhost/scim",
                "https://service.example:8443",
                "nonsense",
            ).forEach {
                browser.put(path(sp), body(url = it)).status shouldBe 422
            }
            listOf("", "two words").forEach { browser.put(path(sp), body(token = it)).status shouldBe 422 }
            browser.read(sp).get("connection").isNull shouldBe true
        }

        test("after a downgrade nothing starts, and the sync can still be read, paused and removed") {
            val (browser, _) = admin("downgraded")
            val sp = service()
            browser.put(path(sp), body()).status shouldBe 204
            answered(sp)
            browser.post(path(sp, "/activation")).status shouldBe 204
            environment.entitle(acme, Plan.FREE)
            try {
                (PAID.map { browser.post(path(sp, it)) } + browser.put(path(sp), body())).forEach {
                    it.status shouldBe 403
                    it.json().text("feature") shouldBe "OUTBOUND_SCIM"
                }
                browser
                    .read(sp)
                    .get("connection")
                    .get("enabled")
                    .asBoolean() shouldBe true
                FREE.forEach { browser.post(path(sp, it)).status shouldBe 204 }
                browser.delete(path(sp)).status shouldBe 204
            } finally {
                environment.entitle(acme, Plan.HUB)
            }
        }

        test("an aged login changes nothing") {
            val (browser, admin) = admin("aged")
            val sp = service()
            browser.put(path(sp), body()).status shouldBe 204
            environment.age(admin)

            ((PAID + FREE).map { browser.post(path(sp, it)) } + browser.put(path(sp), body()) + browser.delete(path(sp))).forEach {
                it.status shouldBe 403
                it.json().text("error") shouldBe "reauthentication_required"
            }
            browser.read(sp).get("connection").isNull shouldBe false
        }

        test("an ordinary user, another tenant and a request without the CSRF token reach nothing") {
            val (browser, _) = admin("guarded")
            val sp = service()
            browser.put(path(sp), body()).status shouldBe 204
            val (ordinary, _) = environment.signedIn(application, "nosy@$ACME", role = UserRole.USER)
            val (stranger, _) = environment.signedIn(application, "boss@$GLOBEX", environment.globex)

            listOf(ordinary.get(path(sp)), ordinary.put(path(sp), body()), ordinary.delete(path(sp))).forEach { it.status shouldBe 403 }
            (PAID + FREE).forEach { ordinary.post(path(sp, it)).status shouldBe 403 }
            stranger.get(path(sp)).status shouldBe 404
            browser.post(path(sp, "/pause"), echoCsrf = false).status shouldBe 403
            browser.read(sp).get("connection").isNull shouldBe false
        }

        test("who is blocked needs no account, and does not count") {
            val (browser, _) = admin("counting")
            val sp = service()
            val users =
                listOf("counted", "uncounted").map { environment.signedIn(application, "$it@acme.test", role = UserRole.USER).user }
            acme.acting { federation.assign(sp, users, Actor.System) }
            browser.read(sp).get("people").asInt() shouldBe 2
            browser.post("/api/admin/users/${users.last()}/block").status shouldBe 204
            browser.read(sp).get("people").asInt() shouldBe 1
        }
    })

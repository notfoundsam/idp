package idp.app.admin

import idp.app.login.ACME
import idp.app.login.Browser
import idp.app.login.GLOBEX
import idp.app.login.LoginEnvironment
import idp.app.login.MultipartForm
import idp.app.login.text
import idp.identity.application.IdentityService
import idp.identity.application.UserImportService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.tenant.Plan
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import tools.jackson.databind.JsonNode
import java.util.UUID

private const val IMPORTS = "/api/admin/user-imports"
private const val MAX_FILE = 2 * 1024 * 1024

private fun confirmation(id: Any) = "$IMPORTS/$id/confirmation"

private fun cancellation(id: Any) = "$IMPORTS/$id/cancellation"

class AdminUserImportsApiTest :
    FunSpec({
        val environment = LoginEnvironment()
        val application = environment.start("--idp.tenants.cache-ttl=0s")
        val acme = environment.acme
        val imports = application.getBean(UserImportService::class.java)
        val identity = application.getBean(IdentityService::class.java)

        afterSpec { application.close() }

        fun admin(name: String) = environment.signedIn(application, "$name@acme.test")

        /** What `worker` does at the event with [version]. */
        fun check(id: String) = acme.acting { imports.check(UUID.fromString(id), 0) }

        fun apply(id: String) = acme.acting { imports.applyNext(UUID.fromString(id), 2) }

        fun Browser.upload(csv: String): String = multipart(IMPORTS, usersForm(csv)).also { it.status shouldBe 201 }.json().text("id")

        fun Browser.latest(): JsonNode = get(IMPORTS).json().get("latest")

        test("an admin uploads a file, sees what it would do, and lets it in under their name") {
            val (browser, admin) = admin("importing")

            val id = browser.upload("email,name,groups\nimported@acme.test,Imported,Sales\nnobody,,\n")
            check(id)
            browser.latest().run {
                text("id") shouldBe id
                text("status") shouldBe "READY"
                get("report").run {
                    listOf("rows", "done", "newUsers", "refused", "newGroups").map { get(it).asInt() } shouldBe listOf(2, 0, 1, 1, 1)
                    get("groupNames").values().map { it.asString() } shouldBe listOf("Sales")
                    get("issues").values().single().run { get("row").asInt() to text("problem") } shouldBe (3 to "EMAIL")
                }
            }
            acme.acting { identity.findByLogin("imported@acme.test") }.shouldBeNull()
            browser.post(confirmation(id)).status shouldBe 204
            apply(id)

            browser.latest().text("status") shouldBe "DONE"
            acme.acting { identity.findByLogin("imported@acme.test") }.shouldNotBeNull().role shouldBe UserRole.USER
            with(environment) { application.audit() }
                .filter { it.actor == Actor.User(admin) && it.target == AuditTarget.userImport(UUID.fromString(id)) }
                .map { it.action } shouldBe listOf("user_import.finished", "user_import.started", "user_import.uploaded")
            browser
                .get("/api/admin/audit?targetType=USER_IMPORT&targetId=$id")
                .json()
                .get("entries")
                .size() shouldBe 3
        }

        test("a file of usernames brings in who waits for a link, and says what is wrong with the other rows") {
            val (browser, admin) = admin("username-importer")
            val known = with(environment) { application.user("known-by-email@acme.test") }

            val id =
                browser.upload(
                    "username,email,name\nimport-0042,,Factory\nnot allowed,,\nimport-0043,known-by-email@acme.test,\nimport-0043,,\n",
                )
            check(id)
            browser.latest().get("report").run {
                listOf("newUsers", "newWithoutEmail", "knownUsers", "refused").map { get(it).asInt() } shouldBe listOf(1, 1, 1, 2)
                get("issues").values().map { it.get("row").asInt() to it.text("problem") } shouldBe listOf(3 to "USERNAME", 5 to "REPEATED")
            }
            browser.post(confirmation(id)).status shouldBe 204
            apply(id)

            val factory = acme.acting { identity.findByLogin("import-0042") }.shouldNotBeNull().id
            browser.get("/api/admin/users?activationLink=MISSING").body shouldContain factory.toString()
            acme.acting { identity.findByLogin("import-0043") }?.id shouldBe known
            with(environment) { application.audit() }
                .filter { it.actor == Actor.User(admin) && it.target == AuditTarget.user(known) }
                .map { it.action } shouldBe listOf("user.username_changed")

            val taking = browser.upload("username,email\nimport-0042,mailbox@acme.test\n")
            check(taking)
            val issues = browser.latest().get("report").get("issues")
            issues.values().single().text("problem") shouldBe "LOGIN_CONFLICT"
            browser.post(cancellation(taking)).status shouldBe 204
        }

        test("neither the answer nor the journal repeats a login or the name of the file") {
            val (browser, _) = admin("discreet")
            val id =
                browser
                    .multipart(
                        IMPORTS,
                        usersForm("email,username\nhidden@acme.test,\nhidden@acme.test,\n,hidden-too\n,hidden-too\n", "leavers-of-may.csv"),
                    ).json()
                    .text("id")
            check(id)

            listOf(browser.get(IMPORTS).body, browser.get("/api/admin/audit?targetType=USER_IMPORT&targetId=$id").body).forEach {
                it shouldNotContain "hidden"
                it shouldNotContain "leavers"
            }
            browser.post(cancellation(id)).status shouldBe 204
        }

        test("a file of 2 MiB passes, one byte more is refused, and any other path keeps the small limit") {
            val (browser, _) = admin("sizing")
            val header = "email\n"

            val id = browser.upload(header + "a".repeat(MAX_FILE - header.length))
            browser.post(cancellation(id)).status shouldBe 204
            browser.multipart(IMPORTS, usersForm("a".repeat(MAX_FILE + 1))).status shouldBe 422
            browser.multipart(IMPORTS, usersForm("a".repeat(MAX_FILE + 32 * 1024))).status shouldBe 413
            browser.multipart("$IMPORTS/", usersForm("a".repeat(64 * 1024))).status shouldBe 413
            browser.multipart("/api/admin/service-providers", MultipartForm().file("metadata", "x", ByteArray(200 * 1024))).status shouldBe
                413
        }

        test("after a downgrade nothing starts, and an import can still be read and cancelled") {
            val (browser, _) = admin("downgraded")
            val id = browser.upload("email\nlate@acme.test\n")
            check(id)
            environment.entitle(acme, Plan.FREE)
            try {
                listOf(browser.multipart(IMPORTS, usersForm("email\n")), browser.post(confirmation(id))).forEach {
                    it.status shouldBe 403
                    it.json().text("feature") shouldBe "DIRECTORY_IMPORT"
                }
                browser.latest().text("status") shouldBe "READY"
                browser.post(cancellation(id)).status shouldBe 204
            } finally {
                environment.entitle(acme, Plan.HUB)
            }
        }

        test("an aged login uploads and confirms nothing, and still cancels") {
            val (browser, admin) = admin("aged-importer")
            val id = browser.upload("email\naged@acme.test\n")
            check(id)
            environment.age(admin)

            listOf(browser.multipart(IMPORTS, usersForm("email\n")), browser.post(confirmation(id))).forEach {
                it.status shouldBe 403
                it.json().text("error") shouldBe "reauthentication_required"
            }
            browser.post(cancellation(id)).status shouldBe 204
        }

        test("an ordinary user, another tenant and a request without the CSRF token reach nothing") {
            val (browser, _) = admin("guarded")
            val id = browser.upload("email\nguarded@acme.test\n")
            check(id)
            val (ordinary, _) = environment.signedIn(application, "nosy@$ACME", role = UserRole.USER)
            val (stranger, _) = environment.signedIn(application, "boss@$GLOBEX", environment.globex)

            listOf(ordinary.get(IMPORTS), ordinary.post(confirmation(id)), ordinary.post(cancellation(id))).forEach {
                it.status shouldBe 403
            }
            ordinary.multipart(IMPORTS, usersForm("email\n")).status shouldBe 403
            stranger.latest().isNull shouldBe true
            listOf(stranger.post(confirmation(id)), stranger.post(cancellation(id))).forEach { it.status shouldBe 404 }
            browser.multipart(IMPORTS, usersForm("email\n"), echoCsrf = false).status shouldBe 403
            browser.latest().text("status") shouldBe "READY"
            browser.post(cancellation(id)).status shouldBe 204
        }
    })

package idp.app.admin

import idp.app.login.Browser
import idp.app.login.LoginEnvironment
import idp.app.login.Reply
import idp.app.login.TestTenant
import idp.app.login.text
import idp.audit.application.AuditEntryView
import idp.audit.application.AuditFilter
import idp.audit.application.AuditService
import idp.federation.TestSp
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.security.UserRole
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import tools.jackson.databind.JsonNode
import java.net.URLEncoder
import java.util.UUID

private const val AUDIT = "/api/admin/audit"
private const val USERS = "/api/admin/users"
private const val GROUPS = "/api/admin/groups"
private const val SPS = "/api/admin/service-providers"
private const val ACCESS_DENIED = "access.denied"
private const val LOGIN = "login.succeeded"
private const val SERVICE_LIMIT = 500
private const val DEFAULT_PAGE = 50

private fun query(vararg parameters: Pair<String, Any>) =
    AUDIT + parameters.joinToString("&", prefix = "?") { (name, value) -> "$name=${URLEncoder.encode("$value", Charsets.UTF_8)}" }

private fun about(target: AuditTarget) = query("targetType" to target.type.uppercase(), "targetId" to target.id)

private fun JsonNode.nullable(name: String): String? = get(name).takeUnless { it.isNull }?.asString()

private fun JsonNode.details(): Map<String, String>? =
    get("details").takeUnless { it.isNull }?.let { details -> details.propertyNames().associateWith { details.text(it) } }

class AdminAuditApiTest :
    FunSpec({
        val environment = LoginEnvironment()
        val application = environment.start()
        val acme = environment.acme
        val globex = environment.globex
        val audit = application.getBean(AuditService::class.java)

        afterSpec { application.close() }

        fun email(
            name: String,
            tenant: TestTenant = acme,
        ) = "$name@${tenant.host}"

        fun admin(
            name: String,
            tenant: TestTenant = acme,
        ) = environment.signedIn(application, email(name, tenant), tenant)

        fun member(name: String) = environment.signedIn(application, email(name), acme, UserRole.USER)

        fun stored(
            target: AuditTarget? = null,
            tenant: TestTenant = acme,
        ): List<AuditEntryView> = tenant.acting { audit.read(SERVICE_LIMIT, filter = AuditFilter(target)) }

        fun Reply.entries(): List<JsonNode> = json().get("entries").values().toList()

        fun Reply.ids(): List<UUID> = entries().map { UUID.fromString(it.text("id")) }

        fun Browser.all(path: String): List<JsonNode> {
            val entries = mutableListOf<JsonNode>()
            var page = get(path)
            while (true) {
                page.status shouldBe 200
                entries += page.entries()
                val next = page.json().get("next")
                if (next.isNull) return entries
                page = get("$path&${query("before" to next.text("before"), "beforeId" to next.text("beforeId")).substringAfter('?')}")
            }
        }

        context("who may read") {
            test("an ordinary user is refused, and the refusal is audited") {
                val (browser, user) = member("journal-ordinary")

                val reply = browser.get(AUDIT)

                reply.status shouldBe 403
                reply.body shouldBe ""
                val denial = stored().first { it.actor == Actor.User(user) && it.action == ACCESS_DENIED }
                denial.details.shouldNotBeNull()["message"] shouldContain "ReadJournal"
            }

            test("nobody without a session gets in, and an admin of another tenant has none here") {
                val (theirs, _) = admin("journal-foreign", globex)
                val foreign = Browser(application, acme.host).apply { cookies.putAll(theirs.cookies) }

                Browser(application).get(AUDIT).status shouldBe 401
                foreign.get(AUDIT).status shouldBe 401
            }

            test("an admin reads only the journal of their tenant") {
                val (browser, _) = admin("journal-isolated", globex)
                val (_, ours) = member("journal-not-theirs")

                val theirs = browser.get(query("limit" to 100)).ids()

                theirs.shouldNotBeEmpty()
                val ourIds = stored().map { it.id }.toSet()
                theirs.filter { it in ourIds }.shouldBeEmpty()
                browser.get(about(AuditTarget.user(ours))).entries().shouldBeEmpty()
            }
        }

        context("reading") {
            test("gives the newest records first with the IP and the details, from one query") {
                val (browser, admin) = admin("journal-reader")
                val (_, user) = member("journal-promoted")
                browser.get(AUDIT).status shouldBe 200
                browser.put("$USERS/$user/role", roleBody(UserRole.TENANT_ADMIN)).status shouldBe 204

                val (reply, messages) = messagesDuring { browser.get(query("limit" to 5)) }

                reply.status shouldBe 200
                messages.single() shouldContain "message=idp.audience.admin.application.query.ReadJournal outcome=OK"
                val entries = reply.entries()
                entries shouldHaveSize 5
                reply.ids() shouldBe stored().take(5).map { it.id }
                val expected = stored().first()
                entries.first().run {
                    propertyNames().toSet() shouldBe
                        setOf("id", "occurredAt", "action", "actorType", "actorId", "actorName", "targetType", "targetId") +
                        setOf("reference", "ip", "details")
                    nullable("reference") shouldBe null
                    text("action") shouldBe "user.role_changed"
                    text("actorType") shouldBe "USER"
                    text("actorId") shouldBe "$admin"
                    text("targetType") shouldBe "USER"
                    text("targetId") shouldBe "$user"
                    text("actorName") shouldBe email("journal-reader")
                    nullable("ip").shouldNotBeNull() shouldBe expected.ip
                    details() shouldBe mapOf("from" to "USER", "to" to "TENANT_ADMIN")
                }
                reply.json().get("names").text("$user") shouldBe email("journal-promoted")
                reply.json().get("next").run {
                    text("before") shouldBe entries.last().text("occurredAt")
                    text("beforeId") shouldBe entries.last().text("id")
                }
            }

            test("a record of an erased actor keeps the fact and loses the IP and the details, the records of others stay whole") {
                val (browser, admin) = admin("journal-eraser")
                val (_, user) = member("journal-erased")
                val target = about(AuditTarget.user(user))
                val before = browser.get(target).entries().single { it.text("action") == LOGIN }
                before.nullable("ip").shouldNotBeNull()
                before.details().shouldNotBeNull()

                browser.delete("$USERS/$user").status shouldBe 204

                val read = browser.get(target)
                read.json().get("names").has("$user") shouldBe false
                val entries = read.entries()
                entries.single { it.text("id") == before.text("id") }.run {
                    get("actorName").isNull shouldBe true
                    text("action") shouldBe LOGIN
                    text("actorType") shouldBe "USER"
                    text("actorId") shouldBe "$user"
                    text("occurredAt") shouldBe before.text("occurredAt")
                    get("ip").isNull shouldBe true
                    get("details").isNull shouldBe true
                }
                entries.single { it.text("action") == "user.erased" }.run {
                    text("actorId") shouldBe "$admin"
                    nullable("ip").shouldNotBeNull()
                    details() shouldBe emptyMap()
                }
                entries.single { it.text("action") == "user.created" }.run {
                    text("actorType") shouldBe "SYSTEM"
                    get("actorId").isNull shouldBe true
                    get("ip").isNull shouldBe true
                    details() shouldBe mapOf("role" to "USER")
                }
                entries.map { it.text("id") } shouldBe stored(AuditTarget.user(user)).map { "${it.id}" }
            }

            test("a whole page of erased actors still reads") {
                val (browser, _) = admin("journal-mass-eraser")
                val users = (1..3).map { member("journal-gone-$it").user }
                users.forEach { browser.delete("$USERS/$it").status shouldBe 204 }
                val logins = stored().filter { it.action == LOGIN && it.actor in users.map(Actor::User) }

                val reply = browser.get(query("limit" to 100))

                reply.status shouldBe 200
                val read = reply.entries().filter { entry -> logins.any { "${it.id}" == entry.text("id") } }
                read shouldHaveSize 3
                read.forEach {
                    it.get("ip").isNull shouldBe true
                    it.get("details").isNull shouldBe true
                }
            }

            test("a target keeps only the records about it, and pages by the cursor without loss or repeat") {
                val (browser, _) = admin("journal-pager")
                val (_, user) = member("journal-paged")
                repeat(3) { browser.put("$USERS/$user/role", roleBody(if (it % 2 == 0) UserRole.TENANT_ADMIN else UserRole.USER)) }
                val expected = stored(AuditTarget.user(user)).map { "${it.id}" }

                val read = browser.all(query("limit" to 2, "targetType" to "USER", "targetId" to user))

                read.map { it.text("id") } shouldBe expected
                read.forEach {
                    it.text("targetType") shouldBe "USER"
                    it.text("targetId") shouldBe "$user"
                }
            }

            test("the last page has no next one") {
                val (browser, _) = admin("journal-last-page")
                val (_, user) = member("journal-short")
                val count = stored(AuditTarget.user(user)).size

                val reply = browser.get("${about(AuditTarget.user(user))}&limit=$count")

                reply.entries() shouldHaveSize count
                reply.json().get("next").isNull shouldBe true
            }

            test("a change of a Service Provider reads with its target and details") {
                val (browser, admin) = admin("journal-sp-importer")
                val entityId = "https://journal-${UUID.randomUUID()}.example/saml"
                val reply = browser.multipart(SPS, metadataForm("Journal", TestSp(entityId).metadata().toByteArray()))
                reply.status shouldBe 201
                val sp = UUID.fromString(reply.json().text("id"))

                browser.get(about(AuditTarget.serviceProvider(sp))).entries().single().run {
                    text("action") shouldBe "sp.registered"
                    text("actorId") shouldBe "$admin"
                    text("targetType") shouldBe "SERVICE_PROVIDER"
                    text("targetId") shouldBe "$sp"
                    details() shouldBe mapOf("entity_id" to entityId)
                }
            }

            test("a record without a target names none") {
                val (browser, _) = admin("journal-policy")
                val etag = browser.get("/api/admin/policy").header("ETag").shouldNotBeNull()
                browser.put("/api/admin/policy", policyBody(idleSeconds = 1200), "If-Match", etag).status shouldBe 204

                browser.get(query("limit" to 1)).entries().single().run {
                    text("action") shouldBe "policy.changed"
                    get("targetType").isNull shouldBe true
                    get("targetId").isNull shouldBe true
                }
                environment.resetPolicies()
            }
        }

        context("names") {
            test("the groups and services of a target and of the details have theirs, until they are gone") {
                val (browser, _) = admin("journal-namer")
                val (_, user) = member("journal-named")
                val group = UUID.fromString(browser.post(GROUPS, """{"name":"Named crew"}""").json().text("id"))
                val entityId = "https://journal-${UUID.randomUUID()}.example/saml"
                val sp =
                    UUID.fromString(
                        browser.multipart(SPS, metadataForm("Named wiki", TestSp(entityId).metadata().toByteArray())).json().text("id"),
                    )
                browser.post("$GROUPS/$group/members", """{"userIds":["$user"]}""").status shouldBe 204
                browser.post("$SPS/$sp/users", """{"userIds":["$user"]}""").status shouldBe 204

                fun names(target: AuditTarget) = browser.get(about(target)).json().get("names")

                names(AuditTarget.user(user)).run {
                    text("$group") shouldBe "Named crew"
                    text("$sp") shouldBe "Named wiki"
                    text("$user") shouldBe email("journal-named")
                }
                names(AuditTarget.group(group)).text("$group") shouldBe "Named crew"
                names(AuditTarget.serviceProvider(sp)).text("$sp") shouldBe "Named wiki"

                browser.delete("$GROUPS/$group").status shouldBe 204
                names(AuditTarget.user(user)).has("$group") shouldBe false
            }

            test("a user without an email goes by the username, as the actor too") {
                val (browser, _) = admin("journal-of-usernames")
                val user = with(environment) { application.user(email = null, username = "Floor-0042") }
                Browser(application).loggedIn("floor-0042")

                val reply = browser.get(about(AuditTarget.user(user)))

                reply.status shouldBe 200
                reply.json().get("names").text("$user") shouldBe "Floor-0042"
                reply.entries().first { it.text("action") == LOGIN }.text("actorName") shouldBe "Floor-0042"
            }

            test("reading them leaves a record of the reader, once for however many pages") {
                val (browser, admin) = admin("journal-recorded")

                repeat(3) { browser.get(AUDIT).status shouldBe 200 }

                stored().count { it.action == "users.listed" && it.actor == Actor.User(admin) } shouldBe 1
            }
        }

        context("narrowing") {
            test("a person keeps what they did and what was done to them") {
                val (browser, admin) = admin("journal-person-admin")
                val (_, user) = member("journal-person")
                browser.put("$USERS/$user/role", roleBody(UserRole.TENANT_ADMIN)).status shouldBe 204

                val theirs = browser.get(query("personId" to user, "limit" to 100)).entries()

                theirs.map { it.text("action") } shouldContain LOGIN
                theirs.first().run {
                    text("action") shouldBe "user.role_changed"
                    text("actorId") shouldBe "$admin"
                }
                theirs.forEach { listOf(it.nullable("actorId"), it.nullable("targetId")) shouldContain "$user" }
            }

            test("a reference finds the record of the page that showed it, in this tenant only") {
                val (browser, _) = admin("journal-reference")
                val (theirs, _) = admin("journal-reference", globex)
                val (_, user) = member("journal-refused")
                val refusal = AuditRecord(Actor.User(user), "sp.login_denied", AuditTarget.user(user), reference = "K7QM-3XRD")
                acme.acting { audit.recordDenial(refusal) }

                browser.get(query("reference" to "K7QM-3XRD")).entries().single().run {
                    text("action") shouldBe "sp.login_denied"
                    text("actorId") shouldBe "$user"
                    text("reference") shouldBe "K7QM-3XRD"
                }
                browser.get(query("reference" to "K7QM-3XRD", "kind" to "GROUPS")).entries().shouldBeEmpty()
                browser.get(query("reference" to "ABCD-2345")).entries().shouldBeEmpty()
                theirs.get(query("reference" to "K7QM-3XRD")).entries().shouldBeEmpty()
            }

            test("a kind and a time keep only what matches both, page by page") {
                val (browser, _) = admin("journal-kind")
                val (_, user) = member("journal-kind-user")
                repeat(3) { browser.put("$USERS/$user/role", roleBody(if (it % 2 == 0) UserRole.TENANT_ADMIN else UserRole.USER)) }
                val changes = stored(AuditTarget.user(user)).filter { it.action == "user.role_changed" }
                val from = changes[1].occurredAt

                val read = browser.all(query("personId" to user, "kind" to "USERS", "from" to from, "limit" to 1))
                val earlier = browser.get(query("personId" to user, "kind" to "USERS", "until" to from)).ids()

                read.map { it.text("id") } shouldBe changes.take(2).map { "${it.id}" }
                earlier shouldContain changes[2].id
                earlier.filter { id -> changes.take(2).any { it.id == id } }.shouldBeEmpty()
            }
        }

        context("refusing a malformed query") {
            test("an unknown kind, a malformed person or reference and a time that ends before it starts answer 400") {
                val (browser, _) = admin("journal-narrow-refused")
                val time = "2026-11-04T00:00:00Z"

                browser.get(query("kind" to "users")).status shouldBe 400
                browser.get(query("personId" to "alice")).status shouldBe 400
                browser.get(query("from" to "yesterday")).status shouldBe 400
                listOf("k7qm-3xrd", "K7QM3XRD", "K7QM-3XRD ", "").forEach { browser.get(query("reference" to it)).status shouldBe 400 }
                browser.get(query("from" to time, "until" to time)).status shouldBe 400
                browser.get(query("from" to time, "until" to "2026-11-05T00:00:00Z")).entries().shouldBeEmpty()
            }

            test("a limit out of range, past the integer type or not a whole number answers 400") {
                val (browser, _) = admin("journal-limits")

                listOf("0", "-1", "101", "1.5", "many", "4294967297").forEach { browser.get("$AUDIT?limit=$it").status shouldBe 400 }
                browser.get(query("limit" to 1)).entries() shouldHaveSize 1
                browser.get(query("limit" to 100)).ids() shouldBe stored().take(100).map { it.id }
                stored().size shouldBeGreaterThan DEFAULT_PAGE
                browser.get(AUDIT).ids() shouldBe stored().take(DEFAULT_PAGE).map { it.id }
            }

            test("a half of the cursor or of the target answers 400") {
                val (browser, _) = admin("journal-halves")
                val (newest, second) = stored()

                browser.get(query("before" to newest.occurredAt)).status shouldBe 400
                browser.get(query("beforeId" to newest.id)).status shouldBe 400
                browser.get(query("targetType" to "USER")).status shouldBe 400
                browser.get(query("targetId" to UUID.randomUUID())).status shouldBe 400
                browser.get(query("before" to newest.occurredAt, "beforeId" to newest.id)).ids().first() shouldBe second.id
            }

            test("a malformed time, ID or target type answers 400") {
                val (browser, _) = admin("journal-malformed")
                val id = UUID.randomUUID()

                browser.get(query("before" to "yesterday", "beforeId" to id)).status shouldBe 400
                browser.get(query("before" to "2026-11-04T00:00:00Z", "beforeId" to "nonsense")).status shouldBe 400
                browser.get(query("targetType" to "user", "targetId" to id)).status shouldBe 400
                browser.get(query("targetType" to "SESSION", "targetId" to id)).status shouldBe 400
                browser.get(query("targetType" to "USER", "targetId" to "nonsense")).status shouldBe 400
            }
        }
    })

package idp.app.admin

import idp.app.login.GLOBEX
import idp.app.login.LoginEnvironment
import idp.app.login.Reply
import idp.app.login.TestTenant
import idp.app.login.text
import idp.federation.TestSp
import idp.federation.application.FederationService
import idp.identity.application.GroupService
import idp.identity.application.IdentityService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.tenant.Plan
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import java.util.UUID

private const val GROUPS = "/api/admin/groups"
private const val IF_MATCH = "If-Match"

private fun group(id: Any) = "$GROUPS/$id"

private fun members(id: Any) = "$GROUPS/$id/members"

private fun leaving(id: Any) = "$GROUPS/$id/members/removal"

private fun groupsOf(sp: Any) = "/api/admin/service-providers/$sp/groups"

class AdminGroupsApiTest :
    FunSpec({
        val environment = LoginEnvironment()
        val application = environment.start("--idp.tenants.cache-ttl=0s")
        val acme = environment.acme
        val federation = application.getBean(FederationService::class.java)
        val groups = application.getBean(GroupService::class.java)

        afterSpec { application.close() }

        fun admin(name: String) = environment.signedIn(application, "$name@acme.test")

        fun user(name: String) = with(environment) { application.user("$name@acme.test", password = null) }

        fun service(name: String): UUID =
            acme.acting {
                val metadata = TestSp("https://${UUID.randomUUID()}.example/saml").metadata().toByteArray()
                federation.registerServiceProvider(name, metadata, Actor.System)
            }

        fun made(
            name: String,
            tenant: TestTenant = acme,
        ): UUID = tenant.acting { groups.create(name, null, Actor.System) }

        fun audit(admin: UUID) = with(environment) { application.audit() }.filter { it.actor == Actor.User(admin) }

        fun Reply.ids(list: String) = json().get(list).values().map { it.text("id") }

        test("an admin builds a group, lets it into a service, and its member gets in until taken out") {
            val (browser, admin) = admin("grouping")
            val ada = user("grouped")
            val sp = service("Wiki")

            val created = browser.post(GROUPS, groupBody("Sales", "Everyone who sells"))
            created.status shouldBe 201
            val id = created.json().text("id")
            browser.post(members(id), usersBody(ada)).status shouldBe 204
            browser.post(groupsOf(sp), groupsBody(id)).status shouldBe 204

            acme.acting { federation.isAssigned(sp, ada) } shouldBe true
            browser.get(groupsOf(sp)).ids("groups") shouldBe listOf(id)
            browser.get(members(id)).ids("users") shouldBe listOf("$ada")
            browser.get(group(id)).json().run {
                text("name") shouldBe "Sales"
                text("description") shouldBe "Everyone who sells"
                get("members").asInt() shouldBe 1
                get("serviceProviders").values().map { it.text("id") } shouldBe listOf("$sp")
            }
            browser.get("/api/admin/users/$ada").json().run {
                get("groups").values().map { it.text("name") } shouldBe listOf("Sales")
                get("serviceProviders").values().single().run {
                    get("direct").asBoolean() shouldBe false
                    get("groups").values().map { it.asString() } shouldBe listOf("Sales")
                }
            }
            browser.post(leaving(id), usersBody(ada)).status shouldBe 204
            acme.acting { federation.isAssigned(sp, ada) } shouldBe false
            audit(admin).filter { "group" in it.action }.map { it.action to it.target } shouldBe
                listOf(
                    "group.member_removed" to AuditTarget.user(ada),
                    "sp.group_assigned" to AuditTarget.group(UUID.fromString(id)),
                    "group.member_added" to AuditTarget.user(ada),
                    "group.created" to AuditTarget.group(UUID.fromString(id)),
                )
            browser
                .get("/api/admin/audit?targetType=GROUP&targetId=$id")
                .json()
                .get("entries")
                .size() shouldBe 2
        }

        test("a change needs the version read") {
            val (browser, _) = admin("renaming")
            val id = made("Renamed")
            val etag = browser.get(group(id)).header("ETag").shouldNotBeNull()

            val saved = browser.put(group(id), groupBody("Renamed again"), IF_MATCH, etag)

            saved.status shouldBe 204
            browser.put(group(id), groupBody("Lost"), IF_MATCH, etag).status shouldBe 412
            browser.put(group(id), groupBody("Lost")).status shouldBe 428
            browser.put(group(id), groupBody("Renamed again", "Now"), IF_MATCH, saved.header("ETag")!!).status shouldBe 204
            browser.get(group(id)).json().text("name") shouldBe "Renamed again"
        }

        test("a page holds 100 members and names the next one") {
            val (browser, _) = admin("paging")
            val id = made("Crowd")
            val identity = application.getBean(IdentityService::class.java)
            acme.acting {
                val crowd = (1..120).map { identity.invite("crowd-$it@acme.test", UserRole.USER, Actor.System) }
                groups.addMembers(id, crowd, Actor.System)
            }

            val first = browser.get(members(id))
            val second = browser.get("${members(id)}?after=${first.json().text("next")}")

            (first.ids("users") to second.ids("users")).run {
                this.first shouldHaveSize 100
                this.second shouldHaveSize 20
                (this.first + this.second).toSet() shouldHaveSize 120
            }
            second.json().get("next").isNull shouldBe true
            first
                .json()
                .get("users")
                .values()
                .forEach { it.text("email") shouldStartWith "crowd-" }
        }

        test("what gives access needs a fresh login, what takes it away does not, but deleting a group does") {
            val (browser, admin) = admin("aged-grouping")
            val ada = user("aged-grouped")
            val sp = service("Board")
            val id = made("Aged")
            environment.age(admin)

            listOf(
                browser.post(members(id), usersBody(ada)),
                browser.post(groupsOf(sp), groupsBody(id)),
                browser.delete(group(id)),
            ).forEach {
                it.status shouldBe 403
                it.json().text("error") shouldBe "reauthentication_required"
            }
            browser.post(leaving(id), usersBody(ada)).status shouldBe 204
            browser.post("${groupsOf(sp)}/removal", groupsBody(id)).status shouldBe 204
            browser.post(GROUPS, groupBody("Aged too")).status shouldBe 201
        }

        test("on FREE a group keeps giving access, can be read and taken apart, and not extended") {
            val (browser, _) = admin("free-grouping")
            val ada = user("free-grouped")
            val sp = service("Mail")
            val id = made("Kept")
            acme.acting {
                groups.addMembers(id, listOf(ada), Actor.System)
                federation.assignGroups(sp, listOf(id), Actor.System)
            }
            environment.entitle(acme, Plan.FREE)
            try {
                acme.acting { federation.isAssigned(sp, ada) } shouldBe true
                listOf(GROUPS, group(id), members(id), groupsOf(sp)).forEach { browser.get(it).status shouldBe 200 }
                listOf(
                    browser.post(GROUPS, groupBody("Paid")),
                    browser.put(group(id), groupBody("Paid"), IF_MATCH, "\"0\""),
                    browser.post(members(id), usersBody(ada)),
                    browser.post(groupsOf(sp), groupsBody(id)),
                ).forEach {
                    it.status shouldBe 403
                    it.json().text("feature") shouldBe "GROUPS"
                }
                browser.post(leaving(id), usersBody(ada)).status shouldBe 204
                browser.post("${groupsOf(sp)}/removal", groupsBody(id)).status shouldBe 204
                browser.delete(group(id)).status shouldBe 204
            } finally {
                environment.entitle(acme, Plan.HUB)
            }
        }

        test("an ordinary user and an admin of another tenant reach nothing") {
            val id = made("Private")
            val (ordinary, _) = environment.signedIn(application, "nosy@acme.test", role = UserRole.USER)
            val (stranger, _) = environment.signedIn(application, "boss@$GLOBEX", environment.globex)

            listOf(ordinary.get(GROUPS), ordinary.delete(group(id)), ordinary.post(GROUPS, groupBody("Mine"))).forEach {
                it.status shouldBe
                    403
            }
            stranger.get(GROUPS).ids("groups").shouldBeEmpty()
            listOf(stranger.get(group(id)), stranger.delete(group(id)), stranger.get(members(id))).forEach { it.status shouldBe 404 }
            acme.acting { groups.groups() }.map { it.id } shouldContain id
        }

        test("an empty list, one over 500, a null and a malformed ID answer 400") {
            val (browser, _) = admin("malformed-grouping")
            val id = made("Strict")
            val sp = service("Strict")
            val many = Array(501) { UUID.randomUUID() }

            listOf(usersBody(), usersBody(*many), usersBody(null), usersBody("x")).forEach {
                browser.post(members(id), it).status shouldBe 400
            }
            listOf(groupsBody(), groupsBody(*many), groupsBody(null), groupsBody("x")).forEach {
                browser.post(groupsOf(sp), it).status shouldBe 400
            }
            browser.get(group("x")).status shouldBe 400
        }
    })

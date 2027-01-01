package idp.app.scim

import idp.app.admin.age
import idp.app.admin.put
import idp.app.admin.signedIn
import idp.app.login.Browser
import idp.app.login.LoginEnvironment
import idp.app.login.Reply
import idp.app.login.text
import idp.federation.TestSp
import idp.federation.application.FederationService
import idp.identity.application.GroupService
import idp.identity.application.IdentityService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.tenant.Limit
import idp.sharedkernel.tenant.Plan
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import java.io.ByteArrayInputStream
import java.net.http.HttpRequest
import java.util.UUID

private fun encoded(filter: String) = java.net.URLEncoder.encode(filter, Charsets.UTF_8)

class ScimApiTest :
    FunSpec({
        val environment = LoginEnvironment()
        val application = environment.start("--idp.tenants.cache-ttl=0s")
        val acme = environment.acme
        val globex = environment.globex
        val identity = application.getBean(IdentityService::class.java)
        val groups = application.getBean(GroupService::class.java)
        val federation = application.getBean(FederationService::class.java)
        val token = application.directoryToken(acme)
        val directory = DirectoryClient(application, acme, token.value)

        afterSpec { application.close() }

        fun email(name: String) = "$name@${acme.host}"

        fun audit() = with(environment) { application.audit() }.filter { it.actor == Actor.Directory(token.token.id) }

        fun status(id: UUID) =
            acme
                .acting { identity.user(id) }
                .shouldNotBeNull()
                .status.name

        fun DirectoryClient.total(path: String) = get(path).json().get("totalResults").asInt()

        fun DirectoryClient.found(path: String) =
            get(path)
                .json()
                .get("Resources")
                .values()
                .single()

        fun Reply.problem() = status to json().get("scimType")?.asString()

        context("who may call") {
            test("nobody without a live token of this tenant, and nothing says why") {
                val (admin, _) = environment.signedIn(application, email("cookie-admin"))
                val other = application.directoryToken(globex)

                listOf(
                    Browser(application).get(SCIM_USERS),
                    admin.get(SCIM_USERS),
                    DirectoryClient(application, acme, other.value).get(SCIM_USERS),
                    DirectoryClient(application, acme, "guess").get("/api/scim/v2/Schemas"),
                    Browser(
                        application,
                    ).send("GET", SCIM_USERS, HttpRequest.BodyPublishers.noBody(), "Authorization", "Basic ${token.value}"),
                ).forEach {
                    it.status shouldBe 401
                    it.header("WWW-Authenticate") shouldBe "Bearer"
                    it.header("Content-Type").shouldNotBeNull() shouldStartWith "application/scim+json"
                    it.json().text("status") shouldBe "401"
                }
            }

            test("a token opens nothing but the paths of SCIM") {
                listOf("/api/admin/groups", "/api/account/factors", "/api/product/users").forEach { directory.get(it).status shouldBe 401 }
            }

            test("a tenant without the feature is refused without a line in its journal") {
                val before = audit().size
                environment.entitle(acme, Plan.FREE)
                try {
                    listOf(directory.get(SCIM_USERS), directory.post(SCIM_USERS, "{}")).forEach { it.status shouldBe 403 }
                } finally {
                    environment.entitle(acme, Plan.HUB)
                }
                with(environment) { application.audit() }.none { it.action == "access.feature_required" } shouldBe true
                audit() shouldHaveSize before
            }

            test("a body may come in chunks, and one over the limit is refused") {
                val id = directory.created(email("chunked"))
                val body = """{"displayName":"In Chunks"}""".toByteArray()

                directory
                    .call("PUT", "$SCIM_USERS/$id", publisher = HttpRequest.BodyPublishers.ofInputStream { ByteArrayInputStream(body) })
                    .json()
                    .text("displayName") shouldBe "In Chunks"
                directory.put("$SCIM_USERS/$id", """{"title":"${"a".repeat(1 shl 20)}"}""").status shouldBe 413
            }
        }

        context("users") {
            test("are created, found and read as a directory does it on its first sync") {
                directory.get("$SCIM_USERS?filter=${encoded("userName eq \"${email("grace")}\"")}&startIndex=1&count=100").json().run {
                    get("totalResults").asInt() shouldBe 0
                    get("Resources").values().toList().shouldBeEmpty()
                }

                val created =
                    directory.post(
                        SCIM_USERS,
                        """{"userName":"${email("grace")}","displayName":"Grace","externalId":"g-1","active":true}""",
                    )

                created.status shouldBe 201
                val id = created.json().text("id")
                created.header("Location") shouldBe "https://${acme.host}$SCIM_USERS/$id"
                created.json().run {
                    text("userName") shouldBe email("grace")
                    get("active").asBoolean() shouldBe true
                    get("meta").text("resourceType") shouldBe "User"
                }
                listOf(
                    "userName eq \"${email("grace").uppercase()}\"",
                    "externalId eq g-1",
                    "emails[type eq \"work\"].value eq \"${email("grace")}\"",
                ).forEach {
                    directory.get("$SCIM_USERS?filter=${encoded(it)}").json().run {
                        get("totalResults").asInt() shouldBe 1
                        get("Resources").values().single().text("id") shouldBe id
                    }
                }
                directory.get("$SCIM_USERS/$id").json() shouldBe created.json()
                acme.acting { identity.user(UUID.fromString(id)) }.shouldNotBeNull().role shouldBe UserRole.USER
                audit().map { it.action } shouldContain "user.created"
            }

            test("cannot be made admins") {
                val body = """{"userName":"${email("climber")}","roles":[{"value":"TENANT_ADMIN"}],"role":"TENANT_ADMIN"}"""

                val id = UUID.fromString(directory.post(SCIM_USERS, body).json().text("id"))

                acme.acting { identity.user(id) }.shouldNotBeNull().role shouldBe UserRole.USER
            }

            test("lose their sessions once deactivated, and return once active") {
                val (browser, user) = environment.signedIn(application, email("leaver"), role = UserRole.USER)
                browser.get("/api/account/sessions").status shouldBe 200

                val reply = directory.patch("$SCIM_USERS/$user", """{"op":"Replace","path":"active","value":"False"}""")

                reply.status shouldBe 200
                reply.json().get("active").asBoolean() shouldBe false
                browser.get("/api/account/sessions").status shouldBe 401
                directory.put("$SCIM_USERS/$user", """{"userName":"${email("leaver")}","active":true}""").status shouldBe 200
                status(user) shouldBe "ACTIVE"
            }

            test("are blocked and gone once deleted, and come back once created again") {
                val (browser, user) = environment.signedIn(application, email("deleted"), role = UserRole.USER)
                directory.put("$SCIM_USERS/$user", """{"active":true}""").status shouldBe 200

                directory.delete("$SCIM_USERS/$user").status shouldBe 204

                browser.get("/api/account/sessions").status shouldBe 401
                status(user) shouldBe "BLOCKED"
                listOf(directory.get("$SCIM_USERS/$user"), directory.delete("$SCIM_USERS/$user")).forEach { it.status shouldBe 404 }
                directory.created(email("deleted")) shouldBe user
                status(user) shouldBe "ACTIVE"
            }

            test("that nobody manages are left alone by a deletion") {
                val user = with(environment) { application.user(email("outsider"), password = null) }

                directory.delete("$SCIM_USERS/$user").status shouldBe 404

                status(user) shouldBe "ACTIVE"
            }

            test("without an email come in by a username as Entra ID sends it, and read back the same") {
                val filter = "$SCIM_USERS?filter=${encoded("userName eq \"00123\"")}"
                directory.total(filter) shouldBe 0

                val created =
                    directory.post(
                        SCIM_USERS,
                        """{"userName":"00123","displayName":"Floor","externalId":"e-1","active":true,"emails":null}""",
                    )

                created.status shouldBe 201
                val path = "$SCIM_USERS/${created.json().text("id")}"
                created.json().run {
                    text("userName") shouldBe "00123"
                    get("emails") shouldBe null
                }
                directory.found(filter) shouldBe created.json()
                directory.total("$SCIM_USERS?filter=${encoded("userName eq \"123\"")}") shouldBe 0
                directory.patch(path, """{"op":"Replace","path":"userName","value":"00124"}""").json().text("userName") shouldBe "00124"
                directory.total(filter) shouldBe 0
                directory.created("00123") shouldNotBe UUID.fromString(created.json().text("id"))
            }

            test("move from a number to an address and back as Okta writes them, keeping the session") {
                val (browser, user) = environment.signedIn(application, email("mover-okta"), role = UserRole.USER)
                val path = "$SCIM_USERS/$user"

                fun put(userName: String) = directory.put(path, """{"id":"$user","userName":"$userName","active":true}""")

                put(email("mover-okta")).status shouldBe 200
                put("okta-7").json().run {
                    text("userName") shouldBe "okta-7"
                    get("emails") shouldBe null
                }
                acme.acting { identity.loginsOf(user) }.shouldNotBeNull().run { listOf(email, username) } shouldBe listOf(null, "okta-7")
                put(email("mover-okta")).json().text("userName") shouldBe email("mover-okta")
                directory.total("$SCIM_USERS?filter=${encoded("userName eq \"okta-7\"")}") shouldBe 0
                directory.total("$SCIM_USERS?filter=${encoded("emails.value eq \"${email("mover-okta")}\"")}") shouldBe 1

                browser.get("/api/account/sessions").status shouldBe 200
            }

            test("without an email that are there already are taken over, join groups and are locked out with the directory") {
                val user = with(environment) { application.user(email = null, username = "floor-0042") }
                val path = "$SCIM_USERS/$user"

                directory.found("$SCIM_USERS?filter=${encoded("userName eq \"FLOOR-0042\"")}").text("id") shouldBe "$user"
                val group = directory.post(SCIM_GROUPS, """{"displayName":"Floor","members":[{"value":"$user"}]}""")
                group.status shouldBe 201
                group
                    .json()
                    .get("members")
                    .values()
                    .map { it.text("value") } shouldBe listOf("$user")

                directory.put(path, """{"userName":"floor-0042","active":false}""").status shouldBe 200
                status(user) shouldBe "BLOCKED"
                directory.delete(path).status shouldBe 204
                directory.get(path).status shouldBe 404
                directory.created("floor-0042") shouldBe user
                status(user) shouldBe "ACTIVE"
            }

            test("the logins of an admin and the last admin stay") {
                val boss =
                    with(environment) { application.user("boss@${globex.host}", globex, password = null, role = UserRole.TENANT_ADMIN) }
                val other = DirectoryClient(application, globex, application.directoryToken(globex, "second").value)

                other.put("$SCIM_USERS/$boss", """{"userName":"thief@evil.test"}""").problem() shouldBe (400 to "mutability")
                other.put("$SCIM_USERS/$boss", """{"userName":"boss"}""").problem() shouldBe (400 to "mutability")
                other.patch("$SCIM_USERS/$boss", """{"op":"replace","value":{"active":false}}""").problem() shouldBe (400 to "invalidValue")

                globex.acting { identity.emailOf(boss) } shouldBe "boss@${globex.host}"
            }

            test("a repeat changes nothing and writes nothing") {
                val id = directory.created(email("repeated"), "r-1")
                val written = audit().size

                repeat(2) {
                    directory
                        .put(
                            "$SCIM_USERS/$id",
                            """{"userName":"${email("repeated")}","displayName":"Somebody","externalId":"r-1","active":true}""",
                        ).status shouldBe
                        200
                }

                audit() shouldHaveSize written
            }

            test("are refused with the words of the protocol") {
                directory.created(email("taken"), "taken")
                val id = directory.created(email("mover"))

                directory.post(SCIM_USERS, """{"userName":"${email("taken")}"}""").problem() shouldBe (409 to "uniqueness")
                directory.post(SCIM_USERS, """{"userName":"${email("fresh")}","externalId":"taken"}""").problem() shouldBe
                    (409 to "uniqueness")
                directory.put("$SCIM_USERS/$id", """{"userName":"${email("taken")}"}""").problem() shouldBe (409 to "uniqueness")
                directory.created("taken-7")
                directory.put("$SCIM_USERS/$id", """{"userName":"TAKEN-7"}""").problem() shouldBe (409 to "uniqueness")
                directory.post(SCIM_USERS, """{"userName":"j young"}""").problem() shouldBe (400 to "invalidValue")
                directory.post(SCIM_USERS, """{"displayName":"Nobody"}""").problem() shouldBe (400 to "invalidValue")
                directory.post(SCIM_USERS, "{").problem() shouldBe (400 to "invalidSyntax")
                directory.get("$SCIM_USERS?filter=${encoded("title eq \"x\"")}").problem() shouldBe (400 to "invalidFilter")
                directory.get("$SCIM_USERS?count=many").problem() shouldBe (400 to "invalidValue")
                listOf("nonsense", UUID.randomUUID()).forEach { directory.get("$SCIM_USERS/$it").problem() shouldBe (404 to null) }
                acme.acting { identity.findByLogin(email("fresh")) } shouldBe null
            }

            test("stop at the user limit") {
                environment.entitle(acme, Plan.HUB, limits = mapOf(Limit.MAX_USERS to environment.invitedOrActive()))
                try {
                    directory.post(SCIM_USERS, """{"userName":"${email("one-too-many")}"}""").status shouldBe 403
                    directory.post(SCIM_USERS, """{"userName":"one-too-many"}""").status shouldBe 403
                } finally {
                    environment.entitle(acme, Plan.HUB)
                }
            }

            test("come in pages that show each one once") {
                val all =
                    directory
                        .get("$SCIM_USERS?count=0")
                        .json()
                        .get("totalResults")
                        .asInt()

                val ids =
                    (1..all step 2).flatMap { start ->
                        directory
                            .get("$SCIM_USERS?startIndex=$start&count=2")
                            .json()
                            .get("Resources")
                            .values()
                            .map { it.text("id") }
                    }

                ids shouldHaveSize all
                ids.toSet() shouldHaveSize all
                directory
                    .get("$SCIM_USERS?startIndex=-5&count=1000")
                    .json()
                    .get("startIndex")
                    .asInt() shouldBe 1
            }

            test("a password a directory sends is kept nowhere and in no journal") {
                directory.post(SCIM_USERS, """{"userName":"${email("okta")}","password":"1mz050nq"}""").body shouldNotContain "1mz050nq"

                environment.sql.queryForObject(
                    "SELECT count(*) FROM ${acme.table(
                        "password_credentials",
                    )} p JOIN ${acme.table("users")} u ON u.id = p.user_id WHERE u.directory_state IS NOT NULL AND NOT u.accepted",
                    Int::class.java,
                ) shouldBe
                    0
            }
        }

        context("groups") {
            test("open a service to the members a directory gives them") {
                val sp =
                    acme.acting {
                        federation.registerServiceProvider(
                            "Wiki",
                            TestSp("https://scim-wiki.example/saml").metadata().toByteArray(),
                            Actor.System,
                        )
                    }
                val (ada, bob) = listOf("group-ada", "group-bob").map { directory.created(email(it)) }
                val created = directory.post(SCIM_GROUPS, """{"displayName":"Sales EU","externalId":"s-1","members":[{"value":"$ada"}]}""")
                created.status shouldBe 201
                val id = UUID.fromString(created.json().text("id"))
                acme.acting { federation.assignGroups(sp, listOf(id), Actor.System) }

                directory.patch("$SCIM_GROUPS/$id", """{"op":"Add","path":"members","value":[{"value":"$bob"}]}""").status shouldBe 204
                acme.acting { federation.isAssigned(sp, bob) } shouldBe true
                directory.patch("$SCIM_GROUPS/$id", """{"op":"remove","path":"members[value eq \"$ada\"]"}""").status shouldBe 204
                acme.acting { federation.isAssigned(sp, ada) } shouldBe false

                directory
                    .get("$SCIM_GROUPS/$id")
                    .json()
                    .get("members")
                    .values()
                    .map { it.text("value") } shouldBe listOf("$bob")
                directory.get("$SCIM_GROUPS/$id?excludedAttributes=members").json().get("members") shouldBe null
                directory
                    .get(
                        "$SCIM_GROUPS?excludedAttributes=members&filter=${encoded("displayName eq \"sales eu\"")}",
                    ).json()
                    .get("totalResults")
                    .asInt() shouldBe
                    1
                directory
                    .put(
                        "$SCIM_GROUPS/$id",
                        """{"displayName":"Sales","members":[]}""",
                    ).json()
                    .get("members")
                    .values()
                    .toList()
                    .shouldBeEmpty()

                directory.delete("$SCIM_GROUPS/$id").status shouldBe 204
                directory.get("$SCIM_GROUPS/$id").status shouldBe 404
                acme.acting { identity.user(bob) }.shouldNotBeNull()
            }

            test("that an admin made are neither seen nor taken over") {
                val made = acme.acting { groups.create("Board", null, Actor.System) }

                directory
                    .get("$SCIM_GROUPS?filter=${encoded("displayName eq \"Board\"")}")
                    .json()
                    .get("totalResults")
                    .asInt() shouldBe 0
                directory.post(SCIM_GROUPS, """{"displayName":"board"}""").problem() shouldBe (409 to "uniqueness")
                listOf(
                    directory.get("$SCIM_GROUPS/$made"),
                    directory.delete("$SCIM_GROUPS/$made"),
                    directory.patch("$SCIM_GROUPS/$made", """{"op":"replace","path":"displayName","value":"Mine"}"""),
                ).forEach { it.status shouldBe 404 }
                acme.acting { groups.group(made) }?.name shouldBe "Board"
            }

            test("take no member the tenant does not have, and then nobody of the call") {
                val ada = directory.created(email("lonely"))
                val id = directory.post(SCIM_GROUPS, """{"displayName":"Lonely"}""").json().text("id")

                directory
                    .patch(
                        "$SCIM_GROUPS/$id",
                        """{"op":"add","path":"members","value":[{"value":"$ada"},{"value":"${UUID.randomUUID()}"}]}""",
                    ).problem() shouldBe (400 to "invalidValue")

                directory
                    .get("$SCIM_GROUPS/$id")
                    .json()
                    .get("members")
                    .values()
                    .toList()
                    .shouldBeEmpty()
            }

            test("belong to the directory: an admin may let them into services and change nothing else") {
                val id = directory.post(SCIM_GROUPS, """{"displayName":"Fixed"}""").json().text("id")
                val user = directory.created(email("fixed"))
                val (admin, _) = environment.signedIn(application, email("group-admin"))
                val path = "/api/admin/groups/$id"

                admin
                    .get(path)
                    .json()
                    .get("managed")
                    .asBoolean() shouldBe true
                listOf(
                    admin.put(path, """{"name":"Mine"}""", "If-Match", admin.get(path).header("ETag")!!),
                    admin.post("$path/members", """{"userIds":["$user"]}"""),
                    admin.post("$path/members/removal", """{"userIds":["$user"]}"""),
                    admin.delete(path),
                ).forEach { it.status shouldBe 409 }
            }
        }

        context("an admin and the directory") {
            test("the admin sees who is managed, creates tokens, and frees everybody by disconnecting") {
                val tenant = globex
                val (admin, _) = environment.signedIn(application, "chief@${tenant.host}", tenant)
                val created = admin.post("/api/admin/directory/tokens", """{"name":"Okta","days":90}""")
                created.status shouldBe 201
                val client = DirectoryClient(application, tenant, created.json().text("token"))
                val user = client.created("worker@${tenant.host}")
                client.put("$SCIM_USERS/$user", """{"active":false}""").status shouldBe 200
                admin.get("/api/admin/users/$user").json().text("directory") shouldBe "INACTIVE"
                admin.post("/api/admin/users/$user/unblock").status shouldBe 409
                admin.get("/api/admin/directory").body shouldNotContain created.json().text("token")
                admin.get("/api/admin/audit?targetType=USER&targetId=$user").json().get("entries").values().forEach {
                    it.text("actorType") shouldBe "DIRECTORY"
                    it.text("actorName") shouldBe "Okta"
                }

                admin.post("/api/admin/directory/disconnection").status shouldBe 204

                client.get(SCIM_USERS).status shouldBe 401
                admin.get("/api/admin/directory").json().run {
                    get("tokens").values().toList().shouldBeEmpty()
                    get("users").asInt() shouldBe 0
                }
                admin.get("/api/admin/users/$user").json().run {
                    get("directory").isNull shouldBe true
                    text("status") shouldBe "BLOCKED"
                }
                admin.post("/api/admin/users/$user/unblock").status shouldBe 204
                globex.acting { identity.user(user) }?.status?.name shouldBe "INVITED"
            }

            test("a revoked token is refused at once, and an aged login creates none") {
                val (admin, id) = environment.signedIn(application, email("token-admin"))
                val made = admin.post("/api/admin/directory/tokens", """{"name":"Short","days":1}""").json()

                admin.delete("/api/admin/directory/tokens/${made.text("id")}").status shouldBe 204
                DirectoryClient(application, acme, made.text("token")).get(SCIM_USERS).status shouldBe 401
                admin.delete("/api/admin/directory/tokens/${made.text("id")}").status shouldBe 404
                listOf("""{"name":"","days":1}""", """{"name":"x","days":366}""", """{"name":"x","days":0}""").forEach {
                    admin.post("/api/admin/directory/tokens", it).status shouldBe 422
                }
                environment.age(id)
                admin.post("/api/admin/directory/tokens", """{"name":"Late","days":1}""").status shouldBe 403
            }

            test("a managed user cannot move to another address of their own") {
                val (browser, user) = environment.signedIn(application, email("settled"), role = UserRole.USER)
                directory.put("$SCIM_USERS/$user", """{"active":true}""").status shouldBe 200

                browser.post("/api/email-change", """{"email":"private@home.test"}""").status shouldBe 409
                status(user) shouldNotBe "BLOCKED"
            }
        }
    })

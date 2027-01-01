package idp.app.admin

import idp.app.login.Browser
import idp.app.login.LoginEnvironment
import idp.app.login.PASSWORD
import idp.app.login.Reply
import idp.app.login.TestTenant
import idp.app.login.codeBody
import idp.app.login.invitationBody
import idp.app.login.text
import idp.app.login.totpCode
import idp.federation.TestSp
import idp.federation.application.FederationService
import idp.identity.application.IdentityService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.security.UserRole
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.collections.shouldNotContainAnyOf
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.ranges.shouldBeIn
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldBeEmpty
import io.kotest.matchers.string.shouldNotContain
import tools.jackson.databind.JsonNode
import java.time.Duration
import java.time.Instant
import java.util.UUID

private const val USERS = "/api/admin/users"
private const val ACTIVATION_LINKS = "/api/admin/users/activation-links"
private const val SPS = "/api/admin/service-providers"
private const val CONFIRM_RESET = "/api/password-reset/confirmation"
private const val FACTORS = "/api/account/factors"
private const val NEW_PASSWORD = "amber-falcon-gathers-slowly"
private const val REAUTHENTICATION = "access.reauthentication_required"
private const val INVITATION_ISSUED = "user.invitation_issued"
private const val RESET_ISSUED = "user.password_reset_issued"
private const val USERNAME_CHANGED = "user.username_changed"
private const val MANY = 100

private fun resetLink(id: UUID) = "$USERS/$id/reset-link"

private fun username(id: UUID) = "$USERS/$id/username"

class AdminAccessLinksApiTest :
    FunSpec({
        val environment = LoginEnvironment()
        val application = environment.start()
        val acme = environment.acme
        val globex = environment.globex

        afterSpec { application.close() }

        fun email(name: String) = "$name@${acme.host}"

        fun admin(name: String) = environment.signedIn(application, email(name))

        fun waiting(
            username: String,
            tenant: TestTenant = acme,
        ) = with(environment) { application.user(null, tenant, password = null, status = "INVITED", username = username) }

        fun active(
            username: String,
            tenant: TestTenant = acme,
        ) = with(environment) { application.user(null, tenant, username = username) }

        fun mailed(
            name: String,
            status: String = "ACTIVE",
        ) = with(environment) { application.user(email(name), status = status) }

        fun audit(actor: UUID) = with(environment) { application.audit() }.filter { it.actor == Actor.User(actor) }

        fun invitedEvents(user: UUID): Int =
            environment.sql.queryForObject(
                "SELECT count(*) FROM platform.outbox WHERE aggregate_id = ? AND event_type = 'user.invited'",
                Int::class.java,
                user,
            )!!

        fun tokens(table: String): Int = environment.sql.queryForObject("SELECT count(*) FROM ${acme.table(table)}", Int::class.java)!!

        fun Browser.activation(vararg users: UUID) = post(ACTIVATION_LINKS, usersBody(*users))

        fun Reply.links() = json().get("links").values()

        fun Reply.found() = json().get("users").values().map { UUID.fromString(it.text("id")) }

        fun Browser.card(user: UUID) = get("$USERS/$user").json()

        /** Postgres keeps microseconds, and the answer that issued [link] had them finer. */
        fun JsonNode.worksUntil(link: JsonNode) {
            val until = Instant.parse(link.text("expiresAt"))
            Instant.parse(text("linkUntil")) shouldBeIn until.minusMillis(1)..until.plusMillis(1)
        }

        fun Browser.accept(
            token: String,
            password: String = PASSWORD,
        ) = startFlow().let { flow -> flow to post("/api/flows/$flow/invitation", invitationBody(token, password)) }

        fun Browser.reset(
            token: String,
            password: String = NEW_PASSWORD,
        ) = post(CONFIRM_RESET, invitationBody(token, password))

        fun Browser.isSignedIn() = get(FACTORS).status == 200

        fun Reply.refusedForAge() {
            status shouldBe 403
            json().text("error") shouldBe "reauthentication_required"
        }

        test("an employee without an email gets in by a link, signs in with the username and gets back in after a forgotten password") {
            val (browser, admin) = admin("shift-lead")
            val before = Instant.now()

            val invited = browser.post(USERS, usernameInviteBody("00123", name = "Ada Lovelace"))
            invited.status shouldBe 201
            val user = UUID.fromString(invited.json().text("id"))
            invitedEvents(user) shouldBe 0
            val activation = browser.activation(user)
            activation.status shouldBe 200
            activation.headers()["cache-control"] shouldBe listOf("no-store")
            val link = activation.links().single()
            link.propertyNames().toSet() shouldBe setOf("userId", "username", "name", "token", "expiresAt")
            listOf("userId", "username", "name").map { link.text(it) } shouldBe listOf("$user", "00123", "Ada Lovelace")
            Instant.parse(link.text("expiresAt")) shouldBeIn before.plus(Duration.ofHours(72))..Instant.now().plus(Duration.ofHours(72))

            val phone = Browser(application)
            val (flow, accepted) = phone.accept(link.text("token"))
            accepted.json().text("step") shouldBe "COMPLETE"
            phone.complete(flow).status shouldBe 200
            phone.isSignedIn() shouldBe true
            Browser(application).loggedIn("00123").isSignedIn() shouldBe true

            val issued = browser.post(resetLink(user))
            issued.status shouldBe 200
            issued.headers()["cache-control"] shouldBe listOf("no-store")
            val reset = issued.json()
            listOf("userId", "username", "name").map { reset.text(it) } shouldBe listOf("$user", "00123", "Ada Lovelace")
            Instant.parse(reset.text("expiresAt")) shouldBeIn before.plus(Duration.ofHours(24))..Instant.now().plus(Duration.ofHours(24))
            Browser(application).reset(reset.text("token")).status shouldBe 204
            phone.isSignedIn() shouldBe false
            Browser(application).loggedIn("00123", NEW_PASSWORD).isSignedIn() shouldBe true

            val records = audit(admin).filter { it.target == AuditTarget.user(user) }
            records.map { it.action } shouldContainExactly listOf(RESET_ISSUED, INVITATION_ISSUED, "user.created")
            records.forEach { record -> "${record.details}".let { it shouldNotContain "00123" } }
        }

        context("an activation link") {
            test("voids the one before, and the card says until when the last works") {
                val (browser, _) = admin("second-link")
                val user = waiting("second-1")
                browser.card(user).get("linkUntil").isNull shouldBe true

                val first = browser.activation(user).links().single()
                val second = browser.activation(user).links().single()

                browser.card(user).worksUntil(second)
                Browser(application).accept(first.text("token")).second.status shouldBe 422
                Browser(application).accept(second.text("token")).second.status shouldBe 200
                browser.card(user).get("linkUntil").isNull shouldBe true
            }

            test("comes for a hundred at once, each with a record, or for nobody when one of them may not have it") {
                val (browser, admin) = admin("batch-issuer")
                val crowd = (1..MANY).map { waiting("crowd-$it") }
                val elsewhere = waiting("crowd-elsewhere", globex)
                val blocked = with(environment) { application.user(null, status = "BLOCKED", username = "crowd-blocked") }
                val before = tokens("invitations")

                mapOf(
                    "invited with an email" to (mailed("crowd-mailed", "INVITED") to 422),
                    "active" to (active("crowd-active") to 422),
                    "blocked" to (blocked to 422),
                    "unknown" to (UUID.randomUUID() to 404),
                    "of another tenant" to (elsewhere to 404),
                ).forEach { (kind, refused) ->
                    withClue(kind) {
                        val (user, status) = refused
                        val reply = browser.activation(*crowd.drop(1).toTypedArray(), user)
                        reply.status shouldBe status
                        reply.body.shouldBeEmpty()
                    }
                }
                tokens("invitations") shouldBe before
                audit(admin).map { it.action } shouldNotContain INVITATION_ISSUED

                val reply = browser.activation(*crowd.toTypedArray())

                reply.status shouldBe 200
                reply.links().map { UUID.fromString(it.text("userId")) }.toSet() shouldBe crowd.toSet()
                reply.links().map { it.text("token") }.toSet() shouldHaveSize MANY
                tokens("invitations") shouldBe before + MANY
                val issued = audit(admin).filter { it.action == INVITATION_ISSUED }
                issued.map { it.target }.toSet() shouldBe crowd.map { AuditTarget.user(it) }.toSet()
            }

            test("is not issued for an empty, a too large or a malformed list") {
                val (browser, admin) = admin("sloppy-issuer")
                val user = waiting("sloppy-1")

                listOf(
                    usersBody(),
                    usersBody(user, *Array(MANY) { UUID.randomUUID() }),
                    usersBody(user, user),
                    usersBody(user, null),
                    usersBody("x"),
                    "{}",
                    """{"userIds":["$user"],"hours":1000}""",
                ).forEach { withClue(it.take(100)) { browser.post(ACTIVATION_LINKS, it).status shouldBe 400 } }

                audit(admin).map { it.action } shouldNotContain INVITATION_ISSUED
            }

            test("needs a fresh login, and the refusal is audited") {
                val (browser, admin) = admin("aged-issuer")
                val user = waiting("aged-1")
                environment.age(admin)

                browser.activation(user).refusedForAge()

                browser.card(user).get("linkUntil").isNull shouldBe true
                audit(admin).map { it.action }.run {
                    shouldContain(REAUTHENTICATION)
                    shouldNotContain(INVITATION_ISSUED)
                }
            }
        }

        context("the list of who waits for a link") {
            test("holds the invited without an email until their link is issued, and nobody of another tenant") {
                val (browser, _) = admin("waiting-lister")
                val (first, second) = waiting("listed-1") to waiting("listed-2")
                val others = listOf(active("listed-3"), mailed("listed-mailed", "INVITED"), waiting("listed-elsewhere", globex))

                val waiting = browser.get("$USERS?activationLink=MISSING&limit=100")
                waiting.found() shouldContainAll listOf(first, second)
                waiting.found() shouldNotContainAnyOf others
                val total = waiting.json().get("total").asInt()
                val before = browser.get("$USERS?activationLink=LIVE&limit=1").json()
                browser.activation(first).status shouldBe 200

                val left = browser.get("$USERS?activationLink=MISSING&limit=100")
                left.found() shouldContain second
                left.found() shouldNotContain first
                left.json().get("total").asInt() shouldBe total - 1
                browser.get("$USERS?limit=100").found() shouldContain first
                browser.get("$USERS?activationLink=perhaps").status shouldBe 400

                val holding = browser.get("$USERS?activationLink=LIVE&limit=100")
                holding.found() shouldContain first
                holding.found() shouldNotContainAnyOf others + second
                holding.json().get("total").asInt() shouldBe before.get("total").asInt() + 1
                Browser(application).get("$USERS?activationLink=LIVE").status shouldBe 401
            }
        }

        context("a reset link") {
            test("voids the one before, and leaves the password and the sessions alone until it is used") {
                val (browser, _) = admin("second-reset")
                val user = active("forgetful-1")
                val phone = Browser(application).loggedIn("forgetful-1")

                val first = browser.post(resetLink(user)).json()
                val second = browser.post(resetLink(user)).json()

                phone.isSignedIn() shouldBe true
                browser.card(user).worksUntil(second)
                Browser(application).reset(first.text("token")).status shouldBe 422
                Browser(application).loggedIn("forgetful-1")
                Browser(application).reset(second.text("token")).status shouldBe 204
                phone.isSignedIn() shouldBe false
            }

            test("opens no session, and the login after it still asks for the second factor") {
                val browser = environment.signedIn(application, "guard@${globex.host}", globex).browser
                val user = active("guarded-1", globex)

                fun Browser.enrolled(): String {
                    val flow = identified("guarded-1").also { password(it).json().text("step") shouldBe "ENROLL_MFA" }
                    val secret = post("/api/flows/$flow/enrollment/totp").json().text("secret")
                    post("/api/flows/$flow/enrollment/totp/confirmation", codeBody(totpCode(secret))).status shouldBe 200
                    complete(flow).status shouldBe 200
                    return secret
                }
                val secret = Browser(application, globex.host).enrolled()
                val phone = Browser(application, globex.host)

                phone.reset(browser.post(resetLink(user)).json().text("token")).run {
                    status shouldBe 204
                    cookies().shouldBeEmpty()
                }

                phone.isSignedIn() shouldBe false
                val flow = phone.identified("guarded-1")
                phone.password(flow, NEW_PASSWORD).json().text("step") shouldBe "SECOND_FACTOR"
                phone.complete(flow).status shouldBe 409
                phone.post("/api/flows/$flow/totp", codeBody(totpCode(secret, shift = 1))).json().text("step") shouldBe "COMPLETE"
            }

            test("is refused for a user with an email, one who waits, a blocked one, one of another tenant and an unknown one") {
                val (browser, admin) = admin("refused-resetter")
                val blocked = active("reset-blocked").also { browser.post("$USERS/$it/block").status shouldBe 204 }
                val before = tokens("password_resets")

                listOf(mailed("reset-mailed"), waiting("reset-waiting"), blocked).forEach {
                    browser.post(resetLink(it)).run {
                        status shouldBe 422
                        body.shouldBeEmpty()
                    }
                }
                listOf(active("reset-elsewhere", globex), UUID.randomUUID()).forEach { browser.post(resetLink(it)).status shouldBe 404 }

                tokens("password_resets") shouldBe before
                audit(admin).map { it.action } shouldNotContain RESET_ISSUED
            }

            test("needs a fresh login, and the refusal is audited") {
                val (browser, admin) = admin("aged-reset-issuer")
                val user = active("aged-2")
                environment.age(admin)

                browser.post(resetLink(user)).refusedForAge()

                browser.card(user).get("linkUntil").isNull shouldBe true
                audit(admin).map { it.action }.run {
                    shouldContain(REAUTHENTICATION)
                    shouldNotContain(RESET_ISSUED)
                }
            }
        }

        context("inviting without an email") {
            test("takes both logins as well, mails the invitation then, and the search finds the user by either") {
                val (browser, _) = admin("both-inviter")

                val reply = browser.post(USERS, usernameInviteBody("Both-1", email("both"), " Bo "))

                reply.status shouldBe 201
                val id = UUID.fromString(reply.json().text("id"))
                invitedEvents(id) shouldBe 1
                listOf("both-1", " BOTH-1 ", email("both")).forEach {
                    browser.post("$USERS/search", searchBody(it)).found() shouldBe listOf(id)
                }
                browser.post("$USERS/search", searchBody("both")).found().shouldBeEmpty()
                browser.card(id).run {
                    listOf("email", "username", "name").map { text(it) } shouldBe listOf(email("both"), "Both-1", "Bo")
                    get("linkUntil").isNull shouldBe true
                }
                acme.acting { application.getBean(IdentityService::class.java).issueInvitation(id, Actor.System) }.shouldNotBeNull()
                browser.card(id).get("linkUntil").isNull shouldBe true
            }

            test("is refused for an admin, without any login, with a taken or a bad username and with a bad name, without a word why") {
                val (browser, admin) = admin("refused-username-inviter")
                waiting("taken-1")

                listOf(
                    usernameInviteBody("lead-1", role = UserRole.TENANT_ADMIN),
                    """{"role":"USER"}""",
                    """{"email":null,"username":null,"role":"USER"}""",
                    usernameInviteBody("TAKEN-1"),
                    usernameInviteBody("not a username"),
                    usernameInviteBody("someone@acme.test"),
                    usernameInviteBody(""),
                    usernameInviteBody("nameless-1", name = " "),
                ).forEach {
                    withClue(it) {
                        val reply = browser.post(USERS, it)
                        reply.status shouldBe 422
                        reply.body.shouldBeEmpty()
                    }
                }

                audit(admin).map { it.action } shouldNotContain "user.created"
            }

            test("is not sent again and makes no admin, for there is no mailbox") {
                val (browser, _) = admin("mailless-resender")
                val user = waiting("mailless-1")

                browser.post("$USERS/$user/invitation").status shouldBe 422
                browser.put("$USERS/$user/role", roleBody(UserRole.TENANT_ADMIN)).status shouldBe 422

                invitedEvents(user) shouldBe 0
                browser.card(user).text("role") shouldBe "USER"
            }
        }

        context("the card and the lists") {
            test("show a user without an email by the username") {
                val (browser, _) = admin("mailless-reader")
                val user = active("shown-1")

                val card = browser.card(user)
                val listed =
                    browser
                        .get("$USERS?limit=1")
                        .json()
                        .get("users")
                        .values()
                        .single()

                listOf(card, listed).forEach {
                    it.text("id") shouldBe "$user"
                    it.get("email").isNull shouldBe true
                    it.text("username") shouldBe "shown-1"
                }
            }

            test("the card says which services need an email") {
                val (browser, _) = admin("needs-reader")
                val user = active("needs-1")
                val federation = application.getBean(FederationService::class.java)
                val (wiki, mail) =
                    acme.acting {
                        listOf("Wiki", "Mail").map { name ->
                            val metadata = TestSp("https://${UUID.randomUUID()}.example/saml").metadata().toByteArray()
                            federation.registerServiceProvider(name, metadata, Actor.System).also {
                                federation.assign(it, listOf(user), Actor.System)
                            }
                        }
                    }
                val etag = browser.get("$SPS/$mail").header("ETag").shouldNotBeNull()
                browser.put("$SPS/$mail/settings", spSettingsBody(nameIdFormat = "EMAIL"), "If-Match", etag).status shouldBe 204

                browser
                    .card(user)
                    .get("serviceProviders")
                    .values()
                    .associate { it.text("id") to it.get("needsEmail").asBoolean() } shouldBe
                    mapOf("$wiki" to false, "$mail" to true)
            }
        }

        context("the username") {
            test("is given, changed and taken away by an admin, signs the user in, and is audited without its value") {
                val (browser, admin) = admin("namer")
                val user = mailed("named")

                browser.put(username(user), usernameBody("Named-1")).status shouldBe 204
                Browser(application).loggedIn("named-1").isSignedIn() shouldBe true
                browser.put(username(user), usernameBody("renamed-1")).status shouldBe 204
                Browser(application).run { password(identified("named-1")).status } shouldBe 422
                Browser(application).loggedIn("renamed-1").isSignedIn() shouldBe true
                browser.put(username(user), usernameBody(null)).status shouldBe 204

                browser.card(user).get("username").isNull shouldBe true
                Browser(application).run { password(identified("renamed-1")).status } shouldBe 422
                Browser(application).loggedIn(email("named")).isSignedIn() shouldBe true
                val records = audit(admin).filter { it.action == USERNAME_CHANGED }
                records.map { it.target } shouldBe List(3) { AuditTarget.user(user) }
                records.forEach {
                    it.details
                        .orEmpty()
                        .keys
                        .shouldBeEmpty()
                }
            }

            test("is refused when taken, malformed or the only login, and stays as it was") {
                val (browser, admin) = admin("refused-namer")
                val user = active("only-1")
                active("only-2")

                listOf(usernameBody("ONLY-2"), usernameBody("two words"), usernameBody("a@b.test"), usernameBody(""), usernameBody(null))
                    .forEach {
                        withClue(it) {
                            val reply = browser.put(username(user), it)
                            reply.status shouldBe 422
                            reply.body.shouldBeEmpty()
                        }
                    }
                listOf("{}", """{"username":"only-3","email":"x@acme.test"}""").forEach {
                    browser.put(username(user), it).status shouldBe 400
                }

                browser.card(user).text("username") shouldBe "only-1"
                audit(admin).map { it.action } shouldNotContain USERNAME_CHANGED
            }

            test("does not go when the body leaves it out") {
                val (browser, _) = admin("vague-namer")
                val user = mailed("vaguely-named")
                browser.put(username(user), usernameBody("vague-1")).status shouldBe 204

                browser.put(username(user), "{}").status shouldBe 400

                browser.card(user).text("username") shouldBe "vague-1"
            }

            test("of a managed user is left to the directory, and one of another tenant is not found") {
                val (browser, _) = admin("managed-namer")
                val managed = mailed("managed").also { environment.manage(it) }
                val elsewhere = active("elsewhere-1", globex)

                browser.put(username(managed), usernameBody("managed-1")).status shouldBe 409
                browser.put(username(elsewhere), usernameBody("elsewhere-2")).status shouldBe 404

                browser.card(managed).get("username").isNull shouldBe true
                globex.acting { application.getBean(IdentityService::class.java).loginsOf(elsewhere) }?.username shouldBe "elsewhere-1"
            }

            test("needs a fresh login, and the refusal is audited") {
                val (browser, admin) = admin("aged-namer")
                val user = active("aged-3")
                environment.age(admin)

                browser.put(username(user), usernameBody("aged-4")).refusedForAge()

                browser.card(user).text("username") shouldBe "aged-3"
                audit(admin).map { it.action } shouldContain REAUTHENTICATION
            }
        }
    })

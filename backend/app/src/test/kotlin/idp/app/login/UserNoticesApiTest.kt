package idp.app.login

import idp.identity.application.AccessLinkService
import idp.identity.application.IdentityService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditTarget
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import tools.jackson.databind.JsonNode
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

private const val CONFIRMATION = "/api/account/notices/confirmation"
private const val CONFIRM_RESET = "/api/password-reset/confirmation"
private const val NEW_PASSWORD = "silver-heron-crosses-slowly"
private const val CONFIRMED = "user.notices_confirmed"
private const val TOO_MANY = 26
private val HOLD: Duration = Duration.ofMinutes(15)

private fun confirmationBody(ids: List<Any?>) = ids.joinToString(",", """{"ids":[""", "]}") { it?.let { id -> "\"$id\"" } ?: "null" }

class UserNoticesApiTest :
    FunSpec({
        val environment = LoginEnvironment()
        val application = environment.start()
        val sql = environment.sql
        val notices = environment.acme.table("user_notices")
        val identity = application.getBean(IdentityService::class.java)
        val links = application.getBean(AccessLinkService::class.java)

        afterSpec { application.close() }

        fun withoutEmail(username: String): UUID = with(environment) { application.user(email = null, username = username) }

        fun resetPassword(user: UUID) {
            val token = environment.acme.acting { links.issueReset(user, Actor.System) }.token
            Browser(application).post(CONFIRM_RESET, invitationBody(token, PASSWORD)).status shouldBe 204
        }

        fun resetMfa(user: UUID) = environment.acme.acting { identity.resetMfa(user, Actor.System) }

        /** Moves what happened to [user] into the past, by the clock of the test, which the application reads too. */
        fun happened(
            user: UUID,
            ago: Duration = HOLD.plusMinutes(1),
        ): Instant {
            val moment = Instant.now().minus(ago).truncatedTo(ChronoUnit.MILLIS)
            sql.update("UPDATE $notices SET occurred_at = ? WHERE user_id = ?", Timestamp.from(moment), user)
            return moment
        }

        fun Browser.login(
            username: String,
            password: String = PASSWORD,
        ): List<JsonNode> {
            val flow = identified(username)
            password(flow, password).status shouldBe 200
            val completed = complete(flow)
            completed.status shouldBe 200
            return completed
                .json()
                .get("notices")
                .values()
                .toList()
        }

        fun List<JsonNode>.kinds() = map { it.text("kind") }

        fun List<JsonNode>.ids() = map { it.text("id") }

        fun audit(user: UUID) =
            with(environment) { application.audit() }.filter { it.action == CONFIRMED && it.target == AuditTarget.user(user) }

        test("a login shows what changed and when, until the user confirms it") {
            val user = withoutEmail("told-7")
            resetPassword(user)
            val occurredAt = happened(user)

            val shown = Browser(application).login("told-7").single()
            shown.text("kind") shouldBe "PASSWORD_RESET"
            Instant.parse(shown.text("occurredAt")) shouldBe occurredAt

            val browser = Browser(application)
            val again = browser.login("told-7")
            again.ids() shouldBe listOf(shown.text("id"))
            browser.post(CONFIRMATION, confirmationBody(again.ids())).status shouldBe 204

            Browser(application).login("told-7").shouldBeEmpty()
            val record = audit(user).single()
            record.actor shouldBe Actor.User(user)
            record.details.shouldNotBeNull() shouldBe mapOf("notices" to "PASSWORD_RESET")
            browser.post(CONFIRMATION, confirmationBody(again.ids())).status shouldBe 204
            audit(user).size shouldBe 1
        }

        test("the login right after a new password says nothing of it, a later one does") {
            val user = withoutEmail("resets-7")
            resetPassword(user)

            Browser(application).login("resets-7").shouldBeEmpty()

            happened(user, ago = HOLD.plusSeconds(1))
            Browser(application).login("resets-7").kinds() shouldBe listOf("PASSWORD_RESET")
        }

        test("a factor that a login or the account added is told, a passkey of another device too") {
            val user = withoutEmail("adds-7")
            val browser = Browser(application).loggedIn("adds-7")
            val secret = browser.post("/api/account/totp").json().text("secret")
            browser.post("/api/account/totp/confirmation", codeBody(totpCode(secret))).status shouldBe 200
            val proof = tokenBody(browser.post("/api/account/device-code").json().text("token"))
            val options = Browser(application).post("/api/device/passkey/options", proof).json().get("options")
            val added = Browser(application).post("/api/device/passkey", devicePasskeyBody(proof, PasskeyDevice().attestation(options)))
            added.status shouldBe 200
            resetMfa(user)
            happened(user)

            Browser(application).login("adds-7").kinds().shouldContainExactlyInAnyOrder("TOTP_ADDED", "PASSKEY_ADDED", "MFA_RESET")
        }

        test("an address that was added is told at the next login, although mails reach the user from then on") {
            val user = withoutEmail("adds-email-7")
            environment.acme.acting {
                identity.requestEmailChange(user, "adds.email@acme.test", Actor.User(user))
                identity.confirmEmailChange(checkNotNull(identity.issueEmailChange(user, Actor.System)))
            }
            happened(user)

            Browser(application).login("adds.email@acme.test").kinds() shouldBe listOf("EMAIL_ADDED")
        }

        test("a user with an email reads of nothing") {
            val user = with(environment) { application.user("mailed@acme.test") }
            val token = environment.acme.acting { identity.issuePasswordReset(user, Actor.System) }.shouldNotBeNull()
            Browser(application).post(CONFIRM_RESET, invitationBody(token, NEW_PASSWORD)).status shouldBe 204
            resetMfa(user)

            sql.queryForObject("SELECT count(*) FROM $notices WHERE user_id = ?", Int::class.java, user) shouldBe 0
            Browser(application).login("mailed@acme.test", NEW_PASSWORD).shouldBeEmpty()
        }

        test("a flow that only goes on from the session is no login, and shows nothing") {
            val user = withoutEmail("continues-7")
            resetMfa(user)
            happened(user)
            val browser = Browser(application)
            browser.login("continues-7").kinds() shouldBe listOf("MFA_RESET")

            val completed = browser.complete(browser.startFlow())

            completed.status shouldBe 200
            completed
                .json()
                .get("notices")
                .values()
                .toList()
                .shouldBeEmpty()
        }

        test("nobody confirms the notices of somebody else, and one that came meanwhile stays") {
            val owner = withoutEmail("owner-7")
            withoutEmail("stranger-7")
            resetMfa(owner)
            happened(owner)
            val browser = Browser(application)
            val shown = browser.login("owner-7")
            resetMfa(owner)

            Browser(application).loggedIn("stranger-7").post(CONFIRMATION, confirmationBody(shown.ids())).status shouldBe 204
            Browser(application).login("owner-7").ids() shouldBe shown.ids()

            browser.post(CONFIRMATION, confirmationBody(shown.ids())).status shouldBe 204
            happened(owner)
            val later = Browser(application).login("owner-7")
            later.kinds() shouldBe listOf("MFA_RESET")
            later.ids() shouldBe later.ids() - shown.ids().toSet()
        }

        test("confirming needs the session, its CSRF token and a fresh login, and a refusal keeps the notice") {
            val user = withoutEmail("guarded-7")
            resetMfa(user)
            happened(user)
            val browser = Browser(application)
            val body = confirmationBody(browser.login("guarded-7").ids())

            Browser(application).post(CONFIRMATION, body).status shouldBe 401
            browser.post(CONFIRMATION, body, echoCsrf = false).status shouldBe 403
            sql.update(
                "UPDATE ${environment.acme.table("sso_sessions")} SET authenticated_at = ? WHERE user_id = ?",
                Timestamp.from(Instant.now().minus(Duration.ofMinutes(11))),
                user,
            )
            val aged = browser.post(CONFIRMATION, body)

            aged.status shouldBe 403
            aged.json().text("error") shouldBe "reauthentication_required"
            with(environment) { application.audit() }.map { it.action } shouldContain "access.reauthentication_required"
            Browser(application).login("guarded-7").kinds() shouldBe listOf("MFA_RESET")
        }

        test("a body without ids, with a repeated, an empty or too many of them answers 400") {
            withoutEmail("malformed-7")
            val browser = Browser(application).loggedIn("malformed-7")
            val id = UUID.randomUUID()

            listOf(
                "{}",
                confirmationBody(emptyList()),
                confirmationBody(listOf(null)),
                confirmationBody(listOf("nonsense")),
                confirmationBody(listOf(id, id)),
                confirmationBody(List(TOO_MANY) { UUID.randomUUID() }),
            ).forEach { browser.post(CONFIRMATION, it).status shouldBe 400 }
            browser.post(CONFIRMATION, confirmationBody(List(TOO_MANY - 1) { UUID.randomUUID() })).status shouldBe 204
        }
    })

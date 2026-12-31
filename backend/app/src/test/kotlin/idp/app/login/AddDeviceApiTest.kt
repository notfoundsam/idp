package idp.app.login

import idp.authentication.application.SessionCookie
import idp.identity.application.IdentityService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditTarget
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldBeEmpty
import io.kotest.matchers.string.shouldMatch
import tools.jackson.databind.JsonNode
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.UUID

private const val DEVICE_CODE = "/api/account/device-code"
private const val OPTIONS = "/api/device/passkey/options"
private const val PASSKEY = "/api/device/passkey"
private const val CODES = 10
private const val REGISTERED = "user.passkey_registered"

class AddDeviceApiTest :
    FunSpec({
        val environment = LoginEnvironment()
        val application = environment.start()
        val identity = application.getBean(IdentityService::class.java)

        afterSpec { application.close() }

        fun email(name: String) = "$name@acme.test"

        /** A user with a password alone at `acme`, and what their signed-in browser gets for a new device. */
        fun invited(name: String): Triple<UUID, Browser, JsonNode> {
            val user = with(environment) { application.user(email(name)) }
            val browser = Browser(application).loggedIn(email(name))
            return Triple(user, browser, browser.issue())
        }

        fun audit() = with(environment) { application.audit() }

        fun registered(user: UUID) = audit().filter { it.action == REGISTERED && it.target == AuditTarget.user(user) }

        fun Browser.add(
            proof: String,
            device: PasskeyDevice = PasskeyDevice(),
        ): Reply {
            val begun = post(OPTIONS, proof).also { it.status shouldBe 200 }.json()
            return post(PASSKEY, devicePasskeyBody(proof, device.attestation(begun.get("options"))))
        }

        fun refused(reply: Reply) {
            reply.status shouldBe 422
            reply.body.shouldBeEmpty()
        }

        test("the link lets a new device register a passkey, which signs it in, and the code opens no session itself") {
            val (user, _, issued) = invited("scans")
            val device = PasskeyDevice()
            val phone = Browser(application)

            val begun = phone.post(OPTIONS, tokenBody(issued.text("token"))).json()
            begun.text("login") shouldBe email("scans")
            begun.get("options").text("rpId") shouldBe ACME
            val added = phone.add(tokenBody(issued.text("token")), device)

            added.status shouldBe 200
            added.json().strings("recoveryCodes") shouldHaveSize CODES
            phone.cookies.keys shouldNotContain SessionCookie.NAME
            val record = registered(user).single()
            record.actor shouldBe Actor.User(user)
            record.details shouldBe mapOf("with" to "device_code")
            val flow = phone.startFlow()
            val login = phone.post("/api/flows/$flow/passkey/options").json()
            phone.post("/api/flows/$flow/passkey", device.assertion(login)).json().text("step") shouldBe "COMPLETE"
        }

        test("the login and the code do the same, whatever the case and the separators") {
            val (user, _, issued) = invited("types")
            val code = issued.text("code")
            code shouldMatch Regex("[A-Z2-7]{5}-[A-Z2-7]{5}")

            val typed = typedCodeBody(" ${email("types").uppercase()}", code.replace("-", " ").lowercase())

            Browser(application).add(typed).status shouldBe 200
            registered(user) shouldHaveSize 1
        }

        test("the username and the code do the same, and name the passkey of a user without an email") {
            val alone = with(environment) { application.user(email = null, username = "Floor-0042") }
            val both = with(environment) { application.user(email("has-both"), username = "floor-0043") }

            listOf(
                Triple(alone, "Floor-0042", "floor-0042"),
                Triple(both, email("has-both"), "FLOOR-0043"),
            ).forEach { (user, shown, typed) ->
                val code = Browser(application).loggedIn(typed).issue().text("code")
                val proof = typedCodeBody(typed, code)

                Browser(application).post(OPTIONS, proof).json().text("login") shouldBe shown
                Browser(application).add(proof).status shouldBe 200
                registered(user) shouldHaveSize 1
            }
        }

        test("a device added later keeps the recovery codes of the user") {
            val (_, browser, issued) = invited("adds-two")
            Browser(application).add(tokenBody(issued.text("token"))).status shouldBe 200

            val second = Browser(application).add(tokenBody(browser.issue().text("token")))

            second.json().strings("recoveryCodes").shouldBeEmpty()
        }

        test("a code works once, in either of its forms") {
            val (user, _, issued) = invited("reuses")
            Browser(application).add(tokenBody(issued.text("token"))).status shouldBe 200

            refused(Browser(application).post(OPTIONS, tokenBody(issued.text("token"))))
            refused(Browser(application).post(OPTIONS, typedCodeBody(email("reuses"), issued.text("code"))))

            registered(user) shouldHaveSize 1
        }

        test("a passkey that does not verify keeps the code, so the device can try again") {
            val (user, _, issued) = invited("garbles")
            val proof = tokenBody(issued.text("token"))
            val phone = Browser(application)
            phone.post(OPTIONS, proof).status shouldBe 200

            refused(phone.post(PASSKEY, devicePasskeyBody(proof, """{"attestationObject":"AAAA","clientDataJson":"AAAA"}""")))

            registered(user).shouldBeEmpty()
            phone.add(proof).status shouldBe 200
        }

        test("a wrong code, a code of someone else and a login nobody has get one answer, and each refusal is recorded without them") {
            val (_, _, mine) = invited("guessed")
            invited("guesses")
            val before = audit().count { it.action == "recovery.token_refused" }

            val replies =
                listOf(
                    tokenBody("made-up"),
                    tokenBody(mine.text("code")),
                    typedCodeBody(email("guessed"), "AAAAA-AAAAA"),
                    typedCodeBody(email("guesses"), mine.text("code")),
                    typedCodeBody(email("nobody-here"), mine.text("code")),
                    typedCodeBody("nobody-7", mine.text("code")),
                ).map { Browser(application).post(OPTIONS, it) }

            replies.forEach(::refused)
            val recorded = audit().filter { it.action == "recovery.token_refused" }
            recorded shouldHaveSize before + replies.size
            recorded.filter { it.details == mapOf("kind" to "device_code") }.forEach { it.target shouldBe null }
        }

        test("a code of another tenant is refused") {
            val (_, _, issued) = invited("stays-home")

            refused(Browser(application, GLOBEX).post(OPTIONS, tokenBody(issued.text("token"))))
        }

        test("a code runs out, a newer one cancels it, and so does a new password") {
            val (user, browser, first) = invited("cancels")
            val second = browser.issue()
            refused(Browser(application).post(OPTIONS, tokenBody(first.text("token"))))
            Browser(application).post(OPTIONS, tokenBody(second.text("token"))).status shouldBe 200

            environment.sql.update(
                "UPDATE ${environment.acme.table("device_codes")} SET expires_at = ? WHERE user_id = ?",
                Timestamp.from(Instant.now().minus(Duration.ofSeconds(1))),
                user,
            )
            refused(Browser(application).post(OPTIONS, tokenBody(second.text("token"))))

            val third = browser.issue()
            val change = """{"currentPassword":"$PASSWORD","newPassword":"amber-falcon-gathers-slowly"}"""
            browser.post("/api/account/password", change).status shouldBe 204
            refused(Browser(application).post(OPTIONS, tokenBody(third.text("token"))))
        }

        test("a reset of the factors by an admin cancels a code, and a blocked user gets no further with one") {
            val (reset, _, cancelled) = invited("resets")
            environment.acme.acting { identity.resetMfa(reset, Actor.System) }
            refused(Browser(application).post(OPTIONS, tokenBody(cancelled.text("token"))))

            val (blocked, _, issued) = invited("blocked")
            val proof = tokenBody(issued.text("token"))
            val phone = Browser(application)
            val begun = phone.post(OPTIONS, proof).json()
            environment.acme.acting { identity.block(blocked, Actor.System) }

            refused(phone.post(OPTIONS, proof))
            refused(phone.post(PASSKEY, devicePasskeyBody(proof, PasskeyDevice().attestation(begun.get("options")))))
            registered(blocked).shouldBeEmpty()
        }

        test("a proof that is neither a token nor a login with a code answers 400") {
            listOf("{}", loginBody(email("half")), codeBody("AAAAA-AAAAA"), """{"token":"a","login":"b","code":"c"}""").forEach {
                Browser(application).post(OPTIONS, it).status shouldBe 400
            }
        }
    })

private fun Browser.issue(): JsonNode = post(DEVICE_CODE).also { it.status shouldBe 200 }.json()

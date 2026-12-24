package idp.app.login

import idp.authentication.application.DeviceCookie
import idp.authentication.application.SessionCookie
import idp.sharedkernel.audit.AuditTarget
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldBeEmpty
import java.security.SecureRandom
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID

private const val CAPPED_FAILURES = 40
private val random = SecureRandom()

private fun email(name: String) = "$name@acme.test"

private fun deviceToken(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))

class DeviceDelayApiTest :
    FunSpec({
        val environment = LoginEnvironment()
        val application = environment.start()
        val sql = environment.sql

        afterSpec { application.close() }

        fun user(
            name: String,
            tenant: TestTenant = environment.acme,
        ): UUID = with(environment) { application.user(email(name), tenant) }

        fun refused(reply: Reply) {
            reply.status shouldBe 422
            reply.body.shouldBeEmpty()
        }

        fun failures(
            user: UUID,
            tenant: TestTenant = environment.acme,
        ) = with(environment) { application.audit(tenant) }.filter { it.action == "login.failed" && it.target == AuditTarget.user(user) }

        /** A browser of `acme` whose device cookie is trusted for [user], written directly. */
        fun trustedBrowser(user: UUID): Pair<Browser, ByteArray> {
            val token = deviceToken()
            val hash = environment.trustDevice(user, hash = sha256(token))
            return Browser(application, ACME).apply { cookies[DeviceCookie.NAME] = token } to hash
        }

        fun device(
            user: UUID,
            hash: ByteArray,
            tenant: TestTenant = environment.acme,
        ): Map<String, Any?> =
            sql.queryForMap("SELECT * FROM ${tenant.table("trusted_devices")} WHERE user_id = ? AND token_hash = ?", user, hash)

        /** Holds the shared delay at its cap, as an attacker who keeps guessing does. Times come from the clock of the test. */
        fun capShared(
            table: String,
            user: UUID,
        ) {
            sql.update(
                "UPDATE $table SET failed_attempts = ?, next_attempt_at = ? WHERE user_id = ?",
                CAPPED_FAILURES,
                Timestamp.from(Instant.now().plus(Duration.ofMinutes(15))),
                user,
            )
        }

        context("the password") {
            test("an attacker holds the shared delay at its cap while the victim's trusted device logs in") {
                val victim = user("victim")
                val attacker = Browser(application, ACME)
                repeat(4) { refused(attacker.password(attacker.identified(email("victim")), WRONG_PASSWORD)) }
                capShared(environment.acme.table("password_credentials"), victim)
                val (trusted, hash) = trustedBrowser(victim)

                val flow = trusted.identified(email("victim"))
                trusted.password(flow).status shouldBe 200
                trusted.complete(flow).status shouldBe 200

                environment.failedAttempts(victim) shouldBe CAPPED_FAILURES
                device(victim, hash)["password_failed_attempts"] shouldBe 0
                refused(attacker.password(attacker.identified(email("victim"))))
            }

            test("a failing trusted device gets its own delay, and its refusals read like a wrong password") {
                val victim = user("own-delay")
                val (trusted, hash) = trustedBrowser(victim)

                repeat(4) { refused(trusted.password(trusted.identified(email("own-delay")), WRONG_PASSWORD)) }

                val row = device(victim, hash)
                row["password_failed_attempts"] shouldBe 4
                row["password_next_attempt_at"].shouldNotBeNull()
                environment.failedAttempts(victim) shouldBe 0
                failures(victim) shouldHaveSize 4
                failures(victim).forEach { it.details.shouldNotBeNull()["factor"] shouldBe "PASSWORD" }
                Browser(application, ACME).loggedIn(email("own-delay"))
            }

            test("a delayed trusted device refuses even the right password, like a wrong one") {
                val victim = user("delayed-device")
                val (trusted, hash) = trustedBrowser(victim)
                sql.update(
                    "UPDATE ${environment.acme.table("trusted_devices")} SET password_failed_attempts = 6, " +
                        "password_next_attempt_at = ? WHERE token_hash = ?",
                    Timestamp.from(Instant.now().plus(Duration.ofHours(1))),
                    hash,
                )

                refused(trusted.password(trusted.identified(email("delayed-device"))))

                device(victim, hash)["password_failed_attempts"] shouldBe 6
                failures(victim) shouldHaveSize 1
                environment.failedAttempts(victim) shouldBe 0
            }

            test("a right password clears the delay of the device") {
                val victim = user("clears")
                val (trusted, hash) = trustedBrowser(victim)
                repeat(2) { refused(trusted.password(trusted.identified(email("clears")), WRONG_PASSWORD)) }

                trusted.loggedIn(email("clears"))

                device(victim, hash)["password_failed_attempts"] shouldBe 0
            }

            test("one user's trusted device falls on the shared counter for another user") {
                val owner = user("owner")
                val other = user("other")
                val (browser, hash) = trustedBrowser(owner)

                refused(browser.password(browser.identified(email("other")), WRONG_PASSWORD))

                environment.failedAttempts(other) shouldBe 1
                device(owner, hash)["password_failed_attempts"] shouldBe 0
            }

            test("an expired device counts on the shared counter") {
                val victim = user("expired-device")
                val (trusted, hash) = trustedBrowser(victim)
                sql.update(
                    "UPDATE ${environment.acme.table("trusted_devices")} SET expires_at = ? WHERE token_hash = ?",
                    Timestamp.from(Instant.now().minusSeconds(1)),
                    hash,
                )

                refused(trusted.password(trusted.identified(email("expired-device")), WRONG_PASSWORD))

                environment.failedAttempts(victim) shouldBe 1
                device(victim, hash)["password_failed_attempts"] shouldBe 0
            }
        }

        context("TOTP") {
            /**
             * A user of `globex` who enrolls TOTP in [browser]. A login that enrolls trusts no device, so the browser is then marked as
             * a later login with that TOTP would mark it.
             */
            fun enrolled(
                name: String,
                browser: Browser,
            ): Pair<UUID, String> {
                val user = user(name, environment.globex)
                val flow = browser.identified(email(name))
                browser.password(flow).json().text("step") shouldBe "ENROLL_MFA"
                val secret = browser.post("/api/flows/$flow/enrollment/totp").json().text("secret")
                browser.post("/api/flows/$flow/enrollment/totp/confirmation", codeBody(totpCode(secret))).status shouldBe 200
                browser.complete(flow).status shouldBe 200
                browser.cookies.remove(SessionCookie.NAME)
                browser.cookies.keys shouldNotContain DeviceCookie.NAME
                val token = deviceToken()
                environment.trustDevice(user, environment.globex, sha256(token))
                browser.cookies[DeviceCookie.NAME] = token
                return user to secret
            }

            fun totpCredential(user: UUID): Map<String, Any?> =
                sql.queryForMap("SELECT * FROM ${environment.globex.table("totp_credentials")} WHERE user_id = ?", user)

            fun Browser.atTotp(name: String): String = identified(email(name)).also { password(it).status shouldBe 200 }

            test("an attacker at the shared TOTP delay does not delay the victim's trusted device, whose success clears its own count") {
                val browser = Browser(application, GLOBEX)
                val (victim, secret) = enrolled("totp-victim", browser)
                val hash = sha256(browser.cookies.getValue(DeviceCookie.NAME))
                capShared(environment.globex.table("totp_credentials"), victim)

                val flow = browser.atTotp("totp-victim")
                refused(browser.post("/api/flows/$flow/totp", codeBody(totpCode(secret, shift = 5))))
                device(victim, hash, environment.globex)["totp_failed_attempts"] shouldBe 1
                browser.post("/api/flows/$flow/totp", codeBody(totpCode(secret, shift = 1))).status shouldBe 200
                browser.complete(flow).status shouldBe 200

                totpCredential(victim)["failed_attempts"] shouldBe CAPPED_FAILURES
                val row = device(victim, hash, environment.globex)
                row["totp_failed_attempts"] shouldBe 0
                row["totp_next_attempt_at"].shouldBeNull()
            }

            test("password and TOTP count apart on the device") {
                val browser = Browser(application, GLOBEX)
                val (victim, secret) = enrolled("totp-apart", browser)
                val hash = sha256(browser.cookies.getValue(DeviceCookie.NAME))

                val flow = browser.atTotp("totp-apart")
                refused(browser.post("/api/flows/$flow/totp", codeBody(totpCode(secret, shift = 5))))
                refused(browser.post("/api/flows/$flow/totp", codeBody(totpCode(secret, shift = 6))))

                val row = device(victim, hash, environment.globex)
                row["totp_failed_attempts"] shouldBe 2
                row["password_failed_attempts"] shouldBe 0
                row["totp_next_attempt_at"].shouldBeNull()
                totpCredential(victim)["failed_attempts"] shouldBe 0
                failures(victim, environment.globex).map { it.details.shouldNotBeNull()["factor"] } shouldBe listOf("TOTP", "TOTP")
            }
        }
    })

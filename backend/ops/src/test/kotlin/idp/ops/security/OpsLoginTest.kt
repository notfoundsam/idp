package idp.ops.security

import idp.ops.CSRF_COOKIE
import idp.ops.OPS_HOST
import idp.ops.OperatorPasskey
import idp.ops.OpsClient
import idp.ops.OpsEnvironment
import idp.ops.SESSION_COOKIE
import idp.sharedkernel.testing.ConsoleCapture
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.time.Duration
import java.util.UUID

private const val DISPLAY_NAME = "Lin Login"
private const val ENROLLING_NAME = "Eno Enrolling"

class OpsLoginTest :
    FunSpec({
        val environment = OpsEnvironment()
        val application = environment.start()
        val port = application.environment.getProperty("local.server.port")
        val sql = environment.sql

        afterSpec { application.close() }

        beforeTest {
            environment.clock.offset = Duration.ZERO
            sql.update("DELETE FROM platform.operator_audit")
        }

        fun browser() = OpsClient(port)

        fun email() = "${UUID.randomUUID()}@platform.example"

        /** An operator who enrolled the passkey of the browser and logged in with it. */
        fun signedIn(displayName: String = email()): OpsClient = environment.signedIn(port, email(), displayName)

        fun OpsClient.signedIn(): Boolean = get("/api/session").status == 200

        /** Only an operator session reaches the bus, which finds no such tenant. */
        fun OpsClient.actsAsOperator(): Boolean = get("/api/tenants/${UUID.randomUUID()}").status == 404

        fun actions() = environment.audit().map { it["action"] to it["actor"] }

        fun refusalReasons() =
            environment
                .audit()
                .filter { it["action"] == "operator.login_refused" }
                .map { Regex(""""reason": "([a-z_]+)"""").find(it["details"].toString())?.groupValues?.get(1) }

        context("a login") {
            test("with an enrolled passkey opens a session under a new id, names the operator, and is recorded") {
                val operator = environment.invite(email(), DISPLAY_NAME)
                val browser = browser()
                browser.enrol(operator.token).status shouldBe 204
                val options = browser.post("/api/session/options")
                val before = browser.cookies[SESSION_COOKIE].shouldNotBeNull()
                sql.update("DELETE FROM platform.operator_audit")

                val answer = browser.post("/api/session", browser.passkey.assertion(options.json()))

                answer.status shouldBe 200
                answer.json().get("id").asString() shouldBe operator.id.toString()
                answer.json().get("displayName").asString() shouldBe DISPLAY_NAME
                options.json().get("rpId").asString() shouldBe OPS_HOST
                options.json().get("userVerification").asString() shouldBe "required"
                browser.cookies[SESSION_COOKIE] shouldNotBe before
                browser.cookies[CSRF_COOKIE].shouldNotBeNull()
                answer.cookie(CSRF_COOKIE).shouldNotBeNull().run {
                    this shouldContain "; Path=/"
                    this shouldContain "; Secure"
                    this shouldNotContain "Domain="
                }
                browser
                    .get("/api/session")
                    .json()
                    .get("displayName")
                    .asString() shouldBe DISPLAY_NAME
                actions().shouldContainExactly("operator.logged_in" to operator.id.toString())
                environment.audit().single()["details"].toString() shouldContain "\"target\": \"operator:${operator.id}\""
            }

            test("acts as the operator under its id") {
                val operator = signedIn()

                operator.submit()

                environment.audit().last()["actor"] shouldBe operator.operator.toString()
            }

            test("with a passkey nobody enrolled is refused, recorded as unknown, and opens no session") {
                val stranger = browser()
                val token = environment.invite(email()).token
                stranger.passkey.attestation(token, stranger.post("/api/enrolment/options", """{"token":"$token"}""").json())
                sql.update("DELETE FROM platform.operator_audit")

                stranger.login().status shouldBe 422

                stranger.signedIn() shouldBe false
                actions().shouldContainExactly("operator.login_refused" to "anonymous")
                refusalReasons() shouldBe listOf("unknown_credential")
            }

            test("with an assertion made at another host is refused and recorded") {
                val operator = signedIn()
                val again = OpsClient(port)
                sql.update("DELETE FROM platform.operator_audit")

                again.login(operator.passkey.movedTo("https://acme.idp.test")).status shouldBe 422

                again.signedIn() shouldBe false
                refusalReasons() shouldBe listOf("invalid_assertion")
            }

            test("is impossible with a passkey enrolled at another host, which enrolment refuses") {
                val operator = environment.invite(email())
                val elsewhere = OperatorPasskey("https://acme.idp.test")
                val browser = browser()

                browser.enrol(operator.token, device = elsewhere).status shouldBe 422

                browser.enrol(operator.token).status shouldBe 204
            }

            test("whose counter went back is refused and recorded") {
                val operator = signedIn()
                sql.update("UPDATE platform.operator_passkeys SET sign_count = 1000000 WHERE operator_id = ?", operator.operator)
                val again = OpsClient(port)
                sql.update("DELETE FROM platform.operator_audit")

                again.login(operator.passkey).status shouldBe 422

                again.signedIn() shouldBe false
                refusalReasons() shouldBe listOf("counter_regressed")
            }

            test("after its challenge expired is refused") {
                val operator = signedIn()
                val again = OpsClient(port)
                val options = again.post("/api/session/options")
                environment.clock.offset = Duration.ofMinutes(6)
                sql.update("DELETE FROM platform.operator_audit")

                again.post("/api/session", operator.passkey.assertion(options.json())).status shouldBe 422

                again.signedIn() shouldBe false
                refusalReasons() shouldBe listOf("invalid_assertion")
            }

            test("answers its challenge once, and a replay is refused") {
                val operator = signedIn()
                val again = OpsClient(port)
                val assertion = operator.passkey.assertion(again.post("/api/session/options").json())
                again.post("/api/session", assertion).status shouldBe 200
                val replay = OpsClient(port)
                replay.post("/api/session/options")

                replay.post("/api/session", assertion).status shouldBe 422
                OpsClient(port).post("/api/session", assertion).status shouldBe 422
                replay.signedIn() shouldBe false
            }

            test("with a malformed field answers 400") {
                browser()
                    .post(
                        "/api/session",
                        """{"credentialId":"!","authenticatorData":"","clientDataJson":"","signature":""}""",
                    ).status shouldBe
                    400
                browser().post("/api/session", "{}").status shouldBe 400
            }

            test("of an operator who is invited again, or removed, is refused") {
                val reenrolled = signedIn()
                val removed = signedIn()
                environment.reenrol(reenrolled.operator)
                sql.update("UPDATE platform.operators SET status = 'REMOVED' WHERE id = ?", removed.operator)
                sql.update("DELETE FROM platform.operator_audit")

                OpsClient(port).login(reenrolled.passkey).status shouldBe 422
                OpsClient(port).login(removed.passkey).status shouldBe 422

                refusalReasons() shouldBe listOf("unknown_credential", "not_active")
            }
        }

        context("a session") {
            test("ends with 401 once its operator is removed, and the next call is anonymous") {
                val operator = signedIn()
                operator.actsAsOperator() shouldBe true

                sql.update("UPDATE platform.operators SET status = 'REMOVED', version = version + 1 WHERE id = ?", operator.operator)

                operator.get("/api/tenants/${UUID.randomUUID()}").status shouldBe 401
                operator.signedIn() shouldBe false
                operator.get("/api/tenants/${UUID.randomUUID()}").status shouldBe 401
                environment.audit().last()["actor"] shouldBe "anonymous"
            }

            test("ends with 401 once its operator is invited again, and logging in waits for a new passkey") {
                val operator = signedIn()

                environment.reenrol(operator.operator)

                operator
                    .post(
                        "/api/requests/tenants",
                        """{"companyName":"Acme","contact":"a@acme.example","plan":"FREE"}""",
                    ).status shouldBe
                    401
                operator.signedIn() shouldBe false
                operator.login().status shouldBe 422
            }

            test("that ended does not stand in the way of the next enrolment and login in the same browser") {
                val operator = signedIn()
                environment.reenrol(operator.operator)

                operator.enrol(environment.anotherLink(operator.operator)).status shouldBe 204
                operator.login().status shouldBe 200
                operator.actsAsOperator() shouldBe true
            }

            test("ends 12 hours after the login, however busy it was") {
                val operator = signedIn()
                environment.clock.offset = Duration.ofHours(11).plusMinutes(59)
                operator.actsAsOperator() shouldBe true

                environment.clock.offset = Duration.ofHours(12).plusMinutes(1)

                operator.actsAsOperator() shouldBe false
                operator.signedIn() shouldBe false
            }

            test("a second login of the operator is the step-up: a new id, the same absolute end") {
                val operator = signedIn()
                environment.clock.offset = Duration.ofHours(11)
                val before = operator.cookies[SESSION_COOKIE]

                operator.login().status shouldBe 200

                operator.cookies[SESSION_COOKIE] shouldNotBe before
                operator.actsAsOperator() shouldBe true
                environment.clock.offset = Duration.ofHours(12).plusMinutes(1)
                operator.actsAsOperator() shouldBe false
            }

            test("a login of another operator in the same browser starts over") {
                val first = signedIn("First")
                val second = signedIn("Second")

                first.login(second.passkey).status shouldBe 200

                first
                    .get("/api/session")
                    .json()
                    .get("displayName")
                    .asString() shouldBe "Second"
                first.submit()
                environment.audit().last()["actor"] shouldBe second.operator.toString()
            }

            test("ends on logout, which answers the same without a session") {
                val operator = signedIn()

                operator.delete("/api/session").status shouldBe 204

                operator.cookies[CSRF_COOKIE] shouldBe null
                operator.signedIn() shouldBe false
                operator.actsAsOperator() shouldBe false
                browser().delete("/api/session").status shouldBe 204
            }

            test("a logout of a session that ended answers the same, and leaves no CSRF token behind") {
                val operator = signedIn()
                environment.reenrol(operator.operator)

                operator.delete("/api/session").status shouldBe 204

                operator.cookies[CSRF_COOKIE] shouldBe null
                operator.signedIn() shouldBe false
            }

            test("refuses a change, a logout and a step-up without the CSRF token") {
                val operator = signedIn()
                operator.cookies.remove(CSRF_COOKIE).shouldNotBeNull()

                operator
                    .post(
                        "/api/requests/tenants",
                        """{"companyName":"Acme","contact":"a@acme.example","plan":"FREE"}""",
                    ).status shouldBe
                    403
                operator.cookies.remove(CSRF_COOKIE)
                operator.delete("/api/session").status shouldBe 403
                operator.cookies.remove(CSRF_COOKIE)
                operator.post("/api/session/options").status shouldBe 403
                operator.signedIn() shouldBe true
            }
        }

        context("an enrolment") {
            test("registers the passkey, lets the operator in, spends every link of the invitation and is recorded") {
                val operator = environment.invite(email(), ENROLLING_NAME)
                val second = environment.anotherLink(operator.id)
                val browser = browser()
                val options = browser.post("/api/enrolment/options", """{"token":"${operator.token}"}""").json()
                sql.update("DELETE FROM platform.operator_audit")

                browser.post("/api/enrolment", browser.passkey.attestation(operator.token, options, "Laptop")).status shouldBe 204

                options.get("rpId").asString() shouldBe OPS_HOST
                options.get("displayName").asString() shouldBe ENROLLING_NAME
                options.get("residentKey").asString() shouldBe "required"
                browser.signedIn() shouldBe false
                actions().shouldContainExactly("operator.enrolled" to operator.id.toString())
                sql.queryForObject("SELECT status FROM platform.operators WHERE id = ?", String::class.java, operator.id) shouldBe "ACTIVE"
                sql.queryForObject(
                    "SELECT label FROM platform.operator_passkeys WHERE operator_id = ?",
                    String::class.java,
                    operator.id,
                ) shouldBe
                    "Laptop"
                browser.login().status shouldBe 200
                listOf(operator.token, second).forEach {
                    browser().post("/api/enrolment/options", """{"token":"$it"}""").status shouldBe 422
                }
            }

            test("with a spent, unknown or expired link is refused") {
                val spent = environment.invite(email())
                browser().enrol(spent.token).status shouldBe 204
                val expired = environment.invite(email())

                browser().post("/api/enrolment/options", """{"token":"${spent.token}"}""").status shouldBe 422
                browser().post("/api/enrolment/options", """{"token":"unknown"}""").status shouldBe 422
                environment.clock.offset = Duration.ofHours(73)
                browser().post("/api/enrolment/options", """{"token":"${expired.token}"}""").status shouldBe 422
            }

            test("spent between its options and its answer is refused") {
                val operator = environment.invite(email())
                val late = browser()
                val options = late.post("/api/enrolment/options", """{"token":"${operator.token}"}""").json()
                browser().enrol(operator.token).status shouldBe 204

                late.post("/api/enrolment", late.passkey.attestation(operator.token, options)).status shouldBe 422
            }

            test("without its challenge is refused") {
                val operator = environment.invite(email())
                val browser = browser()
                val options = browser.post("/api/enrolment/options", """{"token":"${operator.token}"}""").json()

                browser().post("/api/enrolment", browser.passkey.attestation(operator.token, options)).status shouldBe 422

                sql.queryForObject("SELECT status FROM platform.operators WHERE id = ?", String::class.java, operator.id) shouldBe "INVITED"
            }
        }

        context("the environment") {
            test("is named without a session") {
                browser()
                    .get("/api/environment")
                    .json()
                    .get("label")
                    .asString() shouldBe "test"
            }
        }

        context("ops") {
            test("answers only on its own host") {
                OpsClient(port, host = "acme.idp.test").post("/api/session/options").status shouldBe 404
                OpsClient(port, host = "localhost").get("/api/environment").status shouldBe 404
            }

            test("refuses a body over 64 KiB as the client's error") {
                val lines =
                    ConsoleCapture().use { console ->
                        browser().post("/api/session", """{"credentialId":"${"a".repeat(70_000)}"}""").status shouldBe 413
                        console.lines()
                    }

                lines.filter { "event=failure" in it }.shouldBeEmpty()
            }
        }
    })

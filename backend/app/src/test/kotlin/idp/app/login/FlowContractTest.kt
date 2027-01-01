package idp.app.login

import idp.federation.application.FederationService
import idp.federation.application.ProductSp
import idp.federation.application.SpSettings
import idp.identity.application.IdentityService
import idp.identity.application.UserNoticeKind
import idp.identity.application.UserNoticeService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.testing.OpenApiContract
import idp.sharedkernel.testing.TestValkey
import idp.sharedkernel.testing.asMap
import idp.sharedkernel.testing.mappedOperations
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.io.File
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.UUID

private const val FLOWS = "/api/flows"
private const val FLOW = "/api/flows/{id}"
private const val LOGIN = "/api/flows/{id}/login"
private const val PASSWORD_STEP = "/api/flows/{id}/password"
private const val TOTP = "/api/flows/{id}/totp"
private const val RECOVERY_CODE = "/api/flows/{id}/recovery-code"
private const val PASSKEY_OPTIONS = "/api/flows/{id}/passkey/options"
private const val PASSKEY = "/api/flows/{id}/passkey"
private const val ENROLL_TOTP = "/api/flows/{id}/enrollment/totp"
private const val CONFIRM_TOTP = "/api/flows/{id}/enrollment/totp/confirmation"
private const val ENROLL_PASSKEY_OPTIONS = "/api/flows/{id}/enrollment/passkey/options"
private const val ENROLL_PASSKEY = "/api/flows/{id}/enrollment/passkey"
private const val COMPLETE = "/api/flows/{id}/complete"
private const val INVITATION = "/api/flows/{id}/invitation"
private const val PASSWORD_RESET = "/api/password-reset"
private const val CONFIRM_RESET = "/api/password-reset/confirmation"
private const val EMAIL_CHANGE = "/api/email-change"
private const val CONFIRM_EMAIL = "/api/email-change/confirmation"
private const val ISSUE_DEVICE_CODE = "/api/account/device-code"
private const val DEVICE_OPTIONS = "/api/device/passkey/options"
private const val DEVICE_PASSKEY = "/api/device/passkey"
private const val REFUSED_LOGIN = "/api/refused-logins/{id}"
private const val GET = "GET"
private const val VIEWER_HEADER = "CloudFront-Viewer-Address"

/** Of a tenant at the floor, 2 % of the 1,000 credentials a minute of known devices. */
private const val UNKNOWN_CREDENTIALS = 20
private const val POST = "POST"

/** The scan of `idp.app` finds the endpoints that tests of this module declare for themselves. */
private const val PROBES = "/api/probe"

/** `account.yaml` holds these, see `AccountContractTest`. */
private const val ACCOUNT = "/api/account/"
private const val ADMIN = "/api/admin/"
private const val PRODUCT = " /api/product/"
private const val SCIM = " /api/scim/"

class FlowContractTest :
    FunSpec({
        val contract = OpenApiContract(File("../../contracts/openapi/auth.yaml"))
        val environment = LoginEnvironment()
        val application = environment.start()
        val federation = application.getBean(FederationService::class.java)

        afterSpec { application.close() }

        /** [withBody] is false for a response whose body the contract makes optional, such as a `429` without a reason. */
        fun Reply.conforms(
            method: String,
            template: String,
            withBody: Boolean = true,
        ): Reply {
            contract.statuses(method, template) shouldContain status
            if (withBody) contract.responseSchema(method, template, status)?.let { contract.shouldMatch(json(), it) }
            return this
        }

        fun path(
            template: String,
            flow: Any,
        ) = template.replace("{id}", flow.toString())

        fun requestFields(template: String) = contract.requestSchema(POST, template)["properties"].asMap().keys

        fun user(
            name: String,
            tenant: TestTenant = environment.globex,
        ) = with(environment) { application.user("$name@acme.test", tenant, role = UserRole.USER) }

        test("the controller and the contract list the same operations") {
            val others = listOf(PROBES, ACCOUNT, ADMIN, PRODUCT, SCIM)
            mappedOperations(application).filterNot { operation -> others.any { it in operation } }.toSet() shouldBe contract.operations
        }

        test("the request bodies name what the controller reads") {
            requestFields(FLOWS) shouldBe setOf("reauthenticate")
            requestFields(LOGIN) shouldBe setOf("login")
            requestFields(PASSWORD_STEP) shouldBe setOf("password")
            requestFields(TOTP) shouldBe setOf("code")
            requestFields(RECOVERY_CODE) shouldBe setOf("code")
            requestFields(CONFIRM_TOTP) shouldBe setOf("code")
            requestFields(PASSKEY) shouldBe setOf("credentialId", "userHandle", "authenticatorData", "clientDataJson", "signature")
            requestFields(ENROLL_PASSKEY) shouldBe setOf("attestationObject", "clientDataJson")
            requestFields(INVITATION) shouldBe setOf("token", "password")
            requestFields(PASSWORD_RESET) shouldBe setOf("login")
            requestFields(CONFIRM_RESET) shouldBe setOf("token", "password")
            requestFields(EMAIL_CHANGE) shouldBe setOf("email")
            requestFields(CONFIRM_EMAIL) shouldBe setOf("token")
            requestFields(DEVICE_OPTIONS) shouldBe setOf("token", "login", "code")
            requestFields(DEVICE_PASSKEY) shouldBe setOf("proof", "passkey")
        }

        test("accepting an invitation conforms, also when refused") {
            val tenant = environment.globex
            val identity = application.getBean(IdentityService::class.java)
            val invited = tenant.acting { identity.invite("invited@acme.test", UserRole.USER, Actor.System) }
            val token = tenant.acting { identity.issueInvitation(invited, Actor.System) }.shouldNotBeNull()
            val browser = Browser(application, GLOBEX)
            val flow = browser.startFlow()

            browser.post(path(INVITATION, flow), invitationBody("made-up", PASSWORD)).conforms(POST, INVITATION).status shouldBe 422
            browser.post(path(INVITATION, flow), invitationBody(token, "short")).conforms(POST, INVITATION).status shouldBe 422
            browser.post(path(INVITATION, flow), "{}").conforms(POST, INVITATION).status shouldBe 400
            val unknown = path(INVITATION, UUID.randomUUID())
            browser.post(unknown, invitationBody(token, PASSWORD)).conforms(POST, INVITATION).status shouldBe 410
            browser.post(path(INVITATION, flow), invitationBody(token, PASSWORD)).conforms(POST, INVITATION).status shouldBe 200
            browser.post(path(INVITATION, flow), invitationBody(token, PASSWORD)).conforms(POST, INVITATION).status shouldBe 409
        }

        test("the whole path of a password reset conforms, also when refused") {
            val tenant = environment.globex
            val identity = application.getBean(IdentityService::class.java)
            val owner = user("forgets")
            val token = tenant.acting { identity.issuePasswordReset(owner, Actor.System) }.shouldNotBeNull()
            val browser = Browser(application, GLOBEX)

            browser.post(PASSWORD_RESET, loginBody("forgets@acme.test")).conforms(POST, PASSWORD_RESET).status shouldBe 202
            browser.post(PASSWORD_RESET, loginBody("nobody@acme.test")).conforms(POST, PASSWORD_RESET).status shouldBe 202
            browser.post(PASSWORD_RESET, loginBody("nobody-7")).conforms(POST, PASSWORD_RESET).status shouldBe 202
            browser.post(PASSWORD_RESET, "{}").conforms(POST, PASSWORD_RESET).status shouldBe 400
            browser.post(CONFIRM_RESET, invitationBody("made-up", PASSWORD)).conforms(POST, CONFIRM_RESET).status shouldBe 422
            browser.post(CONFIRM_RESET, invitationBody(token, "short")).conforms(POST, CONFIRM_RESET).status shouldBe 422
            browser.post(CONFIRM_RESET, "{}").conforms(POST, CONFIRM_RESET).status shouldBe 400
            browser.post(CONFIRM_RESET, invitationBody(token, WRONG_PASSWORD)).conforms(POST, CONFIRM_RESET).status shouldBe 204
        }

        test("the whole path of an email change conforms, also when refused") {
            val tenant = environment.acme
            val identity = application.getBean(IdentityService::class.java)
            val owner = with(environment) { application.user("moves@acme.test", tenant, role = UserRole.USER) }
            val browser = Browser(application).loggedIn("moves@acme.test")

            Browser(application).post(EMAIL_CHANGE, emailBody("new@acme.test")).conforms(POST, EMAIL_CHANGE).status shouldBe 401
            browser.post(EMAIL_CHANGE, "{}").conforms(POST, EMAIL_CHANGE).status shouldBe 400
            browser.post(EMAIL_CHANGE, emailBody("nonsense")).conforms(POST, EMAIL_CHANGE).status shouldBe 422
            browser.post(EMAIL_CHANGE, emailBody("new@acme.test")).conforms(POST, EMAIL_CHANGE).status shouldBe 202
            val token = tenant.acting { identity.issueEmailChange(owner, Actor.System) }.shouldNotBeNull()
            browser.post(CONFIRM_EMAIL, tokenBody("made-up")).conforms(POST, CONFIRM_EMAIL).status shouldBe 422
            browser.post(CONFIRM_EMAIL, "{}").conforms(POST, CONFIRM_EMAIL).status shouldBe 400
            browser.post(CONFIRM_EMAIL, tokenBody(token)).conforms(POST, CONFIRM_EMAIL).status shouldBe 204

            environment.sql.update("UPDATE ${tenant.table("sso_sessions")} SET authenticated_at = now() - interval '1 hour'")
            browser.post(EMAIL_CHANGE, emailBody("later@acme.test")).conforms(POST, EMAIL_CHANGE).status shouldBe 403
        }

        test("the whole path of a login with TOTP conforms") {
            user("totp")
            val browser = Browser(application, GLOBEX)

            val flow =
                browser
                    .post(FLOWS)
                    .conforms(POST, FLOWS)
                    .also { it.status shouldBe 201 }
                    .json()
                    .text("id")
            browser.get(path(FLOW, flow)).conforms(GET, FLOW).status shouldBe 200
            browser.post(path(LOGIN, flow), loginBody("totp@acme.test")).conforms(POST, LOGIN).status shouldBe 200
            browser.password(flow).conforms(POST, PASSWORD_STEP).status shouldBe 200
            val secret =
                browser
                    .post(path(ENROLL_TOTP, flow))
                    .conforms(POST, ENROLL_TOTP)
                    .json()
                    .text("secret")
            browser
                .post(path(CONFIRM_TOTP, flow), codeBody(totpCode(secret)))
                .conforms(POST, CONFIRM_TOTP)
                .status shouldBe 200
            browser.complete(flow, """{"mayOfferPasskey":true}""").conforms(POST, COMPLETE).status shouldBe 200

            val next = Browser(application, GLOBEX)
            val second = next.identified("totp@acme.test")
            next.password(second)
            next.post(path(TOTP, second), codeBody(totpCode(secret, shift = 1))).conforms(POST, TOTP).status shouldBe 200
        }

        test("the whole path of a passkey conforms") {
            user("passkey")
            val device = PasskeyDevice(GLOBEX)
            val browser = Browser(application, GLOBEX)
            val flow = browser.identified("passkey@acme.test")
            browser.password(flow)
            val registration = browser.post(path(ENROLL_PASSKEY_OPTIONS, flow)).conforms(POST, ENROLL_PASSKEY_OPTIONS)
            browser
                .post(path(ENROLL_PASSKEY, flow), device.attestation(registration.json()))
                .conforms(POST, ENROLL_PASSKEY)
                .status shouldBe 200

            val next = Browser(application, GLOBEX)
            val second = next.startFlow()
            val options = next.post(path(PASSKEY_OPTIONS, second)).conforms(POST, PASSKEY_OPTIONS)
            next.post(path(PASSKEY, second), device.assertion(options.json())).conforms(POST, PASSKEY).status shouldBe 200
        }

        test("the whole path of a new device conforms, also when refused") {
            with(environment) { application.user("adds@acme.test", acme, role = UserRole.USER) }
            val issued =
                Browser(application)
                    .loggedIn("adds@acme.test")
                    .post(ISSUE_DEVICE_CODE)
                    .json()
            val proof = tokenBody(issued.text("token"))
            val browser = Browser(application)

            browser.post(DEVICE_OPTIONS, "{}").conforms(POST, DEVICE_OPTIONS).status shouldBe 400
            browser.post(DEVICE_OPTIONS, tokenBody("made-up")).conforms(POST, DEVICE_OPTIONS).status shouldBe 422
            val begun = browser.post(DEVICE_OPTIONS, proof).conforms(POST, DEVICE_OPTIONS)
            begun.status shouldBe 200
            val passkey = PasskeyDevice().attestation(begun.json().get("options"))
            browser.post(DEVICE_PASSKEY, "{}").conforms(POST, DEVICE_PASSKEY).status shouldBe 400
            browser.post(DEVICE_PASSKEY, devicePasskeyBody(proof, passkey)).conforms(POST, DEVICE_PASSKEY).status shouldBe 200
            browser.post(DEVICE_PASSKEY, devicePasskeyBody(proof, passkey)).conforms(POST, DEVICE_PASSKEY).status shouldBe 422
        }

        test("a login that shows notices of every kind conforms") {
            val user = with(environment) { application.user(email = null, username = "contract-7") }
            val kinds = UserNoticeKind.entries.map { it.name }
            kinds.forEach { kind ->
                environment.sql.update(
                    "INSERT INTO ${environment.acme.table("user_notices")} (id, user_id, kind, occurred_at) VALUES (?, ?, ?, ?)",
                    UUID.randomUUID(),
                    user,
                    kind,
                    Timestamp.from(Instant.now().minus(Duration.ofHours(1))),
                )
            }
            val browser = Browser(application)
            val flow = browser.identified("contract-7")
            browser.password(flow)

            val completed = browser.complete(flow).conforms(POST, COMPLETE).json()

            completed.get("notices").values().map { it.text("kind") } shouldContainExactlyInAnyOrder kinds
            contract.schema("Notice")["properties"].asMap()["kind"].asMap()["enum"] shouldBe kinds
            contract.schema("Completed")["properties"].asMap()["notices"].asMap()["maxItems"] shouldBe UserNoticeService.MOST
        }

        test("a recovery code conforms, also when refused") {
            user("recovery")
            val first = Browser(application, GLOBEX)
            val flow = first.identified("recovery@acme.test")
            first.password(flow)
            val secret = first.post(path(ENROLL_TOTP, flow)).json().text("secret")
            val code =
                first
                    .post(path(CONFIRM_TOTP, flow), codeBody(totpCode(secret)))
                    .json()
                    .strings("recoveryCodes")
                    .first()
            first.complete(flow)

            val next = Browser(application, GLOBEX)
            val second = next.identified("recovery@acme.test")
            next.password(second)
            next.post(path(RECOVERY_CODE, second), codeBody("wrong")).conforms(POST, RECOVERY_CODE).status shouldBe 422
            next.post(path(RECOVERY_CODE, second), codeBody(code)).conforms(POST, RECOVERY_CODE).status shouldBe 200
        }

        test("a refusal by a limit conforms, with a body only when the budget of new devices ran out") {
            val tenant = environment.ownTenant("contract-${UUID.randomUUID().toString().take(8)}.idp.test")
            StubbedTenantSizes.counts[tenant.context.tenantId] = 0
            val throttled =
                environment.start(
                    "--VALKEY_URL=${TestValkey.shared.url}",
                    "--THROTTLE_IP_HMAC_KEY=${UUID.randomUUID()}",
                    "--idp.throttle.valkey.timeout=5s",
                    "--idp.throttle.valkey.connect-timeout=10s",
                    "--CLIENT_IP_HEADER=$VIEWER_HEADER",
                    throttled = true,
                    sources = arrayOf(StubbedTenantSizes::class.java),
                )
            try {
                fun browser(address: String) = Browser(throttled, tenant.host, listOf(VIEWER_HEADER, "$address:443"))

                /** The buckets refill while the guesses hash, so the edge is wherever the first refusal comes. */
                fun firstRefusal(guess: (Int) -> Reply): Reply =
                    (1..UNKNOWN_CREDENTIALS * 2).firstNotNullOfOrNull { guess(it).takeIf { reply -> reply.status == 429 } }
                        ?: error("No guess was refused")

                val single = browser("198.51.100.1")
                val flow = single.identified("one@acme.test")
                val address = firstRefusal { single.password(flow, WRONG_PASSWORD) }.conforms(POST, PASSWORD_STEP, withBody = false)
                address.status shouldBe 429
                address.body shouldBe ""

                val budget =
                    firstRefusal {
                        val browser = browser("192.0.2.$it")
                        browser.password(browser.identified("sprayed-$it@acme.test"), WRONG_PASSWORD)
                    }.conforms(POST, PASSWORD_STEP)
                budget.status shouldBe 429
                budget.json().text("error") shouldBe "new_device_limited"
                listOf(budget, address).forEach {
                    contract.responseHeaders(POST, PASSWORD_STEP, 429) shouldContain "Retry-After"
                    it.header("Retry-After").shouldNotBeNull()
                }
            } finally {
                throttled.close()
            }
        }

        test("what the page for a refused login reads conforms, also when refused") {
            val service =
                environment.acme.acting {
                    val acs = "https://wiki.example/acs"
                    val product =
                        ProductSp(
                            UUID.randomUUID(),
                            "https://wiki.example/saml",
                            "Wiki",
                            acs,
                            emptyList(),
                            false,
                            SpSettings(),
                            running = true,
                        )
                    federation.syncProducts({ listOf(product) }) { _, _ -> }
                    federation.serviceProviderByEntityId(product.entityId).shouldNotBeNull().id
                }
            with(environment) { application.user("refused@acme.test", acme, role = UserRole.USER) }
            with(environment) { application.user(email = null, username = "refused-7") }
            val browser = Browser(application).loggedIn("refused@acme.test")

            browser.get(path(REFUSED_LOGIN, service)).conforms(GET, REFUSED_LOGIN).status shouldBe 200
            val withoutEmail = Browser(application).loggedIn("refused-7").get(path(REFUSED_LOGIN, service)).conforms(GET, REFUSED_LOGIN)
            withoutEmail.json().text("login") shouldBe "refused-7"
            browser.get(path(REFUSED_LOGIN, "nonsense")).conforms(GET, REFUSED_LOGIN).status shouldBe 400
            browser.get(path(REFUSED_LOGIN, UUID.randomUUID())).conforms(GET, REFUSED_LOGIN).status shouldBe 404
            Browser(application).get(path(REFUSED_LOGIN, service)).conforms(GET, REFUSED_LOGIN).status shouldBe 401
        }

        test("every failure a client can cause is in the contract") {
            val browser = Browser(application)
            val unknown = UUID.randomUUID()
            val flow = browser.startFlow()

            browser.get(path(FLOW, unknown)).conforms(GET, FLOW).status shouldBe 410
            browser.get(path(FLOW, "nonsense")).conforms(GET, FLOW).status shouldBe 400
            browser.post(path(LOGIN, flow), "{}").conforms(POST, LOGIN).status shouldBe 400
            browser.post(path(LOGIN, unknown), loginBody(EMAIL)).conforms(POST, LOGIN).status shouldBe 410
            browser.password(flow).conforms(POST, PASSWORD_STEP).status shouldBe 409
            browser.complete(flow).conforms(POST, COMPLETE).status shouldBe 409
            browser.post(path(ENROLL_TOTP, flow)).conforms(POST, ENROLL_TOTP).status shouldBe 409
            browser.post(path(ENROLL_PASSKEY_OPTIONS, flow)).conforms(POST, ENROLL_PASSKEY_OPTIONS).status shouldBe 409
            browser.post(path(TOTP, flow), codeBody("000000")).conforms(POST, TOTP).status shouldBe 409
            browser.post(path(PASSKEY_OPTIONS, unknown)).conforms(POST, PASSKEY_OPTIONS).status shouldBe 410
            browser.post(path(LOGIN, flow), loginBody("nobody@acme.test")).status shouldBe 200
            browser.password(flow).conforms(POST, PASSWORD_STEP).status shouldBe 422
        }
    })

package idp.app.login

import idp.audience.login.application.command.SubmitPassword
import idp.authentication.application.DeviceCookie
import idp.authentication.application.FlowAccess
import idp.authentication.application.SessionCookie
import idp.identity.application.IdentityService
import idp.sharedkernel.bus.Message
import idp.sharedkernel.bus.decorators.ThrottleDecorator
import idp.sharedkernel.testing.TestValkey
import idp.sharedkernel.throttle.TenantSize
import idp.sharedkernel.throttle.TenantSizes
import idp.sharedkernel.throttle.ThrottleBudget
import idp.sharedkernel.throttle.TooManyRequestsException
import idp.sharedkernel.web.ClientIp
import idp.sharedkernel.web.DeviceContext
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldBeEmpty
import java.security.SecureRandom
import java.time.Duration
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

private const val VIEWER_HEADER = "CloudFront-Viewer-Address"
private const val SMALL_TENANT = 30L
private const val LARGE_TENANT = 50_000L
private const val SMALL_CREDENTIAL_BUDGET = 20
private const val LARGE_CREDENTIAL_BUDGET = 1_000
private const val CREDENTIALS_PER_ADDRESS = 10
private const val SAML_PER_ADDRESS = 30
private const val LOGINS_PER_DEVICE = 4
private const val OCTET = 256
private const val MINUTE_MILLIS = 60_000.0
private val random = SecureRandom()

private fun email(name: String) = "$name@acme.test"

/** Only the class of the message picks the rules, and the throttle never reaches a handler here. */
@Suppress("UNCHECKED_CAST")
private fun guess() = SubmitPassword(FlowAccess(UUID.randomUUID(), "secret"), WRONG_PASSWORD) as Message<Unit>

private fun deviceToken(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))

/**
 * The budgets of known and unknown devices against a real Valkey. Each test sizes a tenant of its own, with an id of its own, so no
 * other spec of this JVM has spent its buckets. Addresses come through the header the edge sets, as a botnet's would.
 */
class LoginBudgetsTest :
    FunSpec({
        val environment = LoginEnvironment()
        val application =
            environment.start(
                "--VALKEY_URL=${TestValkey.shared.url}",
                "--THROTTLE_IP_HMAC_KEY=${UUID.randomUUID()}",
                "--idp.throttle.valkey.timeout=5s",
                "--idp.throttle.valkey.connect-timeout=10s",
                "--CLIENT_IP_HEADER=$VIEWER_HEADER",
                throttled = true,
                sources = arrayOf(StubbedTenantSizes::class.java),
            )
        val addresses = AtomicInteger()

        afterSpec { application.close() }

        fun address(): String = addresses.incrementAndGet().let { "10.${it / OCTET / OCTET % OCTET}.${it / OCTET % OCTET}.${it % OCTET}" }

        fun tenant(users: Long): TestTenant =
            environment.ownTenant("t${UUID.randomUUID().toString().take(8)}.idp.test").also {
                StubbedTenantSizes.counts[it.context.tenantId] = users
            }

        fun browser(
            tenant: TestTenant,
            address: String = address(),
        ) = Browser(application, tenant.host, listOf(VIEWER_HEADER, "$address:443"))

        fun user(
            tenant: TestTenant,
            name: String,
        ): UUID = with(environment) { application.user(email(name), tenant) }

        /** A browser whose device cookie is trusted for [user], written directly. */
        fun trusted(
            tenant: TestTenant,
            user: UUID,
            address: String = address(),
        ): Browser {
            val token = deviceToken()
            environment.trustDevice(user, tenant, sha256(token))
            return browser(tenant, address).apply { cookies[DeviceCookie.NAME] = token }
        }

        /** A full login that leaves no session behind, so the next one proves the password again. */
        fun Browser.freshLogin(email: String) {
            loggedIn(email)
            cookies.remove(SessionCookie.NAME)
        }

        fun newDeviceLimited(reply: Reply) {
            reply.status shouldBe 429
            reply.header("Retry-After").shouldNotBeNull()
            reply.json().text("error") shouldBe "new_device_limited"
        }

        /**
         * Sends [attempt] until a refusal, because a bucket refills while the attempts run: each costs a full password hash, and a
         * stalled Docker VM can let a token come back. Returns how many went through and the refusal. A budget that never refuses fails.
         */
        fun untilRefused(
            bound: Int,
            attempt: () -> Reply,
        ): Pair<Int, Reply> {
            repeat(bound) { admitted ->
                val reply = attempt()
                if (reply.status == 429) return admitted to reply
            }
            error("Nothing was refused in $bound attempts")
        }

        fun limitedByAddress(reply: Reply) {
            reply.status shouldBe 429
            reply.header("Retry-After").shouldNotBeNull()
            reply.body.shouldBeEmpty()
        }

        test("many addresses spend a small tenant's budget of unknown devices at 20 a minute while a trusted device logs in") {
            val tenant = tenant(SMALL_TENANT)
            val victim = email("victim")
            val owner = user(tenant, "victim")

            val sprayed = AtomicInteger()
            val (guesses, refusal) =
                untilRefused(SMALL_CREDENTIAL_BUDGET * 2) {
                    val bot = browser(tenant)
                    bot.password(bot.identified("sprayed-${sprayed.incrementAndGet()}@acme.test"), WRONG_PASSWORD).also {
                        if (it.status != 429) it.status shouldBe 422
                    }
                }
            guesses shouldBeGreaterThanOrEqual SMALL_CREDENTIAL_BUDGET
            newDeviceLimited(refusal)
            val (_, stranger) =
                untilRefused(SMALL_CREDENTIAL_BUDGET) {
                    val stranger = browser(tenant)
                    stranger.password(stranger.identified(victim))
                }
            newDeviceLimited(stranger)

            trusted(tenant, owner).loggedIn(victim)
        }

        test("the tenant is sized by its invited and active users, and by whether users log in with a password alone") {
            val sizes = application.getBean("tenantSizes", TenantSizes::class.java)
            val identity = application.getBean(IdentityService::class.java)

            environment.acme.acting { sizes.size() }.singleFactor shouldBe true
            environment.globex.acting { sizes.size() } shouldBe TenantSize(environment.globex.acting { identity.invitedOrActiveCount() })
        }

        test("a tenant of 50,000 users gives unknown devices the whole budget") {
            val tenant = tenant(LARGE_TENANT)

            repeat(SMALL_CREDENTIAL_BUDGET + 5) {
                val bot = browser(tenant)
                bot.password(bot.identified("sprayed-$it@acme.test"), WRONG_PASSWORD).status shouldBe 422
            }
        }

        test("the login rules give unknown devices 1,000 credentials a minute in a tenant of 50,000 users and 20 in one of 30") {
            val decorator = application.getBean(ThrottleDecorator::class.java)

            /** Guesses from new addresses until the budget refuses. The bucket refills while this runs, by what the time allows. */
            fun admitted(
                tenant: TestTenant,
                budget: Int,
            ) {
                val started = System.nanoTime()
                var admitted = 0
                val refusal =
                    shouldThrow<TooManyRequestsException> {
                        while (admitted <= budget * 2) {
                            tenant.acting {
                                ClientIp.with(ClientIp(address())) {
                                    DeviceContext.with(DeviceContext.UNKNOWN) { decorator.around(guess()) {} }
                                }
                            }
                            admitted++
                        }
                    }
                val refilled = Math.ceil(Duration.ofNanos(System.nanoTime() - started).toMillis() * budget / MINUTE_MILLIS).toInt()

                refusal.budget shouldBe ThrottleBudget.UNKNOWN
                admitted shouldBeGreaterThanOrEqual budget
                admitted shouldBeLessThanOrEqual budget + refilled
            }

            admitted(tenant(LARGE_TENANT), LARGE_CREDENTIAL_BUDGET)
            admitted(tenant(SMALL_TENANT), SMALL_CREDENTIAL_BUDGET)
        }

        test("known devices behind one address are not limited by it on the login API, and each is limited by itself") {
            val tenant = tenant(SMALL_TENANT)
            val office = address()
            val devices = (1..3).map { trusted(tenant, user(tenant, "office-$it"), office) to email("office-$it") }

            devices.reversed().forEach { (device, email) -> repeat(LOGINS_PER_DEVICE) { device.freshLogin(email) } }

            val (first, email) = devices.first()
            val (passwords, refusal) =
                untilRefused(CREDENTIALS_PER_ADDRESS) {
                    first.password(first.identified(email)).also { if (it.status != 429) it.status shouldBe 200 }
                }
            passwords shouldBeGreaterThanOrEqual CREDENTIALS_PER_ADDRESS - LOGINS_PER_DEVICE
            limitedByAddress(refusal)
        }

        test("an unknown device behind the address of known devices is limited by that address") {
            val tenant = tenant(SMALL_TENANT)
            val office = address()
            val colleague = email("colleague")
            val known = trusted(tenant, user(tenant, "colleague"), office)
            repeat(LOGINS_PER_DEVICE) { known.freshLogin(colleague) }
            val stranger = browser(tenant, office)

            val (guesses, refusal) =
                untilRefused(CREDENTIALS_PER_ADDRESS * 2) {
                    stranger.password(stranger.identified(colleague), WRONG_PASSWORD).also { if (it.status != 429) it.status shouldBe 422 }
                }

            guesses shouldBeGreaterThanOrEqual CREDENTIALS_PER_ADDRESS
            limitedByAddress(refusal)
            known.freshLogin(colleague)
        }

        test("known devices behind one address are not limited by it on the two same-site SAML legs, an unknown one and the entry are") {
            val tenant = tenant(SMALL_TENANT)
            val office = address()
            val known = (1..2).map { trusted(tenant, user(tenant, "saml-$it"), office) }

            known.forEach { device ->
                repeat(SAML_PER_ADDRESS / 2 - 1) {
                    device.get("/saml/sso/${UUID.randomUUID()}").status shouldNotBe 429
                    device.get("/saml/resume/${UUID.randomUUID()}").status shouldNotBe 429
                }
            }

            val stranger = browser(tenant, office)
            repeat(SAML_PER_ADDRESS) { stranger.get("/saml/sso/${UUID.randomUUID()}").status shouldNotBe 429 }
            val refused = stranger.get("/saml/resume/${UUID.randomUUID()}")
            refused.status shouldBe 429
            refused.header("Retry-After").shouldNotBeNull()
            known.first().get("/saml/sso?SAMLRequest=x").status shouldBe 429
            known.first().get("/saml/sso/${UUID.randomUUID()}").status shouldNotBe 429
        }
    })

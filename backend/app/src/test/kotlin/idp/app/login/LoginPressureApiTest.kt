package idp.app.login

import idp.audience.login.application.command.SubmitPassword
import idp.authentication.application.FlowAccess
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.bus.Message
import idp.sharedkernel.bus.decorators.ThrottleDecorator
import idp.sharedkernel.testing.TestValkey
import idp.sharedkernel.throttle.TooManyRequestsException
import idp.sharedkernel.web.ClientIp
import idp.sharedkernel.web.DeviceContext
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.context.ConfigurableApplicationContext
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

private const val VIEWER_HEADER = "CloudFront-Viewer-Address"
private const val SMALL_TENANT = 30L
private const val EXHAUSTED = "idp.login.budget_exhausted"
private const val PRESSURE = "login.pressure"
private const val OCTET = 256
private const val ENOUGH = 1_000

/** Only the class of the message picks the rules, and the throttle never reaches a handler here. */
@Suppress("UNCHECKED_CAST")
private fun guess() = SubmitPassword(FlowAccess(UUID.randomUUID(), "secret"), WRONG_PASSWORD) as Message<Unit>

/**
 * Exhausted login budgets, through two instances of `app` on one Valkey and one database, as two tasks of the service would run. Each
 * test sizes tenants of its own, with ids of their own, so the hourly gate of no other test or spec has seen them.
 */
class LoginPressureApiTest :
    FunSpec({
        val environment = LoginEnvironment()

        fun start() =
            environment.start(
                "--VALKEY_URL=${TestValkey.shared.url}",
                "--THROTTLE_IP_HMAC_KEY=${UUID.randomUUID()}",
                "--idp.throttle.valkey.timeout=5s",
                "--idp.throttle.valkey.connect-timeout=10s",
                "--CLIENT_IP_HEADER=$VIEWER_HEADER",
                throttled = true,
                sources = arrayOf(StubbedTenantUsers::class.java),
            )

        val first = start()
        val second = start()
        val addresses = AtomicInteger()

        afterSpec {
            first.close()
            second.close()
        }

        fun address(): String = addresses.incrementAndGet().let { "10.${it / OCTET / OCTET % OCTET}.${it / OCTET % OCTET}.${it % OCTET}" }

        fun tenant(): TestTenant =
            environment.ownTenant("p${UUID.randomUUID().toString().take(8)}.idp.test").also {
                StubbedTenantUsers.counts[it.context.tenantId] = SMALL_TENANT
            }

        /** Guesses from new addresses on [application] until its budget of unknown devices has refused [refusals] times. */
        fun ConfigurableApplicationContext.refuse(
            tenant: TestTenant,
            refusals: Int,
        ) {
            val decorator = getBean(ThrottleDecorator::class.java)
            var refused = 0
            var tries = 0
            while (refused < refusals) {
                check(++tries < ENOUGH) { "The budget never refused" }
                try {
                    tenant.acting {
                        ClientIp.with(ClientIp(address())) { DeviceContext.with(DeviceContext.UNKNOWN) { decorator.around(guess()) {} } }
                    }
                } catch (_: TooManyRequestsException) {
                    refused++
                }
            }
        }

        fun ConfigurableApplicationContext.exhausted(): Double =
            getBean(MeterRegistry::class.java)
                .find(EXHAUSTED)
                .tags("budget", "unknown", "steps", "credential")
                .counter()
                ?.count() ?: 0.0

        fun pressure(
            application: ConfigurableApplicationContext,
            tenant: TestTenant,
        ) = with(environment) { application.audit(tenant) }.filter { it.action == PRESSURE }

        fun events(tenant: TestTenant): Int =
            environment.sql.queryForObject(
                "SELECT count(*) FROM platform.outbox WHERE tenant_id = ? AND event_type = ?",
                Int::class.java,
                tenant.context.tenantId,
                PRESSURE,
            )!!

        test("refusals on two instances journal and publish the pressure of a tenant once, and the metric counts every refusal") {
            val tenant = tenant()
            val counted = first.exhausted() to second.exhausted()

            first.refuse(tenant, 3)
            second.refuse(tenant, 4)
            first.refuse(tenant, 2)

            val entry = pressure(first, tenant).also { it shouldHaveSize 1 }.single()
            entry.actor shouldBe Actor.System
            entry.target shouldBe AuditTarget.tenant(tenant.context.tenantId)
            entry.details shouldBe mapOf("budget" to "unknown", "steps" to "credential")
            entry.ip shouldBe null
            events(tenant) shouldBe 1
            first.exhausted() - counted.first shouldBe 5.0
            second.exhausted() - counted.second shouldBe 4.0
        }

        test("another tenant gets its own entry and event") {
            val acme = tenant()
            val globex = tenant()

            first.refuse(acme, 2)
            second.refuse(globex, 2)
            second.refuse(acme, 2)
            first.refuse(globex, 2)

            listOf(acme, globex).forEach { tenant ->
                pressure(first, tenant) shouldHaveSize 1
                events(tenant) shouldBe 1
            }
        }

        test("a refused login still answers 429 with new_device_limited after the pressure was reported") {
            val tenant = tenant()
            first.refuse(tenant, 1)

            val bot = Browser(second, tenant.host, listOf(VIEWER_HEADER, "${address()}:443"))
            val refused = bot.password(bot.identified("sprayed@acme.test"), WRONG_PASSWORD)

            refused.status shouldBe 429
            refused.json().text("error") shouldBe TooManyRequestsException.NEW_DEVICE_LIMITED
            pressure(second, tenant) shouldHaveSize 1
            events(tenant) shouldBe 1
        }
    })

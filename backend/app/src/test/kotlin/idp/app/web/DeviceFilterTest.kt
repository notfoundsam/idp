package idp.app.web

import idp.app.admin.loggedInWithTotp
import idp.app.admin.signedIn
import idp.app.login.Browser
import idp.app.login.GLOBEX
import idp.app.login.LoginEnvironment
import idp.app.login.sha256
import idp.authentication.application.DeviceCookie
import idp.authentication.application.SessionCookie
import idp.authentication.application.TrustedDeviceService
import idp.sharedkernel.web.DeviceContext
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import jakarta.servlet.FilterChain
import jakarta.servlet.http.Cookie
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.jdbc.datasource.DelegatingDataSource
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.security.SecureRandom
import java.sql.Connection
import java.sql.Timestamp
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import javax.sql.DataSource

private const val PROBE = "/api/probe/device"
private const val UNBOUND = "unbound"
private const val UNKNOWN = "false "
private const val TOKEN_BYTES = 32
private val random = SecureRandom()

/** Asks more than once, as a limit and then a login step would, so a second query would show. Prints which of [users] it trusts. */
@RestController
private class DeviceProbeController {
    @GetMapping(PROBE, "/saml/probe/device", "/open/probe/device")
    fun probe(
        @RequestParam(required = false) users: List<UUID>?,
    ): String {
        val device = DeviceContext.currentOrNull() ?: return UNBOUND
        val known = device.knownToTenant
        return "$known ${users.orEmpty().filter(device::trustedFor).sorted().joinToString(",")}"
    }
}

/** Every statement the application prepares, so a test can tell which tables a request read. */
private object Statements {
    val prepared = ConcurrentLinkedQueue<String>()

    fun ofDevices(): List<String> = prepared.filter { "trusted_devices" in it }
}

private fun recorded(connection: Connection): Connection =
    Proxy.newProxyInstance(Connection::class.java.classLoader, arrayOf(Connection::class.java)) { _, method, args ->
        if (method.name.startsWith("prepare")) (args?.firstOrNull() as? String)?.let(Statements.prepared::add)
        try {
            method.invoke(connection, *(args ?: emptyArray()))
        } catch (failure: InvocationTargetException) {
            throw failure.targetException
        }
    } as Connection

private class RecordedDataSource(
    target: DataSource,
) : DelegatingDataSource(target) {
    override fun getConnection(): Connection = recorded(super.getConnection())
}

private class RecordedDataSources : BeanPostProcessor {
    override fun postProcessAfterInitialization(
        bean: Any,
        beanName: String,
    ): Any = if (bean is DataSource) RecordedDataSource(bean) else bean
}

private fun deviceToken(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(TOKEN_BYTES).also(random::nextBytes))

class DeviceFilterTest :
    FunSpec({
        val environment = LoginEnvironment()
        val application = environment.start(sources = arrayOf(RecordedDataSources::class.java))

        afterSpec { application.close() }

        fun user(name: String) = with(environment) { application.user("$name@acme.test") }

        fun browser(
            token: String? = null,
            host: String = environment.acme.host,
        ) = Browser(application, host).apply { token?.let { cookies[DeviceCookie.NAME] = it } }

        /** The answer of the probe, and the statements on `trusted_devices` it took. */
        fun probe(
            browser: Browser,
            path: String = PROBE,
        ): Pair<String, Int> {
            Statements.prepared.clear()
            val reply = browser.get(path)
            reply.status shouldBe 200
            return reply.body to Statements.ofDevices().size
        }

        test("without the cookie the device is unknown and nothing is read") {
            probe(browser()) shouldBe (UNKNOWN to 0)
        }

        test("a live token is known and trusted for its users, read in one query for the whole request") {
            val token = deviceToken()
            val (first, second) = user("first-of-browser") to user("second-of-browser")
            environment.trustDevice(first, hash = sha256(token))
            environment.trustDevice(second, hash = sha256(token))

            val stranger = UUID.randomUUID()
            val trusted = listOf(first, second).sorted().joinToString(",")

            probe(browser(token), "$PROBE?users=$first,$second,$stranger") shouldBe ("true $trusted" to 1)
        }

        test("an expired token is unknown") {
            val token = deviceToken()
            val user = user("expired-device")
            environment.trustDevice(user, hash = sha256(token))
            environment.sql.update(
                "UPDATE ${environment.acme.table("trusted_devices")} SET expires_at = ? WHERE user_id = ?",
                Timestamp.from(Instant.now().minusSeconds(60)),
                user,
            )

            probe(browser(token)) shouldBe (UNKNOWN to 1)
        }

        test("a malformed value is an unknown device, never an error, and reads nothing") {
            listOf("made-up", "${deviceToken()}x", deviceToken().dropLast(1) + "!", "").forEach { value ->
                probe(browser(value)) shouldBe (UNKNOWN to 0)
            }
        }

        test("a token of another tenant is unknown here") {
            val token = deviceToken()
            val user = with(environment) { application.user("elsewhere@globex.test", environment.globex) }
            environment.trustDevice(user, environment.globex, sha256(token))

            probe(browser(token)) shouldBe (UNKNOWN to 1)
            probe(browser(token, GLOBEX), "$PROBE?users=$user") shouldBe ("true $user" to 1)
        }

        test("the SAML endpoints see the device too, and other paths never do") {
            val token = deviceToken()
            val user = user("saml-device")
            environment.trustDevice(user, hash = sha256(token))

            probe(browser(token), "/saml/probe/device?users=$user").first shouldBe "true $user"
            probe(browser(token), "/open/probe/device") shouldBe (UNBOUND to 0)
        }

        test("console and account requests with a trusted device cookie make no query of trusted_devices") {
            val admin = environment.signedIn(application, "device-admin@acme.test")
            val browser = admin.browser.apply { cookies.remove(SessionCookie.NAME) }
            browser.loggedInWithTotp("device-admin@acme.test", checkNotNull(admin.secret))
            browser.cookies[DeviceCookie.NAME].shouldNotBeNull()
            environment.devices(admin.user) shouldHaveSize 1
            Statements.prepared.clear()

            listOf("/api/admin/users/${admin.user}", "/api/admin/policy", "/api/account/sessions", "/api/account/factors").forEach {
                browser.get(it).status shouldBe 200
            }

            Statements.prepared.size shouldBeGreaterThan 0
            Statements.ofDevices().shouldBeEmpty()
        }

        test("the context is bound for the chain and gone after the request") {
            val filter = DeviceFilter(DeviceLookups(application.getBean(TrustedDeviceService::class.java)::trustedUsers))
            val request = MockHttpServletRequest().apply { setCookies(Cookie(DeviceCookie.NAME, deviceToken())) }
            var inside: DeviceContext? = null

            filter.doFilter(request, MockHttpServletResponse(), FilterChain { _, _ -> inside = DeviceContext.currentOrNull() })

            inside.shouldNotBeNull().tokenHash.shouldNotBeNull()
            DeviceContext.currentOrNull().shouldBeNull()
        }

        test("the device is bound after the session and before the filters that use it") {
            val orders =
                application
                    .getBeansOfType(FilterRegistrationBean::class.java)
                    .values
                    .associate { checkNotNull(it.filter)::class to it.order }

            DeviceFilter.ORDER shouldBe SessionFilter.ORDER + 1
            orders[DeviceFilter::class] shouldBe DeviceFilter.ORDER
            orders.getValue(SessionFilter::class) shouldBe SessionFilter.ORDER
            orders.getValue(CsrfFilter::class) shouldBeGreaterThan DeviceFilter.ORDER
            orders.getValue(SamlThrottleFilter::class) shouldBeGreaterThan DeviceFilter.ORDER
        }
    })

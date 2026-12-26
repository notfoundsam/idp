package idp.app.throttle

import idp.app.AppApplication
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.bus.Message
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query
import idp.sharedkernel.bus.QueryBus
import idp.sharedkernel.bus.TransactionScope
import idp.sharedkernel.bus.decorators.ThrottleDecorator
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.crypto.adapter.OpenBaoKeyManagementService
import idp.sharedkernel.migration.TenantMigrationRunner
import idp.sharedkernel.migration.TenantSchema
import idp.sharedkernel.migration.TenantSchemaFactory
import idp.sharedkernel.security.Permission
import idp.sharedkernel.security.Principal
import idp.sharedkernel.security.Role
import idp.sharedkernel.security.SecurityConfig
import idp.sharedkernel.security.SecurityContext
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.tenant.TenantTransaction
import idp.sharedkernel.testing.TestCa
import idp.sharedkernel.testing.TestDatabase
import idp.sharedkernel.testing.TestDatabaseTokens
import idp.sharedkernel.testing.TestOpenBao
import idp.sharedkernel.testing.TestValkey
import idp.sharedkernel.testing.deployed
import idp.sharedkernel.throttle.RateLimiter
import idp.sharedkernel.web.ClientIp
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.micrometer.core.instrument.MeterRegistry
import org.springframework.boot.SpringApplication
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.NestedExceptionUtils
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.UUID
import kotlin.reflect.KClass

private const val HOST = "acme.idp.test"
private const val LIMIT = 2
private const val VIEWER_HEADER = "CloudFront-Viewer-Address"
private const val DEAD_VALKEY = "redis://127.0.0.1:1"
private const val TLS_VALKEY = "rediss://127.0.0.1:1"
private const val PROD = "--spring.profiles.active=prod"
private const val STAGING = "--spring.profiles.active=staging"
private const val PASSWORD = "--VALKEY_PASSWORD=valkey-secret"
private const val EDGE = "--CLIENT_IP_HEADER=$VIEWER_HEADER"
private val READ = Permission("read")

private class Ping : Query<String> {
    override val transaction = TransactionScope.NONE
}

private class AdminPing : Query<String> {
    override val transaction = TransactionScope.NONE
}

private class Answer<M : Query<String>>(
    override val messageType: KClass<M>,
) : MessageHandler<M, String> {
    override fun handle(message: M) = "pong"
}

private object ProbeSecurity : SecurityConfig {
    override val permissions = mapOf<KClass<out Message<*>>, Permission?>(Ping::class to null, AdminPing::class to READ)
    override val roles = emptyMap<Role, Set<Permission>>()
}

@Configuration(proxyBeanMethods = false)
private class ProbeMessages {
    @Bean
    fun pingHandler() = Answer(Ping::class)

    @Bean
    fun adminPingHandler() = Answer(AdminPing::class)

    @Bean
    fun probeSecurity(): SecurityConfig = ProbeSecurity
}

@RestController
private class ProbeEndpoints(
    private val bus: QueryBus,
) {
    @GetMapping("/probe/ping")
    fun ping(): String = bus.ask(Ping())

    @GetMapping("/probe/admin")
    fun admin(): String = bus.ask(AdminPing())

    @GetMapping("/probe/member")
    fun member(): String = SecurityContext.with(Principal(Actor.User(UUID.randomUUID()), Role("member"))) { bus.ask(AdminPing()) }

    @GetMapping("/probe/ip")
    fun ip(): String? = ClientIp.currentOrNull()?.address
}

class ThrottleApplicationTest :
    FunSpec({
        val database = TestDatabase.migrated()
        val owner = database.owner()
        val valkeyCa = TestCa("Test ElastiCache CA").pem
        // The deployed profiles refuse a server without TLS.
        val serverCa = TestCa("Test internal CA")
        val (serverCertificate, serverKey) = serverCa.issue("localhost")

        // Not from the pool: limits are counted per tenant in a Valkey that outlives this spec.
        val tenant: UUID = UUID.randomUUID()
        val kms = OpenBaoKeyManagementService(TestOpenBao.address, TestOpenBao.TOKEN)
        val kekUri = kms.createKey("tenant-$tenant")
        val sql = JdbcTemplate(owner)
        sql.run {
            update("INSERT INTO platform.tenants (id, name, status, kek_uri) VALUES (?, 'acme', 'ACTIVE', ?)", tenant, kekUri)
            update("INSERT INTO platform.tenant_domains (domain, tenant_id) VALUES (?, ?)", HOST, tenant)
        }
        TenantSchemaFactory(owner).create(tenant)
        TenantMigrationRunner(owner).migrateTenant(tenant)
        val runtime = database.role("app_runtime")
        TenantContext.with(TenantContext(tenant, kekUri)) {
            KeyHierarchy(kms, TenantTransaction(runtime), PlatformTransaction(runtime), Duration.ofMinutes(1)).createTenantKey()
        }

        val local = arrayOf("--spring.datasource.url=${database.url}", "--spring.datasource.password=app_runtime")

        fun start(
            vararg overrides: String,
            valkey: String = TestValkey.shared.url,
            ipHmacKey: String = UUID.randomUUID().toString(),
        ): ConfigurableApplicationContext =
            SpringApplication(
                AppApplication::class.java,
                ProbeMessages::class.java,
                ProbeEndpoints::class.java,
                TestDatabaseTokens::class.java,
            ).run(
                "--server.port=0",
                "--management.server.port=0",
                "--SERVER_TLS_CERT=$serverCertificate",
                "--SERVER_TLS_KEY=$serverKey",
                "--spring.datasource.username=app_runtime",
                *if (PROD in overrides || STAGING in overrides) database.deployed() else local,
                "--VALKEY_URL=$valkey",
                "--THROTTLE_IP_HMAC_KEY=$ipHmacKey",
                "--KMS_NEW_KEYS=hcvault",
                "--OPENBAO_ADDRESS=${TestOpenBao.address}",
                "--OPENBAO_TOKEN=${TestOpenBao.TOKEN}",
                "--idp.throttle.default.capacity=$LIMIT",
                "--idp.throttle.valkey.timeout=5s",
                "--idp.throttle.valkey.connect-timeout=10s",
                *overrides,
            )

        fun ConfigurableApplicationContext.get(
            path: String,
            vararg headers: String,
            port: String? = environment.getProperty("local.server.port"),
        ): HttpResponse<String> {
            val request = HttpRequest.newBuilder(URI("https://localhost:$port$path")).header("Host", HOST)
            headers.toList().chunked(2).forEach { (name, value) -> request.header(name, value) }
            return HttpClient
                .newBuilder()
                .sslContext(serverCa.trust())
                .build()
                .send(request.build(), HttpResponse.BodyHandlers.ofString())
        }

        fun ConfigurableApplicationContext.management(path: String) = get(path, port = environment.getProperty("local.management.port"))

        test("over the limit the answer is 429 with Retry-After") {
            start().use { application ->
                repeat(LIMIT) { application.get("/probe/ping").statusCode() shouldBe 200 }

                val refused = application.get("/probe/ping")

                refused.statusCode() shouldBe 429
                refused
                    .headers()
                    .firstValue("Retry-After")
                    .get()
                    .toLong() shouldBeGreaterThan 0
            }
        }

        test("a denied message answers 401 without a principal and 403 with one") {
            start().use { application ->
                application.get("/probe/admin").statusCode() shouldBe 401
                application.get("/probe/member").statusCode() shouldBe 403
            }
        }

        test("the real audit log keeps a denial in the journal of the tenant") {
            start().use { application ->
                val journal = "\"${TenantSchema(tenant).name}\".audit_entries"
                val denials = { sql.queryForObject("SELECT count(*) FROM $journal WHERE actor_type = 'ANONYMOUS'", Int::class.java) }
                val before = denials()

                application.get("/probe/admin").statusCode() shouldBe 401

                denials() shouldBe before?.plus(1)
            }
        }

        test("without Valkey the application starts, stays healthy and answers") {
            start(valkey = DEAD_VALKEY).use { application ->
                val health = application.management("/actuator/health")
                health.statusCode() shouldBe 200
                health.body() shouldContain "\"status\":\"UP\""
                application.management("/actuator/health/readiness").body() shouldContain "\"status\":\"UP\""

                repeat(LIMIT + 1) { application.get("/probe/ping").statusCode() shouldBe 200 }

                application.getBean(MeterRegistry::class.java).counter("idp.throttle.failures").count() shouldBe 1.0
            }
        }

        test("THROTTLE_ENABLED=false removes the decorator and the limiter") {
            start("--THROTTLE_ENABLED=false", valkey = DEAD_VALKEY).use { application ->
                application.getBeansOfType(ThrottleDecorator::class.java).shouldBeEmpty()
                application.getBeansOfType(RateLimiter::class.java).shouldBeEmpty()

                repeat(LIMIT + 1) { application.get("/probe/ping").statusCode() shouldBe 200 }
            }
        }

        test("the prod profile refuses THROTTLE_ENABLED=false") {
            val failure = shouldThrow<Exception> { start(PROD, "--THROTTLE_ENABLED=false") }

            NestedExceptionUtils.getMostSpecificCause(failure).message.shouldNotBeNull() shouldContain "THROTTLE_ENABLED=false"
        }

        test("THROTTLE_MULTIPLIER raises the limits, which still hold") {
            start("--THROTTLE_MULTIPLIER=2").use { application ->
                repeat(LIMIT * 2) { application.get("/probe/ping").statusCode() shouldBe 200 }

                application.get("/probe/ping").statusCode() shouldBe 429
            }
        }

        test("the prod profile refuses THROTTLE_MULTIPLIER") {
            val failure = shouldThrow<Exception> { start(PROD, "--THROTTLE_MULTIPLIER=100") }

            NestedExceptionUtils.getMostSpecificCause(failure).message.shouldNotBeNull() shouldContain "THROTTLE_MULTIPLIER=100"
        }

        test("the prod profile starts with limits on, Valkey over TLS with a password and the address from the edge") {
            start(PROD, PASSWORD, EDGE, "--VALKEY_TLS_CA=$valkeyCa", valkey = TLS_VALKEY).use { application ->
                application.getBean(ThrottleDecorator::class.java).shouldNotBeNull()

                val response = application.get("/probe/ip", VIEWER_HEADER, "[2001:db8::7]:50000", "X-Forwarded-For", "198.51.100.9")
                response.body() shouldBe "2001:db8:0:0:0:0:0:7"
            }
        }

        test("the prod profile refuses to start without CLIENT_IP_HEADER") {
            val failure = shouldThrow<Exception> { start(PROD, PASSWORD, "--VALKEY_TLS_CA=$valkeyCa", valkey = TLS_VALKEY) }

            NestedExceptionUtils.getMostSpecificCause(failure).message.shouldNotBeNull() shouldContain "empty CLIENT_IP_HEADER"
        }

        test("the prod profile refuses a CLIENT_IP_HEADER that a proxy appends to") {
            listOf("X-Forwarded-For", "forwarded").forEach { header ->
                val failure =
                    shouldThrow<Exception> {
                        start(PROD, PASSWORD, "--CLIENT_IP_HEADER=$header", "--VALKEY_TLS_CA=$valkeyCa", valkey = TLS_VALKEY)
                    }

                NestedExceptionUtils.getMostSpecificCause(failure).message.shouldNotBeNull() shouldContain "CLIENT_IP_HEADER=$header"
            }
        }

        test("the prod profile refuses a VALKEY_URL without TLS") {
            val failure = shouldThrow<Exception> { start(PROD, PASSWORD) }

            NestedExceptionUtils.getMostSpecificCause(failure).message.shouldNotBeNull() shouldContain "VALKEY_URL without TLS"
        }

        test("the prod profile refuses Valkey without a password") {
            val failure = shouldThrow<Exception> { start(PROD, "--VALKEY_TLS_CA=$valkeyCa", valkey = TLS_VALKEY) }

            NestedExceptionUtils.getMostSpecificCause(failure).message.shouldNotBeNull() shouldContain "empty VALKEY_PASSWORD"
        }

        test("the prod profile refuses the short HMAC key of the local environment") {
            val failure =
                shouldThrow<Exception> {
                    start(PROD, PASSWORD, "--VALKEY_TLS_CA=$valkeyCa", valkey = TLS_VALKEY, ipHmacKey = "local-throttle-key")
                }

            NestedExceptionUtils.getMostSpecificCause(failure).message.shouldNotBeNull() shouldContain "THROTTLE_IP_HMAC_KEY shorter"
        }

        test("the staging profile starts with the limits off for a load test") {
            val settings = arrayOf(STAGING, PASSWORD, EDGE, "--VALKEY_TLS_CA=$valkeyCa", "--THROTTLE_ENABLED=false")
            start(*settings, valkey = TLS_VALKEY).use { application ->
                application.getBeansOfType(ThrottleDecorator::class.java).shouldBeEmpty()

                repeat(LIMIT + 1) { application.get("/probe/ping").statusCode() shouldBe 200 }
            }
        }

        test("the staging profile starts with limits on like the prod one") {
            start(STAGING, PASSWORD, EDGE, "--VALKEY_TLS_CA=$valkeyCa", valkey = TLS_VALKEY).use { application ->
                application.getBean(ThrottleDecorator::class.java).shouldNotBeNull()
            }
        }

        test("the staging profile refuses THROTTLE_MULTIPLIER") {
            val failure = shouldThrow<Exception> { start(STAGING, "--THROTTLE_MULTIPLIER=100") }

            NestedExceptionUtils.getMostSpecificCause(failure).message.shouldNotBeNull() shouldContain
                "THROTTLE_MULTIPLIER=100 is refused in the staging profile"
        }

        test("the staging profile keeps the checks of the deployment with the limits off") {
            val settings = arrayOf(STAGING, "--THROTTLE_ENABLED=false", "--VALKEY_TLS_CA=$valkeyCa")
            val failures =
                listOf(
                    shouldThrow<Exception> { start(*settings, PASSWORD, EDGE) } to "VALKEY_URL without TLS",
                    shouldThrow<Exception> { start(*settings, EDGE, valkey = TLS_VALKEY) } to "empty VALKEY_PASSWORD",
                    shouldThrow<Exception> { start(*settings, PASSWORD, valkey = TLS_VALKEY) } to "empty CLIENT_IP_HEADER",
                    shouldThrow<Exception> {
                        start(*settings, PASSWORD, EDGE, valkey = TLS_VALKEY, ipHmacKey = "local-throttle-key")
                    } to "THROTTLE_IP_HMAC_KEY shorter",
                )

            failures.forEach { (failure, refusal) ->
                val message = NestedExceptionUtils.getMostSpecificCause(failure).message.shouldNotBeNull()
                message shouldContain refusal
                message shouldContain "staging profile"
            }
        }

        test("a rediss:// VALKEY_URL without VALKEY_TLS_CA does not start") {
            val failure = shouldThrow<Exception> { start(valkey = TLS_VALKEY) }

            NestedExceptionUtils.getMostSpecificCause(failure).message.shouldNotBeNull() shouldContain "needs VALKEY_TLS_CA"
        }

        test("a forged X-Forwarded-For does not change the client address") {
            start().use { application ->
                val peer = application.get("/probe/ip").body()

                application.get("/probe/ip", "X-Forwarded-For", "198.51.100.9").body() shouldBe peer
                application.get("/probe/ip", VIEWER_HEADER, "198.51.100.9:443").body() shouldBe peer
            }
        }

        test("forging X-Forwarded-For does not escape the limit") {
            start().use { application ->
                repeat(LIMIT) { application.get("/probe/ping", "X-Forwarded-For", "198.51.100.$it").statusCode() shouldBe 200 }

                application.get("/probe/ping", "X-Forwarded-For", "198.51.100.99").statusCode() shouldBe 429
            }
        }

        test("the setting names the header the edge overwrites") {
            start("--CLIENT_IP_HEADER=$VIEWER_HEADER").use { application ->
                val response = application.get("/probe/ip", VIEWER_HEADER, "203.0.113.10:50000", "X-Forwarded-For", "198.51.100.9")

                response.body() shouldBe "203.0.113.10"
            }
        }
    })

package idp.ops

import com.zaxxer.hikari.HikariDataSource
import idp.audience.operator.application.WorkingHours
import idp.ops.cli.KMS_CHECK
import idp.ops.cli.runCli
import idp.sharedkernel.testing.OTLP_EXPORT
import idp.sharedkernel.testing.OTLP_SSL_BUNDLES
import idp.sharedkernel.testing.OtlpMetricsReceiver
import idp.sharedkernel.testing.TestCa
import idp.sharedkernel.testing.shutdownBudget
import idp.sharedkernel.throttle.RateLimiter
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.inspectors.forAll
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.maps.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.registry.otlp.OtlpMeterRegistry
import io.opentelemetry.proto.metrics.v1.Metric
import io.opentelemetry.sdk.trace.export.SpanExporter
import org.springframework.boot.runApplication
import org.springframework.boot.ssl.SslBundles
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.core.NestedExceptionUtils
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.cert.X509Certificate
import java.time.Duration
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.sql.DataSource
import kotlin.time.Duration.Companion.seconds

class OpsApplicationTest :
    StringSpec({
        val environment = OpsEnvironment()
        val arguments = environment.arguments

        fun get(
            port: String?,
            path: String,
            scheme: String = "http",
            tls: SSLContext = SSLContext.getDefault(),
        ): HttpResponse<String> =
            HttpClient
                .newBuilder()
                .sslContext(tls)
                .build()
                .send(
                    HttpRequest.newBuilder(URI("$scheme://localhost:$port$path")).build(),
                    HttpResponse.BodyHandlers.ofString(),
                )

        "health answers on the management port only" {
            runApplication<OpsApplication>(*arguments).use { context ->
                val main = context.environment.getProperty("local.server.port")
                val management = context.environment.getProperty("local.management.port")

                val health = get(management, "/actuator/health")
                health.statusCode() shouldBe 200
                health.body() shouldContain "\"status\":\"UP\""

                get(main, "/actuator/health").statusCode() shouldBe 404
            }
        }

        "the pool and the driver bound the wait for a connection and for an answer of the database" {
            runApplication<OpsApplication>(*arguments).use { context ->
                val pool = context.getBean(HikariDataSource::class.java)

                pool.connectionTimeout shouldBe 5_000
                pool.keepaliveTime shouldBe 60_000
                pool.dataSourceProperties["connectTimeout"].toString() shouldBe "5"
                pool.dataSourceProperties["socketTimeout"].toString() shouldBe "15"
                // What the driver made of it, in milliseconds.
                pool.connection.use { it.networkTimeout shouldBe 15_000 }
            }
        }

        "a stopping task finishes its requests before ECS kills it" {
            runApplication<OpsApplication>(*arguments).use { context ->
                context.environment.getProperty("server.shutdown") shouldBe "graceful"
                context.environment.getProperty("spring.lifecycle.timeout-per-shutdown-phase", Duration::class.java)!! shouldBeLessThan
                    shutdownBudget()
            }
        }

        "the management port exposes nothing but health" {
            runApplication<OpsApplication>(*arguments).use { context ->
                val management = context.environment.getProperty("local.management.port")

                get(management, "/actuator/env").statusCode() shouldBe 404
            }
        }

        "with a certificate both ports answer over TLS alone, so the ALB checks health over TLS too" {
            environment.runDeployed("prod", *environment.tlsArguments).use { context ->
                val main = context.environment.getProperty("local.server.port")
                val management = context.environment.getProperty("local.management.port")
                val trust = environment.serverCa.trust()

                get(management, "/actuator/health", "https", trust).statusCode() shouldBe 200
                get(main, "/actuator/health", "https", trust).statusCode() shouldBe 404

                listOf(main, management).forEach { port ->
                    runCatching { get(port, "/actuator/health").statusCode() }.getOrNull() shouldNotBe 200
                }
            }
        }

        "the certificate gauge reports the end of the certificate both ports serve, and NaN without TLS" {
            fun ConfigurableApplicationContext.certificateEnd() =
                getBean(MeterRegistry::class.java).get("idp.tls.certificate.expiry").gauge().value()

            runApplication<OpsApplication>(*environment.tlsArguments).use { context ->
                val port = context.environment.getProperty("local.server.port")!!.toInt()
                val served =
                    (
                        environment.serverCa
                            .trust()
                            .socketFactory
                            .createSocket("localhost", port) as SSLSocket
                    ).use { socket ->
                        socket.startHandshake()
                        socket.session.peerCertificates.first() as X509Certificate
                    }

                context.certificateEnd() shouldBe
                    served.notAfter
                        .toInstant()
                        .epochSecond
                        .toDouble()
            }
            runApplication<OpsApplication>(*arguments).use { it.certificateEnd().isNaN() shouldBe true }
        }

        "TLS without a certificate does not start" {
            shouldThrow<Exception> {
                runApplication<OpsApplication>(*arguments.filterNot { it == "--SERVER_TLS_ENABLED=false" }.toTypedArray())
            }
        }

        listOf("prod", "staging").forEach { profile ->
            "the $profile profile refuses to serve without TLS" {
                val failure = shouldThrow<Exception> { environment.runDeployed(profile, *arguments) }

                NestedExceptionUtils.getMostSpecificCause(failure).message.shouldNotBeNull() shouldContain
                    "SERVER_TLS_ENABLED=false is refused in the $profile profile"
            }
        }

        listOf("0", "-1").forEach { count ->
            "ops does not start when a request would need $count approvals" {
                val failure = shouldThrow<Exception> { runApplication<OpsApplication>(*arguments, "--OPS_REQUIRED_APPROVALS=$count") }

                NestedExceptionUtils.getMostSpecificCause(failure).message.shouldNotBeNull() shouldContain
                    "idp.ops.required-approvals must be at least 1, not $count"
            }
        }

        "the CLI does not start either when a request would need no approval" {
            val failure =
                shouldThrow<Exception> {
                    runCli(listOf("requests"), *environment.settings, "--spring.profiles.active=local", "--OPS_REQUIRED_APPROVALS=0")
                }

            NestedExceptionUtils.getMostSpecificCause(failure).message.shouldNotBeNull() shouldContain
                "idp.ops.required-approvals must be at least 1, not 0"
        }

        "ops does not start when the cap of approvers leaves no room for the approvals and a target" {
            val failure =
                shouldThrow<Exception> {
                    runApplication<OpsApplication>(*arguments, "--OPS_REQUIRED_APPROVALS=3", "--OPS_MAX_APPROVERS=3")
                }

            NestedExceptionUtils.getMostSpecificCause(failure).message.shouldNotBeNull() shouldContain
                "idp.ops.max-approvers must be at least idp.ops.required-approvals + 1, 4, not 3"
        }

        "the CLI does not start either when the cap of approvers is too low" {
            val failure =
                shouldThrow<Exception> {
                    runCli(listOf("requests"), *environment.settings, "--spring.profiles.active=local", "--OPS_MAX_APPROVERS=1")
                }

            NestedExceptionUtils.getMostSpecificCause(failure).message.shouldNotBeNull() shouldContain
                "idp.ops.max-approvers must be at least idp.ops.required-approvals + 1, 2, not 1"
        }

        "ops starts with exactly one approver more than the approvals" {
            runApplication<OpsApplication>(*arguments, "--OPS_REQUIRED_APPROVALS=3", "--OPS_MAX_APPROVERS=4").close()
        }

        "neither ops nor the CLI starts with a negative cooldown of approvers" {
            val service =
                shouldThrow<Exception> { runApplication<OpsApplication>(*replaced(arguments, "--OPS_APPROVER_GRANT_COOLDOWN=-P1D")) }
            val cli =
                shouldThrow<Exception> {
                    runCli(
                        listOf("requests"),
                        *replaced(environment.settings, "--OPS_APPROVER_GRANT_COOLDOWN=-PT1S"),
                        "--spring.profiles.active=local",
                    )
                }

            listOf(service, cli).forEach {
                NestedExceptionUtils.getMostSpecificCause(it).message.shouldNotBeNull() shouldContain
                    "idp.ops.approver-grant-cooldown must not be negative"
            }
        }

        "neither ops nor the CLI starts with a change delay that is not positive" {
            listOf("PT0S", "-PT1H").forEach { delay ->
                val service = shouldThrow<Exception> { runApplication<OpsApplication>(*replaced(arguments, "--OPS_CHANGE_DELAY=$delay")) }
                val cli =
                    shouldThrow<Exception> {
                        runCli(
                            listOf("requests"),
                            *replaced(environment.settings, "--OPS_CHANGE_DELAY=$delay"),
                            "--spring.profiles.active=local",
                        )
                    }

                listOf(service, cli).forEach {
                    NestedExceptionUtils.getMostSpecificCause(it).message.shouldNotBeNull() shouldContain
                        "idp.ops.change-delay must be positive"
                }
            }
        }

        fun withoutDomains(settings: Array<String>) = settings.filterNot { it.startsWith("--OPS_OPERATOR_EMAIL_DOMAINS=") }.toTypedArray()

        "neither ops nor the CLI starts without the corporate domains of operators" {
            val service = shouldThrow<Exception> { runApplication<OpsApplication>(*withoutDomains(arguments)) }
            val cli =
                shouldThrow<Exception> {
                    runCli(
                        listOf("requests"),
                        *withoutDomains(environment.settings),
                        "--spring.profiles.active=local",
                    )
                }

            listOf(service, cli).forAll {
                NestedExceptionUtils.getMostSpecificCause(it).message.shouldNotBeNull() shouldContain "OPS_OPERATOR_EMAIL_DOMAINS"
            }
        }

        listOf("", " , ", "ops@platform.example").forEach { domains ->
            "ops does not start with the corporate domains '$domains'" {
                val failure =
                    shouldThrow<Exception> {
                        runApplication<OpsApplication>(*withoutDomains(arguments), "--OPS_OPERATOR_EMAIL_DOMAINS=$domains")
                    }

                NestedExceptionUtils.getMostSpecificCause(failure).message.shouldNotBeNull() shouldContain
                    "idp.ops.operator-email-domains must"
            }
        }

        fun withoutWorkingHours(settings: Array<String>) = settings.filterNot { it.startsWith("--OPS_WORKING_HOURS_") }.toTypedArray()

        "neither ops nor the CLI starts without the time zone of the working hours" {
            val service = shouldThrow<Exception> { runApplication<OpsApplication>(*withoutWorkingHours(arguments)) }
            val cli =
                shouldThrow<Exception> {
                    runCli(listOf("requests"), *withoutWorkingHours(environment.settings), "--spring.profiles.active=local")
                }

            listOf(service, cli).forAll {
                NestedExceptionUtils.getMostSpecificCause(it).message.shouldNotBeNull() shouldContain "OPS_WORKING_HOURS_ZONE"
            }
        }

        "the working hours default to 10:00 until 15:00 from Monday to Friday" {
            runApplication<OpsApplication>(*withoutWorkingHours(arguments), "--OPS_WORKING_HOURS_ZONE=Europe/Berlin").use {
                val hours = it.getBean(WorkingHours::class.java)

                listOf(hours.zone.id, hours.startText, hours.endText) shouldBe listOf("Europe/Berlin", "10:00", "15:00")
                hours.days.map(WorkingHours::code) shouldBe listOf("MON", "TUE", "WED", "THU", "FRI")
            }
        }

        listOf(
            arrayOf("--OPS_WORKING_HOURS_START=15:00", "--OPS_WORKING_HOURS_END=10:00") to "start must be before",
            arrayOf("--OPS_WORKING_HOURS_ZONE=Mars/Olympus") to "idp.ops.working-hours.zone must",
            arrayOf("--OPS_WORKING_HOURS_DAYS=FRI-MON") to "idp.ops.working-hours.days must",
        ).forEach { (settings, message) ->
            "ops does not start with the working hours ${settings.joinToString(" ")}" {
                val failure = shouldThrow<Exception> { runApplication<OpsApplication>(*replaced(arguments, *settings)) }

                NestedExceptionUtils.getMostSpecificCause(failure).message.shouldNotBeNull() shouldContain message
            }
        }

        "ops does not start without the name of its environment outside the local profile" {
            val unnamed = arguments.filterNot { it.startsWith("--OPS_ENVIRONMENT_LABEL=") }.toTypedArray()

            val failure = shouldThrow<Exception> { runApplication<OpsApplication>(*unnamed) }

            NestedExceptionUtils.getMostSpecificCause(failure).message.shouldNotBeNull() shouldContain
                "OPS_ENVIRONMENT_LABEL must name the environment outside the local profile"
        }

        "the local profile names its environment local, and the CLI needs no name" {
            val unnamed = arguments.filterNot { it.startsWith("--OPS_ENVIRONMENT_LABEL=") }.toTypedArray()

            runApplication<OpsApplication>(*unnamed, "--spring.profiles.active=local").use { context ->
                OpsClient(
                    context.environment.getProperty("local.server.port"),
                ).get("/api/environment").json().get("label").asString() shouldBe
                    "local"
            }
            runCli(listOf(KMS_CHECK), *environment.settings, "--KMS_AWS_REGION=eu-central-1") shouldBe 0
        }

        "one approval, five approvers, a cooldown of 30 days and a change delay of 24 hours are the default" {
            runApplication<OpsApplication>(*arguments).use { context ->
                context.environment.getProperty("idp.ops.required-approvals") shouldBe "1"
                context.environment.getProperty("idp.ops.max-approvers") shouldBe "5"
            }
            runApplication<OpsApplication>(*arguments.filterNot { it.startsWith("--OPS_APPROVER_GRANT_COOLDOWN=") }.toTypedArray()).use {
                it.environment.getProperty("idp.ops.approver-grant-cooldown") shouldBe "P30D"
            }
            runApplication<OpsApplication>(*arguments.filterNot { it.startsWith("--OPS_CHANGE_DELAY=") }.toTypedArray()).use {
                it.environment.getProperty("idp.ops.change-delay") shouldBe "PT24H"
            }
        }

        "ops creates no Valkey adapter" {
            runApplication<OpsApplication>(*arguments).use { context ->
                context.getBeansOfType(RateLimiter::class.java).shouldBeEmpty()
            }
        }

        "traces and metrics leave only for an OTLP endpoint" {
            runApplication<OpsApplication>(*arguments).use { context ->
                context.getBeansOfType(SpanExporter::class.java).shouldBeEmpty()
                context.getBeansOfType(OtlpMeterRegistry::class.java).shouldBeEmpty()
            }
            runApplication<OpsApplication>(*arguments, *OTLP_EXPORT).use { context ->
                context.getBeansOfType(SpanExporter::class.java).shouldNotBeEmpty()
                context.getBeansOfType(OtlpMeterRegistry::class.java).shouldNotBeEmpty()
            }
        }

        "every exporter trusts the CA in OTLP_TLS_CA alone" {
            runApplication<OpsApplication>(*arguments, *OTLP_EXPORT, "--OTLP_TLS_CA=${TestCa("Test collector CA").pem}").use { context ->
                OTLP_SSL_BUNDLES.forEach { context.environment.getProperty(it) shouldBe "otlp" }
                val bundle = context.getBean(SslBundles::class.java).getBundle("otlp")
                val store = bundle.stores.trustStore.shouldNotBeNull()
                store.aliases().toList().map { (store.getCertificate(it) as X509Certificate).subjectX500Principal.name } shouldBe
                    listOf("CN=Test collector CA")
            }
        }

        "requests export a base-2 exponential histogram of their latency, and other timers no buckets" {
            OtlpMetricsReceiver().use { collector ->
                runApplication<OpsApplication>(*arguments, *collector.arguments).use { context ->
                    eventually(10.seconds) {
                        // An export carries what the last second recorded and drops what a late one missed, so every try records again.
                        get(context.environment.getProperty("local.server.port"), "/nothing")
                        context.getBean(DataSource::class.java).connection.close()
                        val metrics = collector.metrics()
                        metrics.filter { it.name == "http.server.requests" }.shouldNotBeEmpty().forAll {
                            it.dataCase shouldBe Metric.DataCase.EXPONENTIAL_HISTOGRAM
                        }
                        metrics.filter { it.dataCase == Metric.DataCase.HISTOGRAM }.shouldNotBeEmpty().forAll { metric ->
                            metric.histogram.dataPointsList.forAll { it.explicitBoundsList.shouldBeEmpty() }
                        }
                    }
                }
            }
        }
    })

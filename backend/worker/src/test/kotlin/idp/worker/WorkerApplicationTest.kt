package idp.worker

import com.zaxxer.hikari.HikariDataSource
import idp.audit.application.AuditService
import idp.audit.application.OperatorAuditService
import idp.catalog.application.CatalogEvents
import idp.federation.application.FederationEvents
import idp.federation.application.FederationService
import idp.federation.spMetadata
import idp.identity.application.IdentityEvents
import idp.operators.application.OperatorEvents
import idp.outbound.application.OutboundService
import idp.outbound.testing.FakeScimServer
import idp.outbound.testing.ScimAnswer
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.crypto.FieldCipher
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.erasure.ErasureJournal
import idp.sharedkernel.erasure.adapter.FileErasureJournal
import idp.sharedkernel.migration.TenantSchema
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.scheduling.TenantCleanup
import idp.sharedkernel.tenant.Entitlements
import idp.sharedkernel.tenant.Plan
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.tenant.TenantStatus
import idp.sharedkernel.testing.OTLP_EXPORT
import idp.sharedkernel.testing.OTLP_SSL_BUNDLES
import idp.sharedkernel.testing.TestCa
import idp.sharedkernel.testing.TestMailpit
import idp.sharedkernel.testing.shutdownBudget
import idp.sharedkernel.throttle.RateLimiter
import idp.tenancy.application.RequestChannel
import idp.tenancy.application.TenancyEvents
import idp.tenancy.application.TenancyService
import idp.tenancy.application.TenantCreation
import idp.worker.handlers.ErasureJournalHandler
import idp.worker.handlers.OperatorAlertMailHandler
import idp.worker.handlers.OperatorChangeDueHandler
import idp.worker.handlers.ProductOutageMailHandler
import idp.worker.handlers.TenantRequestDueHandler
import idp.worker.offboarding.TenantOffboardingProcess
import idp.worker.seed.LOCAL_APPROVER
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.maps.shouldBeEmpty
import io.kotest.matchers.maps.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.micrometer.registry.otlp.OtlpMeterRegistry
import io.opentelemetry.sdk.trace.export.SpanExporter
import org.springframework.boot.runApplication
import org.springframework.boot.ssl.SslBundles
import org.springframework.core.NestedExceptionUtils
import org.springframework.mail.javamail.JavaMailSender
import org.springframework.mail.javamail.JavaMailSenderImpl
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.cert.X509Certificate
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

private val ALL: (String, Instant) -> Boolean = { _, _ -> true }

private fun creation() = TenantCreation("Acme", null, null, "admin@acme.example", Entitlements(Plan.FREE))

class WorkerApplicationTest :
    StringSpec({
        val environment = WorkerEnvironment()
        val arguments = environment.arguments

        /** [arguments] with [setting] in place of its own, since Spring would join the two with a comma. */
        fun replaced(setting: String) =
            arguments.filterNot { it.substringBefore('=') == setting.substringBefore('=') }.toTypedArray() + setting

        "health answers on the management port" {
            runApplication<WorkerApplication>(*arguments).use { context ->
                val port = context.environment.getProperty("local.server.port")

                val health =
                    HttpClient
                        .newHttpClient()
                        .send(
                            HttpRequest.newBuilder(URI("http://localhost:$port/actuator/health")).build(),
                            HttpResponse.BodyHandlers.ofString(),
                        )

                health.statusCode() shouldBe 200
                health.body() shouldContain "\"status\":\"UP\""
            }
        }

        "an unreachable mail server does not fail health" {
            runApplication<WorkerApplication>(
                *arguments,
                "--spring.mail.host=127.0.0.1",
                "--spring.mail.port=1",
            ).use { context ->
                val port = context.environment.getProperty("local.server.port")

                val health =
                    HttpClient
                        .newHttpClient()
                        .send(
                            HttpRequest.newBuilder(URI("http://localhost:$port/actuator/health")).build(),
                            HttpResponse.BodyHandlers.ofString(),
                        )

                health.statusCode() shouldBe 200
            }
        }

        "the pool and the driver bound the wait for a connection and for an answer of the database" {
            runApplication<WorkerApplication>(*arguments).use { context ->
                val pool = context.getBean(HikariDataSource::class.java)

                pool.connectionTimeout shouldBe 5_000
                pool.keepaliveTime shouldBe 60_000
                pool.dataSourceProperties["connectTimeout"].toString() shouldBe "5"
                pool.dataSourceProperties["socketTimeout"].toString() shouldBe "90"
                // What the driver made of it, in milliseconds.
                pool.connection.use { it.networkTimeout shouldBe 90_000 }
            }
        }

        "a deployed worker takes no local address as a service of a customer" {
            shouldThrowAny { environment.runDeployed("staging", "--idp.mail.ses-region=eu-central-1", "--EGRESS_ALLOW_LOCAL=true").close() }
                .let(NestedExceptionUtils::getMostSpecificCause)
                .message shouldContain "refused as services"
        }

        "a deployed worker starts only with the way out through the proxy" {
            listOf("prod", "staging").forEach { profile ->
                shouldThrowAny { environment.runDeployed(profile, "--MAIL_SES_REGION=eu-central-1", "--idp.egress.proxy=").close() }
                    .let(NestedExceptionUtils::getMostSpecificCause)
                    .message shouldContain "EGRESS_PROXY is missing"
            }
        }

        "services that do not answer hold up no other event" {
            val environment = WorkerEnvironment()
            FakeScimServer().use { server ->
                runApplication<WorkerApplication>(*environment.arguments, "--EGRESS_ALLOW_LOCAL=true").use { context ->
                    val tenant = environment.database.tenantSchema()
                    val kek = environment.kms.createKey("tenant-${UUID.randomUUID()}")
                    environment.jdbc.update(
                        "INSERT INTO platform.tenants (id, name, status, plan, kek_uri) VALUES (?, 'Acme', 'ACTIVE', 'HUB', ?)",
                        tenant,
                        kek,
                    )
                    val admin = Actor.User(UUID.randomUUID())
                    server.answer = { ScimAnswer(503, delayMillis = 5_000) }
                    TenantContext.with(TenantContext(tenant, kek)) {
                        context.getBean(KeyHierarchy::class.java).createTenantKey()
                        repeat(6) {
                            val sp =
                                context
                                    .getBean(FederationService::class.java)
                                    .registerServiceProvider("Wiki $it", spMetadata("https://$it.test").toByteArray(), admin)
                            context.getBean(OutboundService::class.java).connect(sp, server.url, "token", admin)
                        }
                    }
                    eventually(5.seconds) { server.calls.size shouldBe 4 }

                    TenantContext.with(TenantContext(tenant, kek)) {
                        val group = context.getBean(FederationService::class.java)
                        group.removeServiceProvider(group.serviceProviders().first().id, admin)
                    }

                    eventually(2.seconds) {
                        environment.jdbc.queryForObject(
                            "SELECT status FROM platform.outbox WHERE event_type = ?",
                            String::class.java,
                            FederationEvents.SP_REMOVED,
                        ) shouldBe "DONE"
                    }
                    server.calls.size shouldBe 4
                }
            }
        }

        "a stopping worker finishes its requests and its running jobs before ECS kills it" {
            runApplication<WorkerApplication>(*arguments).use { context ->
                val settings = context.environment
                settings.getProperty("server.shutdown") shouldBe "graceful"
                settings.getProperty("spring.task.scheduling.shutdown.await-termination") shouldBe "true"
                val phase = settings.getProperty("spring.lifecycle.timeout-per-shutdown-phase", Duration::class.java)!!
                val jobs = settings.getProperty("spring.task.scheduling.shutdown.await-termination-period", Duration::class.java)!!
                phase.plus(jobs) shouldBeLessThan shutdownBudget()
            }
        }

        "worker creates no Valkey adapter" {
            runApplication<WorkerApplication>(*arguments).use { context ->
                context.getBeansOfType(RateLimiter::class.java).shouldBeEmpty()
            }
        }

        "accepted SAML requests and their IDs are cleaned up by a job" {
            runApplication<WorkerApplication>(*arguments).use { context ->
                context.getBeansOfType(TenantCleanup::class.java).values.map { it.name } shouldContain "saml-requests"
            }
        }

        "traces and metrics leave only for an OTLP endpoint" {
            runApplication<WorkerApplication>(*arguments).use { context ->
                context.getBeansOfType(SpanExporter::class.java).shouldBeEmpty()
                context.getBeansOfType(OtlpMeterRegistry::class.java).shouldBeEmpty()
            }
            runApplication<WorkerApplication>(*arguments, *OTLP_EXPORT).use { context ->
                context.getBeansOfType(SpanExporter::class.java).shouldNotBeEmpty()
                context.getBeansOfType(OtlpMeterRegistry::class.java).shouldNotBeEmpty()
            }
        }

        "every exporter trusts the CA in OTLP_TLS_CA alone" {
            runApplication<WorkerApplication>(*arguments, *OTLP_EXPORT, "--OTLP_TLS_CA=${TestCa("Test collector CA").pem}").use { context ->
                OTLP_SSL_BUNDLES.forEach { context.environment.getProperty(it) shouldBe "otlp" }
                val bundle = context.getBean(SslBundles::class.java).getBundle("otlp")
                val store = bundle.stores.trustStore.shouldNotBeNull()
                store.aliases().toList().map { (store.getCertificate(it) as X509Certificate).subjectX500Principal.name } shouldBe
                    listOf("CN=Test collector CA")
            }
        }

        "the prod profile refuses to export over plain HTTP" {
            val failure =
                shouldThrowAny {
                    environment.runDeployed("prod", *OTLP_EXPORT, "--MAIL_SES_REGION=eu-central-1")
                }

            NestedExceptionUtils.getMostSpecificCause(failure).message.shouldNotBeNull() shouldContain
                "An OTLP endpoint without TLS is refused in the prod profile"
        }

        "a deployed worker starts only with the region of SES" {
            listOf("prod", "staging").forEach { profile ->
                shouldThrowAny {
                    environment.runDeployed(profile)
                }.stackTraceToString() shouldContain "MAIL_SES_REGION is missing"
                environment.runDeployed(profile, "--MAIL_SES_REGION=eu-central-1").close()
            }
        }

        "the audit log of worker writes to the tenant journal" {
            runApplication<WorkerApplication>(*arguments).use { context ->
                context.getBean(AuditLog::class.java).shouldBeInstanceOf<AuditService>()
            }
        }

        "new keys need a configured adapter" {
            shouldThrowAny { runApplication<WorkerApplication>(*arguments, "--KMS_NEW_KEYS=aws-kms") }
        }

        "Terraform sets how long a KEK replaced by a move is kept" {
            runApplication<WorkerApplication>(*arguments, "--KMS_PREVIOUS_KEK_RETENTION=45d").use { context ->
                context.environment.getProperty("idp.kms.previous-kek-retention", Duration::class.java) shouldBe Duration.ofDays(45)
            }
        }

        "worker does not start with a retention that is no duration" {
            shouldThrowAny { runApplication<WorkerApplication>(*arguments, "--KMS_PREVIOUS_KEK_RETENTION=forever") }
        }

        "worker does not start without an erasure journal" {
            val withoutJournal = arguments.filterNot { it.startsWith("--ERASURE_JOURNAL_FILE=") }.toTypedArray()

            shouldThrowAny { runApplication<WorkerApplication>(*withoutJournal) }.stackTraceToString() shouldContain
                "The erasure journal needs either a bucket or a file"
        }

        "worker does not start without the corporate domains of operators, nor with an empty list" {
            val withoutDomains = arguments.filterNot { it.startsWith("--OPS_OPERATOR_EMAIL_DOMAINS=") }.toTypedArray()

            shouldThrowAny { runApplication<WorkerApplication>(*withoutDomains) }.stackTraceToString() shouldContain
                "OPS_OPERATOR_EMAIL_DOMAINS"
            shouldThrowAny {
                runApplication<WorkerApplication>(
                    *withoutDomains,
                    "--OPS_OPERATOR_EMAIL_DOMAINS=",
                )
            }.stackTraceToString() shouldContain
                "idp.ops.operator-email-domains must"
        }

        "worker applies scheduled operator changes under the settings of ops, and refuses to start under ones ops would refuse" {
            runApplication<WorkerApplication>(*arguments).use { context ->
                context.getBean(OperatorChangeDueHandler::class.java).eventType shouldBe OperatorEvents.CHANGE_DUE
            }
            mapOf(
                "--OPS_CHANGE_DELAY=PT0S" to "idp.ops.change-delay must be positive",
                "--OPS_REQUIRED_APPROVALS=0" to "idp.ops.required-approvals must be at least 1",
                "--OPS_MAX_APPROVERS=1" to "idp.ops.max-approvers must be at least idp.ops.required-approvals + 1",
                "--OPS_APPROVER_GRANT_COOLDOWN=-P1D" to "idp.ops.approver-grant-cooldown must not be negative",
            ).forEach { (setting, refusal) ->
                shouldThrowAny { runApplication<WorkerApplication>(*replaced(setting)) }.stackTraceToString() shouldContain refusal
            }
        }

        "a deployed worker applies scheduled re-invites by the rule of operators alone, never counting the local approver" {
            val platform = PlatformTransaction(environment.database.role("ops_runtime"))
            val ops =
                TenancyService(
                    platform,
                    OperatorAuditService(platform),
                    OutboxPublisher(),
                    FieldCipher.platform(environment.kms, environment.platformKekUri),
                    "idp.test",
                    changeDelay = Duration.ZERO,
                )
            val tenant = UUID.randomUUID()
            environment.jdbc.update("INSERT INTO platform.tenants (id, name, status) VALUES (?, 'Acme', 'ACTIVE')", tenant)
            val id =
                ops.requestReinvite(
                    tenant,
                    "new.admin@acme.test",
                    Actor.Operator("arn:aws:iam::123456789012:user/ada"),
                    RequestChannel.CLI,
                )
            ops.approveRequest(id, LOCAL_APPROVER, 1, counts = ALL)

            runApplication<WorkerApplication>(*arguments).use { context ->
                context.getBean(TenantRequestDueHandler::class.java).eventType shouldBe TenancyEvents.REQUEST_DUE
                eventually(30.seconds) {
                    environment.jdbc.queryForObject(
                        "SELECT status FROM platform.tenant_requests WHERE id = ?",
                        String::class.java,
                        id,
                    ) shouldBe
                        "FAILED"
                }
            }
        }

        "worker mails the alerts of both contexts, and does not start without one security address and the zone of the working hours" {
            runApplication<WorkerApplication>(*arguments).use { context ->
                context
                    .getBeansOfType(
                        OperatorAlertMailHandler::class.java,
                    ).values
                    .map { it.eventType to it.name } shouldContainExactlyInAnyOrder
                    listOf(
                        OperatorEvents.ALERT to "operator-alert-mail",
                        CatalogEvents.ALERT to "catalog-alert-mail",
                        TenancyEvents.REQUEST_ALERT to "tenant-request-alert-mail",
                    )
                context.getBean(ProductOutageMailHandler::class.java).eventType shouldBe CatalogEvents.OUTAGE
                context.getBean(ProductOutageJob::class.java).interval shouldBe Duration.ofMinutes(15)
            }
            listOf("--OPS_SECURITY_ALERT_EMAIL=", "--OPS_WORKING_HOURS_ZONE=").forEach { setting ->
                val without = arguments.filterNot { it.startsWith(setting) }.toTypedArray()
                shouldThrowAny { runApplication<WorkerApplication>(*without) }.stackTraceToString() shouldContain
                    setting.drop(2).dropLast(1)
            }
            mapOf(
                "--OPS_SECURITY_ALERT_EMAIL=security" to "idp.ops.security-alert-email must be one email address",
                "--OPS_SECURITY_ALERT_EMAIL=a@ops.test,b@ops.test" to "idp.ops.security-alert-email must be one email address",
                "--OPS_WORKING_HOURS_ZONE=Mars/Olympus" to "idp.ops.working-hours.zone must name a time zone",
            ).forEach { (setting, refusal) ->
                shouldThrowAny { runApplication<WorkerApplication>(*replaced(setting)) }.stackTraceToString() shouldContain refusal
            }
        }

        "the offboarding and the user erasure listen to their events through the beans of worker" {
            runApplication<WorkerApplication>(*arguments).use { context ->
                context.getBean(TenantOffboardingProcess::class.java).eventType shouldBe TenancyEvents.OFFBOARDING_STARTED
                context.getBean(ErasureJournalHandler::class.java).eventType shouldBe IdentityEvents.ERASED
                context.getBean(ErasureJournal::class.java).shouldBeInstanceOf<FileErasureJournal>()
            }
        }

        "an approved tenant becomes active through the outbox" {
            val operator = environment.operatorService()
            val request = operator.submitCreation(creation(), Actor.Operator("alice"), RequestChannel.API)

            runApplication<WorkerApplication>(*arguments).use { context ->
                operator.approveRequest(request, Actor.Operator("bob"), 1, counts = ALL)
                val tenant =
                    operator
                        .request(request)
                        .shouldNotBeNull()
                        .tenantId
                        .shouldNotBeNull()

                eventually(30.seconds) { context.getBean(TenancyService::class.java).tenant(tenant)?.status shouldBe TenantStatus.ACTIVE }
            }
        }

        "the first admin of an approved tenant gets the invitation through the beans of worker" {
            val isolated = WorkerEnvironment()
            val operator = isolated.operatorService()
            val request = operator.submitCreation(creation(), Actor.Operator("alice"), RequestChannel.API)
            val mailpit = TestMailpit.start()

            mailpit.use {
                runApplication<WorkerApplication>(
                    *isolated.arguments,
                    "--spring.mail.host=${mailpit.host}",
                    "--spring.mail.port=${mailpit.smtpPort}",
                    "--spring.mail.properties.mail.smtp.auth=false",
                    "--spring.mail.properties.mail.smtp.starttls.enable=false",
                    "--spring.mail.properties.mail.smtp.starttls.required=false",
                ).use {
                    operator.approveRequest(request, Actor.Operator("bob"), 1, counts = ALL)

                    eventually(30.seconds) {
                        mailpit
                            .messages()
                            .single()
                            .to
                            .shouldContainExactly("admin@acme.example")
                    }
                    mailpit.messages().single().from shouldBe "no-reply@$BASE_DOMAIN"
                }
            }
        }

        "the SMTP client verifies the host name and refuses TLS older than 1.2" {
            runApplication<WorkerApplication>(*arguments).use { context ->
                val settings = (context.getBean(JavaMailSender::class.java) as JavaMailSenderImpl).javaMailProperties

                settings["mail.smtp.ssl.checkserveridentity"].toString() shouldBe "true"
                settings["mail.smtp.ssl.protocols"] shouldBe "TLSv1.3 TLSv1.2"
            }
        }

        "the timer runs the outbox cleanup and a cleanup job per tenant cleanup" {
            val isolated = WorkerEnvironment()
            val tenant = TenantContext(isolated.database.tenantSchema(), null)
            isolated.jdbc.update("INSERT INTO platform.tenants (id, name, status) VALUES (?, 'tenant', 'ACTIVE')", tenant.tenantId)
            val user = UUID.randomUUID()
            isolated.jdbc.update(
                "INSERT INTO \"${TenantSchema(tenant.tenantId).name}\".users (id, email_index, email_ciphertext, role, status) " +
                    "VALUES (?, ?, ?, 'USER', 'ACTIVE')",
                user,
                user.toString().toByteArray(),
                user.toString().toByteArray(),
            )
            isolated.trustDevice(tenant, user)
            isolated.trustDevice(tenant, user, expiresAt = Instant.now().minusSeconds(1))

            runApplication<WorkerApplication>(*isolated.arguments, "--idp.jobs.tick-interval=PT0.05S").use {
                eventually(30.seconds) {
                    isolated.jdbc.queryForList("SELECT name FROM platform.scheduled_locks", String::class.java) shouldContainAll
                        listOf(
                            "cleanup:outbox",
                            "cleanup:processed-events",
                            "cleanup:invitations",
                            "cleanup:flows",
                            "cleanup:sso-sessions",
                            "cleanup:trusted-devices",
                        )
                    isolated.devices(tenant) shouldBe 1
                }
            }
        }
    })

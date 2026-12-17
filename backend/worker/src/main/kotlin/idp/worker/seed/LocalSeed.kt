package idp.worker.seed

import idp.audit.application.OperatorAuditService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.crypto.FieldCipher
import idp.sharedkernel.crypto.KeyManagementService
import idp.sharedkernel.domain.DomainRuleViolation
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.tenant.Plan
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantResolver
import idp.sharedkernel.tenant.TenantStatus
import idp.tenancy.application.NewApplication
import idp.tenancy.application.TenancyService
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.context.annotation.Profile
import org.springframework.core.annotation.Order
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** `acme` holds the fixtures and every paid part of the console, `globex` shows the free base. */
private val TENANTS = mapOf("acme" to Plan.HUB, "globex" to Plan.FREE)
private const val LOCAL_OPERATOR_CONTACT = "operator@ops-sso.test"
private val OPERATOR = Actor.Operator("local-seed")
private val TIMEOUT: Duration = Duration.ofMinutes(2)
private val POLL_INTERVAL: Duration = Duration.ofMillis(100)

/**
 * Applies and approves as `ops` does, so a local tenant is provisioned from the same event as a real one. The same goes for the
 * service tenant, whose first operator is `operator@ops-sso.test`.
 * The wait holds readiness back, which keeps `make up` from returning before the tenants exist.
 */
@Component
@Profile("local")
@Order(1)
class LocalSeed(
    @Value("\${idp.provisioner.url}") url: String,
    @Value("\${idp.provisioner.username}") username: String,
    @Value("\${idp.provisioner.password}") password: String,
    @Value("\${idp.kms.platform-kek-uri}") platformKekUri: String,
    @Value("\${idp.tenants.base-domain}") private val baseDomain: String,
    kms: KeyManagementService,
    private val tenancy: TenancyService,
) : ApplicationRunner {
    private val platform = PlatformTransaction(DriverManagerDataSource(url, username, password))
    private val operator =
        TenancyService(
            platform,
            OperatorAuditService(platform),
            OutboxPublisher(),
            FieldCipher.platform(kms, platformKekUri),
            baseDomain,
        )

    private val tenants = TenantResolver(platform, Duration.ZERO)

    /**
     * A tenant gets its plan once active, as the operator would give it. Every start gives it again to an active tenant that lacks it,
     * so a start that died before is made good and acme stays the tenant of every paid part: `globex` is the one to try FREE on.
     */
    override fun run(args: ApplicationArguments) {
        val created = TENANTS.keys.mapNotNull(::approve)
        awaitActive(created + listOfNotNull(bootstrap()))
        TENANTS.filterValues { it != Plan.FREE }.forEach { (subdomain, plan) ->
            val tenant = tenants.resolve("$subdomain.$baseDomain") ?: return@forEach
            if (tenant.status == TenantStatus.ACTIVE && tenant.entitlements.plan != plan) operator.changePlan(tenant.id, plan, OPERATOR)
        }
    }

    /** The service tenant, as the bootstrap of the CLI makes it, so `ops` has an IdP once `make up` returns. */
    private fun bootstrap(): UUID? =
        try {
            platform.execute {
                val application = operator.bootstrapServiceTenant("Platform", LOCAL_OPERATOR_CONTACT, OPERATOR)
                checkNotNull(operator.application(application)).tenantId
            }
        } catch (_: DomainRuleViolation) {
            null
        }

    /** Null when the subdomain is taken, which means an earlier start got here first. */
    private fun approve(subdomain: String): UUID? =
        try {
            platform.execute {
                val name = subdomain.replaceFirstChar { it.uppercase() }
                val application = operator.submit(NewApplication(name, subdomain, "admin@$subdomain.test"), OPERATOR)
                operator.approve(application, OPERATOR)
                checkNotNull(operator.application(application)).tenantId
            }
        } catch (_: DomainRuleViolation) {
            null
        }

    private fun awaitActive(tenants: List<UUID>) {
        val deadline = Instant.now().plus(TIMEOUT)
        while (tenants.any { tenancy.tenant(it)?.status != TenantStatus.ACTIVE }) {
            check(Instant.now().isBefore(deadline)) { "Local tenants did not become active within $TIMEOUT" }
            Thread.sleep(POLL_INTERVAL)
        }
    }
}

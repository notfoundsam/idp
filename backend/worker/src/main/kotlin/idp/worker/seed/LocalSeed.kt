package idp.worker.seed

import idp.audit.application.OperatorAuditService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.crypto.FieldCipher
import idp.sharedkernel.crypto.KeyManagementService
import idp.sharedkernel.domain.DomainRuleViolation
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.tenant.Entitlements
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.Plan
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantStatus
import idp.tenancy.application.TenancyService
import idp.tenancy.application.TenantCreation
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

/** `acme` holds the fixtures and every paid part of the console, `globex` shows the free base and keeps its address. */
private val TENANTS =
    mapOf(
        "acme" to Entitlements(Plan.HUB),
        "globex" to Entitlements(Plan.FREE, setOf(Feature.CUSTOM_SUBDOMAIN)),
    )
private const val LOCAL_OPERATOR_CONTACT = "operator@ops-sso.test"
private val OPERATOR = Actor.Operator("local-seed")
private val APPROVER = Actor.Operator("local-seed-approver")
private const val REQUIRED_APPROVALS = 1
private val TIMEOUT: Duration = Duration.ofMinutes(2)
private val POLL_INTERVAL: Duration = Duration.ofMillis(100)

/**
 * Requests and approves as two operators of `ops` do, so a local tenant is provisioned from the same event as a real one. The same goes
 * for the service tenant, whose first operator is `operator@ops-sso.test`.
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

    /** A tenant that exists already is left as it is, whatever was changed on it since. */
    override fun run(args: ApplicationArguments) {
        val created = TENANTS.mapNotNull { (subdomain, entitlements) -> create(subdomain, entitlements) }
        awaitActive(created + listOfNotNull(bootstrap()))
    }

    /** The service tenant, as the bootstrap of the CLI makes it, so `ops` has an IdP once `make up` returns. */
    private fun bootstrap(): UUID? =
        try {
            operator.bootstrapServiceTenant("Platform", LOCAL_OPERATOR_CONTACT, OPERATOR).tenantId
        } catch (_: DomainRuleViolation) {
            null
        }

    /** Null when the subdomain is taken, which means an earlier start got here first. One transaction, so no request stays pending. */
    private fun create(
        subdomain: String,
        entitlements: Entitlements,
    ): UUID? =
        try {
            platform.execute {
                val name = subdomain.replaceFirstChar { it.uppercase() }
                val creation = TenantCreation(name, null, subdomain, "admin@$subdomain.test", entitlements)
                val request = operator.submitCreation(creation, OPERATOR)
                operator.approveRequest(request, APPROVER, REQUIRED_APPROVALS)
                checkNotNull(operator.request(request, REQUIRED_APPROVALS)?.tenantId)
            }
        } catch (_: DomainRuleViolation) {
            null
        }

    private fun awaitActive(ids: List<UUID>) {
        val deadline = Instant.now().plus(TIMEOUT)
        while (ids.any { tenancy.tenant(it)?.status != TenantStatus.ACTIVE }) {
            check(Instant.now().isBefore(deadline)) { "Local tenants did not become active within $TIMEOUT" }
            Thread.sleep(POLL_INTERVAL)
        }
    }
}

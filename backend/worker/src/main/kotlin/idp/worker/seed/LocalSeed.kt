package idp.worker.seed

import idp.audit.application.OperatorAuditService
import idp.catalog.application.CatalogService
import idp.catalog.application.ProductSettings
import idp.catalog.application.ReleasedAttribute
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.crypto.KeyManagementService
import idp.sharedkernel.domain.DomainRuleViolation
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.tenant.Entitlements
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.Plan
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantStatus
import idp.tenancy.application.RequestChannel
import idp.tenancy.application.TenancyService
import idp.tenancy.application.TenantCreation
import idp.worker.operatorJournalTenancy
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
private val TIMEOUT: Duration = Duration.ofMinutes(2)
private val POLL_INTERVAL: Duration = Duration.ofMillis(100)

/** A product of the platform with nothing behind its pages: the e2e tests answer there themselves. `acme` holds it, `globex` does not. */
private const val PRODUCT = "Handbook"

/** Where `dev-tools/scim` plays the product and keeps its accounts, only inside the compose network. */
private const val PRODUCT_SCIM = "http://scim:8080/handbook/scim/v2"

/** The private half is in `frontend/e2e/support/product.ts`, which calls the API as the backend of the product. */
private val PRODUCT_KEY =
    """
    -----BEGIN PUBLIC KEY-----
    MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEicBp149QODvMkTbrxTuagXBz7eXE
    YcedTd9pYDQI4Vwc0upGhEWvKGnAn2Uwy0/L7vh4YwS5tpQ3fcVaMZ9tlA==
    -----END PUBLIC KEY-----
    """.trimIndent()
private val PRODUCT_AUTHOR = Actor.Operator("00000000-0000-4000-8000-000000000001")
private val PRODUCT_APPROVER = Actor.Operator("00000000-0000-4000-8000-000000000002")

/**
 * Requests and approves as two operators of `ops` do, so a local tenant is provisioned from the same event as a real one.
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
    @Value("\${idp.ops.change-delay}") changeDelay: Duration,
    @Value("\${idp.egress.allow-local}") private val localServices: Boolean,
    kms: KeyManagementService,
    private val tenancy: TenancyService,
) : ApplicationRunner {
    private val platform = PlatformTransaction(DriverManagerDataSource(url, username, password))
    private val operator = operatorJournalTenancy(platform, kms, platformKekUri, baseDomain, changeDelay)
    private val catalog =
        CatalogService(
            platform,
            OperatorAuditService(platform),
            OutboxPublisher(),
            LOCAL_REQUIRED_APPROVALS,
            Duration.ZERO,
            localServices = localServices,
        )

    /** A tenant that exists already is left as it is, whatever was changed on it since. */
    override fun run(args: ApplicationArguments) {
        val handbook = product()
        val created =
            TENANTS.mapNotNull { (subdomain, entitlements) ->
                create(subdomain, entitlements, if (subdomain == "acme") setOf(handbook) else emptySet())
            }
        awaitActive(created)
    }

    /**
     * Registered without the delay, and once: a later start finds it. One transaction, so the outbox of this `worker` cannot apply the
     * change first.
     */
    private fun product(): UUID {
        fun registered() = catalog.products().find { it.settings.name == PRODUCT }?.id
        registered()?.let { return it }
        val settings =
            ProductSettings(
                PRODUCT,
                "https://handbook.$baseDomain/acs",
                attributes = setOf(ReleasedAttribute.EMAIL),
                scimUrl = PRODUCT_SCIM.takeIf { localServices },
            )
        platform.execute {
            val change = catalog.submitRegister("https://handbook.$baseDomain/saml", settings, PRODUCT_KEY, PRODUCT_AUTHOR)
            catalog.approveChange(change, PRODUCT_APPROVER, counts = EVERY_APPROVAL_COUNTS)
            catalog.applyScheduled(change, version = 1, EVERY_APPROVAL_COUNTS)
        }
        return checkNotNull(registered())
    }

    /** Null when the subdomain is taken, which means an earlier start got here first. One transaction, so no request stays pending. */
    private fun create(
        subdomain: String,
        entitlements: Entitlements,
        products: Set<UUID>,
    ): UUID? =
        try {
            platform.execute {
                val name = subdomain.replaceFirstChar { it.uppercase() }
                val creation = TenantCreation(name, null, subdomain, "admin@$subdomain.test", entitlements, products)
                val request = operator.submitCreation(creation, LOCAL_AUTHOR, RequestChannel.API)
                operator.approveRequest(request, LOCAL_APPROVER, LOCAL_REQUIRED_APPROVALS, counts = EVERY_APPROVAL_COUNTS)
                checkNotNull(operator.request(request)?.tenantId)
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

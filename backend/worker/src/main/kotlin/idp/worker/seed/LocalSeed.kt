package idp.worker.seed

import idp.sharedkernel.crypto.KeyManagementService
import idp.sharedkernel.domain.DomainRuleViolation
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

/**
 * Products of the platform, which `dev-tools/scim` plays, their pages included, by the body of their public key. The private halves are
 * hashes of a phrase with the name, see `dev-tools/scim/idp.mjs`. `acme` holds both, `globex` none.
 */
private val PRODUCTS =
    mapOf(
        "Expenses" to
            "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEF4BTOFJzaMzKIxjLodWT8uwHSZc+" +
            "dU4xPsfsIJ2bGzIoD7+as3OZdN281V7UZstNxpOljQYk+9FV8gEt8S9j/Q==",
        "Time Clock" to
            "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEh9BjE895OnayJW+2rQ3TeCeAt1n7" +
            "wDkM44LhuT7bT1C74uX9L1/iQef4nM+btTeZ7F3j0bCuciRu1GDqClymCg==",
    )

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
    @Value("\${idp.tenants.base-domain}") baseDomain: String,
    @Value("\${idp.ops.change-delay}") changeDelay: Duration,
    @Value("\${idp.egress.allow-local}") localServices: Boolean,
    kms: KeyManagementService,
    private val tenancy: TenancyService,
) : ApplicationRunner {
    private val platform = PlatformTransaction(DriverManagerDataSource(url, username, password))
    private val operator = operatorJournalTenancy(platform, kms, platformKekUri, baseDomain, changeDelay)
    private val products = LocalProducts(platform, baseDomain, localServices)

    /** A tenant that exists already is left as it is, whatever was changed on it since. */
    override fun run(args: ApplicationArguments) {
        val held = PRODUCTS.map { (name, key) -> products.register(name, pem(key)) }.toSet()
        val created =
            TENANTS.mapNotNull { (subdomain, entitlements) ->
                create(subdomain, entitlements, if (subdomain == "acme") held else emptySet())
            }
        awaitActive(created)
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

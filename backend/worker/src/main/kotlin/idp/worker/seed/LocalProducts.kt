package idp.worker.seed

import idp.audit.application.OperatorAuditService
import idp.catalog.application.CatalogService
import idp.catalog.application.ProductSettings
import idp.catalog.application.ReleasedAttribute
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.domain.isRefusal
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.tenant.PlatformTransaction
import idp.tenancy.application.RequestChannel
import idp.tenancy.application.TenancyService
import org.springframework.boot.WebApplicationType
import org.springframework.boot.builder.SpringApplicationBuilder
import java.io.PrintStream
import java.time.Duration
import java.util.UUID

const val LOCAL_PRODUCT = "local-product"

private const val SUCCESS = 0
private const val REFUSED = 1
private const val NOT_LOCAL = 2
private val PRODUCT_AUTHOR = Actor.Operator("00000000-0000-4000-8000-000000000001")
private val PRODUCT_APPROVER = Actor.Operator("00000000-0000-4000-8000-000000000002")

/**
 * Products that `dev-tools/scim` plays, each at a host of its own that its name gives. Registered as two operators of `ops` would, but
 * without the delay.
 */
class LocalProducts(
    private val platform: PlatformTransaction,
    private val baseDomain: String,
    private val localServices: Boolean,
) {
    private val catalog =
        CatalogService(
            platform,
            OperatorAuditService(platform),
            OutboxPublisher(),
            LOCAL_REQUIRED_APPROVALS,
            Duration.ZERO,
            localServices = localServices,
        )

    /**
     * Once: a product of that name is left as it is. One transaction, so the outbox of a running `worker` cannot apply the change first.
     */
    fun register(
        name: String,
        publicKey: String,
    ): UUID {
        fun registered() = catalog.products().find { it.settings.name == name }?.id
        registered()?.let { return it }
        val host = hostOf(name)
        val settings =
            ProductSettings(
                name,
                "https://$host.$baseDomain/acs",
                attributes = setOf(ReleasedAttribute.EMAIL, ReleasedAttribute.DISPLAY_NAME),
                scimUrl = "http://scim:8080/$host/scim/v2".takeIf { localServices },
            )
        platform.execute {
            val change = catalog.submitRegister("https://$host.$baseDomain/saml", settings, publicKey, PRODUCT_AUTHOR)
            catalog.approveChange(change, PRODUCT_APPROVER, counts = EVERY_APPROVAL_COUNTS)
            catalog.applyScheduled(change, version = 1, EVERY_APPROVAL_COUNTS)
        }
        return checkNotNull(registered())
    }

    companion object {
        /** `Time Clock` answers at `time-clock`. `dev-tools/product.sh` counts the same. */
        fun hostOf(name: String): String = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
    }
}

/** Registers a product and gives it to tenants, with what they hold already, through requests that the [LocalApprover] approves. */
class LocalProductCommand(
    private val products: LocalProducts,
    private val tenancy: TenancyService,
) {
    fun run(
        name: String,
        publicKey: String,
        tenants: List<UUID>,
        out: PrintStream = System.out,
        err: PrintStream = System.err,
    ): Int {
        val product =
            try {
                products.register(name, publicKey)
            } catch (failure: RuntimeException) {
                if (!failure.isRefusal()) throw failure
                err.println("refused $name: ${failure.javaClass.simpleName}")
                return REFUSED
            }
        out.println("product $name $product")
        val refused = tenants.count { !give(it, product, out, err) }
        val approved = LocalApprover(tenancy, out, err).run()
        return if (refused == 0) approved else REFUSED
    }

    private fun give(
        id: UUID,
        product: UUID,
        out: PrintStream,
        err: PrintStream,
    ): Boolean =
        try {
            val held = tenancy.heldProducts(id)
            if (product in held) {
                out.println("held already by $id")
            } else {
                val request =
                    tenancy.requestEntitlements(id, tenancy.entitlements(id), LOCAL_AUTHOR, RequestChannel.API, products = held + product)
                out.println("requested for $id $request")
            }
            true
        } catch (failure: RuntimeException) {
            if (!failure.isRefusal()) throw failure
            err.println("refused for $id: ${failure.javaClass.simpleName}")
            false
        }
}

internal fun pem(body: String) = "-----BEGIN PUBLIC KEY-----\n$body\n-----END PUBLIC KEY-----"

/** An argument that starts with `--` is a setting of Spring, so the public key comes as the body of its PEM alone. */
fun runLocalProduct(
    vararg arguments: String,
    out: PrintStream = System.out,
    err: PrintStream = System.err,
): Int {
    val (settings, rest) = arguments.partition { it.startsWith("--") }
    val tenants = rest.drop(2).map { runCatching { UUID.fromString(it) }.getOrNull() }
    if (rest.size < 2 || LocalProducts.hostOf(rest[0]).isEmpty() || null in tenants) {
        err.println("usage: $LOCAL_PRODUCT <name> <public-key> [<tenant-id>...]")
        return REFUSED
    }
    return SpringApplicationBuilder(LocalApproval::class.java)
        .web(WebApplicationType.NONE)
        .run(*settings.toTypedArray())
        .use { context ->
            val command = context.getBeanProvider(LocalProductCommand::class.java).ifAvailable
            if (command == null) {
                err.println("refused: $LOCAL_PRODUCT runs only in the local profile")
                NOT_LOCAL
            } else {
                command.run(rest[0], pem(rest[1]), tenants.filterNotNull(), out, err)
            }
        }
}

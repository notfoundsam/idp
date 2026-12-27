package idp.worker.handlers

import idp.catalog.application.CatalogEvents
import idp.catalog.application.CatalogService
import idp.catalog.application.ProductView
import idp.federation.application.FederationService
import idp.federation.application.ProductSp
import idp.federation.application.SamlAttribute
import idp.federation.application.SignatureAlgorithm
import idp.federation.application.SignedPart
import idp.federation.application.SpSettings
import idp.sharedkernel.outbox.EventHandler
import idp.sharedkernel.outbox.EventScope
import idp.sharedkernel.outbox.OutboxEvent
import idp.tenancy.application.TenancyService
import java.util.Base64

/** Tells every tenant that holds the product, each by an event of its own, so one tenant that fails holds up no other. */
class ProductChangedHandler(
    private val tenancy: TenancyService,
) : EventHandler {
    override val name: String = "product-changed"
    override val eventType: String = CatalogEvents.PRODUCT_CHANGED
    override val scope: EventScope = EventScope.PLATFORM

    override fun handle(event: OutboxEvent) = tenancy.announceProduct(event.aggregateId)
}

/**
 * Brings the Service Providers of the products to what the catalog and the tenant say now, whatever the event was about. What to do is
 * read once the lock of the tenant is held, so events that come twice or in the wrong order end in the same state.
 */
class TenantProductsHandler(
    override val name: String,
    override val eventType: String,
    private val tenancy: TenancyService,
    private val catalog: CatalogService,
    private val federation: FederationService,
) : EventHandler {
    override val scope: EventScope = EventScope.TENANT

    override fun handle(event: OutboxEvent) {
        val tenantId = checkNotNull(event.tenantId)
        federation.syncProducts(
            wanted = { catalog.productsOf(tenancy.heldProducts(tenantId)).map { it.serviceProvider() } },
            settled = { productId, ready -> tenancy.recordProduct(tenantId, productId, ready) },
        )
    }

    /** The names of the settings match one to one, as `TenantProductsHandlerTest` proves. */
    private fun ProductView.serviceProvider() =
        ProductSp(
            id,
            entityId,
            settings.name,
            settings.acsUrl,
            settings.signingCertificates.map(Base64.getDecoder()::decode),
            settings.authnRequestsSigned,
            SpSettings(
                signedPart = SignedPart.valueOf(settings.signedPart.name),
                signatureAlgorithm = SignatureAlgorithm.valueOf(settings.signatureAlgorithm.name),
                attributes = settings.attributes.map { SamlAttribute.valueOf(it.name) }.toSet(),
            ),
            running = suspendedAt == null,
        )
}

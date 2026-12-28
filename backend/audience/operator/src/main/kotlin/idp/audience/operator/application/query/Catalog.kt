package idp.audience.operator.application.query

import idp.catalog.application.CatalogChangeNotFound
import idp.catalog.application.CatalogChangeView
import idp.catalog.application.CatalogService
import idp.catalog.application.ProductNotFound
import idp.catalog.application.ProductSettings
import idp.catalog.application.ProductView
import idp.operators.application.OperatorsService
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query
import idp.sharedkernel.bus.TransactionScope
import java.time.Instant
import java.util.UUID

class ListProducts : Query<List<ProductResponse>> {
    override val transaction = TransactionScope.PLATFORM
}

data class GetProduct(
    val id: UUID,
) : Query<ProductResponse> {
    override val transaction = TransactionScope.PLATFORM
}

/** The newest, of one status or of all, up to the cap of the list. */
data class ListCatalogChanges(
    val status: String?,
) : Query<List<CatalogChangeResponse>> {
    override val transaction = TransactionScope.PLATFORM
}

data class GetCatalogChange(
    val id: UUID,
) : Query<CatalogChangeResponse> {
    override val transaction = TransactionScope.PLATFORM
}

data class ProductSettingsResponse(
    val name: String,
    val acsUrl: String,
    val signingCertificates: List<String>,
    val authnRequestsSigned: Boolean,
    val attributes: List<String>,
    val signedPart: String,
    val signatureAlgorithm: String,
    val scimUrl: String?,
)

data class ProductKeyResponse(
    val kid: String,
    val addedAt: Instant,
)

data class ProductResponse(
    val id: UUID,
    val entityId: String,
    val settings: ProductSettingsResponse,
    val keys: List<ProductKeyResponse>,
    val suspendedAt: Instant?,
    val createdAt: Instant,
)

/** Not a data class: the reasons of a rejection and a veto must not reach a log through `toString`. */
class CatalogChangeResponse(
    val id: UUID,
    val kind: String,
    val status: String,
    val productId: UUID?,
    val entityId: String?,
    val from: ProductSettingsResponse?,
    val to: ProductSettingsResponse?,
    val kid: String?,
    val resume: Boolean,
    val author: UUID,
    val authorName: String?,
    val approvals: List<ApprovalResponse>,
    val requiredApprovals: Int,
    val decidedBy: UUID?,
    val decidedByName: String?,
    val decidedAt: Instant?,
    val reason: String?,
    val createdAt: Instant,
    val effectiveAt: Instant?,
    val failure: String?,
    val vetoedBy: UUID?,
    val vetoedByName: String?,
    val vetoedAt: Instant?,
    val vetoReason: String?,
)

private fun ProductSettings.response() =
    ProductSettingsResponse(
        name,
        acsUrl,
        signingCertificates,
        authnRequestsSigned,
        attributes.map { it.name }.sorted(),
        signedPart.name,
        signatureAlgorithm.name,
        scimUrl,
    )

private fun ProductView.response() =
    ProductResponse(id, entityId, settings.response(), keys.map { ProductKeyResponse(it.kid, it.addedAt) }, suspendedAt, createdAt)

/** The required approvals follow the setting of now, not of the decision, as for an operator change. */
private fun CatalogChangeView.response(
    operators: OperatorDirectory,
    requiredApprovals: Int,
) = CatalogChangeResponse(
    id,
    kind,
    status,
    productId,
    entityId,
    seen?.response(),
    wanted?.response(),
    kid,
    resume,
    author,
    operators.nameOf(author.toString()),
    operators.counted(status, approvals, { it.operatorId.toString() }, { it.approvedAt }).map {
        ApprovalResponse(it.operatorId.toString(), operators.nameOf(it.operatorId.toString()), it.approvedAt)
    },
    requiredApprovals,
    decidedBy,
    decidedBy?.let { operators.nameOf(it.toString()) },
    decidedAt,
    reason,
    createdAt,
    effectiveAt,
    failure,
    vetoedBy,
    vetoedBy?.let { operators.nameOf(it.toString()) },
    vetoedAt,
    vetoReason,
)

class ListProductsHandler(
    private val catalog: CatalogService,
) : MessageHandler<ListProducts, List<ProductResponse>> {
    override val messageType = ListProducts::class

    override fun handle(message: ListProducts): List<ProductResponse> = catalog.products().map { it.response() }
}

class GetProductHandler(
    private val catalog: CatalogService,
) : MessageHandler<GetProduct, ProductResponse> {
    override val messageType = GetProduct::class

    override fun handle(message: GetProduct): ProductResponse =
        (catalog.product(message.id) ?: throw ProductNotFound(message.id)).response()
}

class ListCatalogChangesHandler(
    private val catalog: CatalogService,
    private val operators: OperatorsService,
    private val requiredApprovals: Int,
) : MessageHandler<ListCatalogChanges, List<CatalogChangeResponse>> {
    override val messageType = ListCatalogChanges::class

    override fun handle(message: ListCatalogChanges): List<CatalogChangeResponse> {
        val listed = catalog.changes(message.status)
        val directory = operators.directory()
        return listed.map { it.response(directory, requiredApprovals) }
    }
}

class GetCatalogChangeHandler(
    private val catalog: CatalogService,
    private val operators: OperatorsService,
    private val requiredApprovals: Int,
) : MessageHandler<GetCatalogChange, CatalogChangeResponse> {
    override val messageType = GetCatalogChange::class

    override fun handle(message: GetCatalogChange): CatalogChangeResponse =
        (catalog.change(message.id) ?: throw CatalogChangeNotFound(message.id)).response(operators.directory(), requiredApprovals)
}

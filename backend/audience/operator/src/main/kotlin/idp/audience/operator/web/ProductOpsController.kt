package idp.audience.operator.web

import com.fasterxml.jackson.annotation.JsonProperty
import idp.audience.operator.application.command.ApproveCatalogChange
import idp.audience.operator.application.command.CancelCatalogChange
import idp.audience.operator.application.command.CatalogChangeKind
import idp.audience.operator.application.command.RejectCatalogChange
import idp.audience.operator.application.command.RevokeProductKey
import idp.audience.operator.application.command.SubmitCatalogChange
import idp.audience.operator.application.command.SuspendProduct
import idp.audience.operator.application.command.VetoCatalogChange
import idp.audience.operator.application.query.CatalogChangeResponse
import idp.audience.operator.application.query.GetCatalogChange
import idp.audience.operator.application.query.GetProduct
import idp.audience.operator.application.query.ListCatalogChanges
import idp.audience.operator.application.query.ListProducts
import idp.audience.operator.application.query.ProductResponse
import idp.catalog.application.ProductSettings
import idp.catalog.application.ReleasedAttribute
import idp.catalog.application.SignatureAlgorithm
import idp.catalog.application.SignedPart
import idp.sharedkernel.bus.CommandBus
import idp.sharedkernel.bus.QueryBus
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

enum class ProductAttribute {
    EMAIL,
    DISPLAY_NAME,
    PHONE,
}

enum class ProductSignedPart {
    ASSERTION,
    RESPONSE,
    BOTH,
}

enum class ProductSignatureAlgorithm {
    RSA_PSS_SHA256,
    RSA_SHA256,
}

/** Every setting, so nothing that a change leaves out falls back to a default unseen. */
data class ProductSettingsBody(
    val name: String,
    val acsUrl: String,
    val signingCertificates: List<String>,
    val authnRequestsSigned: Boolean,
    val attributes: Set<ProductAttribute>,
    val signedPart: ProductSignedPart,
    val signatureAlgorithm: ProductSignatureAlgorithm,
    @param:JsonProperty(required = true)
    val scimUrl: String?,
) {
    /** The names match one to one, as the contract test proves. */
    internal fun settings() =
        ProductSettings(
            name,
            acsUrl,
            signingCertificates,
            authnRequestsSigned,
            attributes.map { ReleasedAttribute.valueOf(it.name) }.toSet(),
            SignedPart.valueOf(signedPart.name),
            SignatureAlgorithm.valueOf(signatureAlgorithm.name),
            scimUrl,
        )
}

data class CatalogChangeBody(
    val kind: CatalogChangeKind,
    val productId: UUID? = null,
    val entityId: String? = null,
    val settings: ProductSettingsBody? = null,
    val publicKey: String? = null,
    val resume: Boolean? = null,
)

/** Not a data class: the reason is what an operator wrote about a colleague's change. */
class CatalogChangeReasonBody(
    val reason: String,
)

data class CatalogChangeCreatedResponse(
    val id: UUID,
)

data class ProductListResponse(
    val products: List<ProductResponse>,
)

data class CatalogChangeListResponse(
    val changes: List<CatalogChangeResponse>,
)

/** The products of the platform. Changing one waits for approvals and its time, stopping one or revoking a key works at once. */
@RestController
@RequestMapping("/api")
class ProductOpsController(
    private val commands: CommandBus,
    private val queries: QueryBus,
) {
    @GetMapping("/products")
    fun products() = ProductListResponse(queries.ask(ListProducts()))

    @GetMapping("/products/{id}")
    fun product(
        @PathVariable id: UUID,
    ): ProductResponse = queries.ask(GetProduct(id))

    @PostMapping("/products/{id}/suspend")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun suspend(
        @PathVariable id: UUID,
    ) = commands.dispatch(SuspendProduct(id))

    @DeleteMapping("/products/{id}/keys/{kid}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun revokeKey(
        @PathVariable id: UUID,
        @PathVariable kid: String,
    ) = commands.dispatch(RevokeProductKey(id, kid))

    @GetMapping("/catalog-changes")
    fun changes(
        @RequestParam("status", required = false) status: String?,
    ) = CatalogChangeListResponse(queries.ask(ListCatalogChanges(status)))

    @PostMapping("/catalog-changes")
    @ResponseStatus(HttpStatus.CREATED)
    fun submit(
        @RequestBody body: CatalogChangeBody,
    ) = CatalogChangeCreatedResponse(
        commands.dispatch(
            SubmitCatalogChange(
                body.kind,
                body.productId,
                body.entityId,
                body.settings?.settings(),
                body.publicKey,
                body.resume ?: false,
            ),
        ),
    )

    @GetMapping("/catalog-changes/{id}")
    fun change(
        @PathVariable id: UUID,
    ): CatalogChangeResponse = queries.ask(GetCatalogChange(id))

    @PostMapping("/catalog-changes/{id}/approve")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun approve(
        @PathVariable id: UUID,
    ) = commands.dispatch(ApproveCatalogChange(id))

    @PostMapping("/catalog-changes/{id}/reject")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun reject(
        @PathVariable id: UUID,
        @RequestBody body: CatalogChangeReasonBody,
    ) = commands.dispatch(RejectCatalogChange(id, body.reason))

    @PostMapping("/catalog-changes/{id}/veto")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun veto(
        @PathVariable id: UUID,
        @RequestBody body: CatalogChangeReasonBody,
    ) = commands.dispatch(VetoCatalogChange(id, body.reason))

    @PostMapping("/catalog-changes/{id}/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun cancel(
        @PathVariable id: UUID,
    ) = commands.dispatch(CancelCatalogChange(id))
}

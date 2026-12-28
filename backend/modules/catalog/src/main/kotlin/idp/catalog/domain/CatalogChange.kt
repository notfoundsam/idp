package idp.catalog.domain

import idp.catalog.application.ProductSettings
import idp.sharedkernel.approval.ChangeProgress
import idp.sharedkernel.approval.DelayedChange
import idp.sharedkernel.domain.Conflict
import java.time.Instant
import java.util.UUID

internal enum class CatalogChangeKind {
    REGISTER,
    UPDATE,
    ADD_KEY,
}

class ProductNameTaken : Conflict("A product or a waiting change already holds this name or entity ID")

class PendingCatalogChangeExists(
    productId: UUID,
) : Conflict("Product $productId already has a waiting change of this kind")

/** What the approvers saw no longer holds, so the change cannot apply. */
class StaleCatalogChange(
    id: UUID,
    why: String,
) : Conflict("Change $id no longer applies: $why")

/**
 * Changes the catalog, and so every tenant that holds the product, only after approvals and a delay, see [DelayedChange]. A
 * registration names an [entityId], the [wanted] settings and maybe a first [key]. An update names the [wanted] settings, and with
 * [resume] ends a suspension too, so a corrected address does not wait twice. [seen] are the settings at the submit, which must still
 * hold when it applies.
 */
internal class CatalogChange(
    id: UUID,
    val kind: CatalogChangeKind,
    val productId: UUID?,
    val entityId: String?,
    val seen: ProductSettings?,
    val seenVersion: Long?,
    val wanted: ProductSettings?,
    val key: ByteArray?,
    val resume: Boolean,
    author: UUID,
    createdAt: Instant,
    version: Long,
    progress: ChangeProgress = ChangeProgress(),
) : DelayedChange(id, author, targetOperatorId = null, createdAt, version, progress) {
    companion object {
        fun register(
            author: UUID,
            entityId: String,
            settings: ProductSettings,
            key: ProductKey?,
            now: Instant,
            localServices: Boolean = false,
        ) = pending(
            CatalogChangeKind.REGISTER,
            author,
            now,
            entityId = checkedEntityId(entityId),
            wanted = settings.checked(localServices),
            key = key,
        )

        fun update(
            author: UUID,
            product: Product,
            settings: ProductSettings,
            resume: Boolean,
            now: Instant,
            localServices: Boolean = false,
        ) = pending(CatalogChangeKind.UPDATE, author, now, product, wanted = settings.checked(localServices), resume = resume)

        fun addKey(
            author: UUID,
            product: Product,
            key: ProductKey,
            now: Instant,
        ) = pending(CatalogChangeKind.ADD_KEY, author, now, product, key = key)

        private fun pending(
            kind: CatalogChangeKind,
            author: UUID,
            now: Instant,
            product: Product? = null,
            entityId: String? = null,
            wanted: ProductSettings? = null,
            key: ProductKey? = null,
            resume: Boolean = false,
        ) = CatalogChange(
            UUID.randomUUID(),
            kind,
            product?.id,
            entityId,
            product?.settings,
            product?.version,
            wanted,
            key?.spki,
            resume,
            author,
            now,
            version = 0,
        )
    }
}

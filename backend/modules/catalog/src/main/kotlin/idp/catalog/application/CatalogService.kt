package idp.catalog.application

import idp.catalog.adapters.persistence.CatalogChanges
import idp.catalog.adapters.persistence.Products
import idp.catalog.domain.CatalogChange
import idp.catalog.domain.CatalogChangeKind
import idp.catalog.domain.MAX_KEYS
import idp.catalog.domain.PendingCatalogChangeExists
import idp.catalog.domain.Product
import idp.catalog.domain.ProductKey
import idp.catalog.domain.ProductNameTaken
import idp.catalog.domain.StaleCatalogChange
import idp.sharedkernel.approval.ChangeApproval
import idp.sharedkernel.approval.ChangeStatus
import idp.sharedkernel.approval.ForbiddenChange
import idp.sharedkernel.approval.InvalidChange
import idp.sharedkernel.approval.TooFewApprovals
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.domain.DomainRuleViolation
import idp.sharedkernel.domain.NotFound
import idp.sharedkernel.outbox.NewEvent
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.persistence.stored
import idp.sharedkernel.scheduling.ScheduledOutcome
import idp.sharedkernel.tenant.PlatformTransaction
import org.jooq.DSLContext
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

private const val REGISTERED = "catalog.product_registered"
private const val UPDATED = "catalog.product_updated"
private const val KEY_ADDED = "catalog.product_key_added"
private const val SUSPENDED = "catalog.product_suspended"
private const val KEY_REVOKED = "catalog.product_key_revoked"
private const val CHANGE_SUBMITTED = "catalog_change.submitted"
private const val CHANGE_APPROVED = "catalog_change.approved"
private const val CHANGE_REJECTED = "catalog_change.rejected"
private const val CHANGE_CANCELLED = "catalog_change.cancelled"
private const val CHANGE_SCHEDULED = "catalog_change.scheduled"
private const val CHANGE_APPLIED = "catalog_change.applied"
private const val CHANGE_FAILED = "catalog_change.failed"
private const val CHANGE_VETOED = "catalog_change.vetoed"
private const val KIND = "kind"
private const val KID = "kid"
private const val NAME_HELD = "a product holds the name or entity ID"
private const val KEYS_FULL = "the product holds $MAX_KEYS keys already"
private const val KEY_HELD = "a product holds the key already"
private val APPLIED_BY_WORKER = mapOf("applied_by" to "worker")

class ProductNotFound(
    id: UUID,
) : NotFound("No product $id")

class ProductSuspended(
    id: UUID,
) : DomainRuleViolation("Product $id is suspended")

class ProductKeyNotFound(
    kid: String,
) : NotFound("No key $kid")

class CatalogChangeNotFound(
    id: UUID,
) : NotFound("No catalog change $id")

class ProductKeyView(
    val kid: String,
    val addedAt: Instant,
)

class ProductView(
    val id: UUID,
    val entityId: String,
    val settings: ProductSettings,
    val keys: List<ProductKeyView>,
    val suspendedAt: Instant?,
    val version: Long,
    val createdAt: Instant,
)

class CatalogChangeApprovalView(
    val operatorId: UUID,
    val approvedAt: Instant,
)

/** [seen] are the settings at the submit and [wanted] those asked for, so approvers see each value that changes. [kid] names a new key. */
class CatalogChangeView(
    val id: UUID,
    val kind: String,
    val status: String,
    val productId: UUID?,
    val entityId: String?,
    val seen: ProductSettings?,
    val wanted: ProductSettings?,
    val kid: String?,
    val resume: Boolean,
    val author: UUID,
    val createdAt: Instant,
    val approvals: List<CatalogChangeApprovalView>,
    val decidedBy: UUID?,
    val decidedAt: Instant?,
    val reason: String?,
    val effectiveAt: Instant?,
    val failure: String?,
    val vetoedBy: UUID?,
    val vetoedAt: Instant?,
    val vetoReason: String?,
)

/**
 * Our products. A change of one reaches every tenant that holds it, so it needs [requiredApprovals] approvals by operators other than its
 * author, and `worker` applies it [changeDelay] after the last, unless somebody vetoes it meanwhile. Stopping a product or revoking a key
 * needs nobody else. The catalog does not know who is an operator or since when: the caller checks that whoever acts holds a live
 * session and that an approver is one, in the same transaction, and `counts` tells whether an approval still counts, given the name of
 * its operator and its time.
 */
class CatalogService(
    private val transaction: PlatformTransaction,
    private val audit: AuditLog,
    private val outbox: OutboxPublisher,
    private val requiredApprovals: Int,
    private val changeDelay: Duration,
    private val clock: Clock = Clock.systemUTC(),
    /** Lets a product take accounts at an address of a local environment. */
    private val localServices: Boolean = false,
) {
    init {
        require(requiredApprovals >= 1) { "idp.ops.required-approvals must be at least 1, not $requiredApprovals" }
        require(!changeDelay.isNegative) { "idp.ops.change-delay must not be negative, not $changeDelay" }
    }

    private val products = Products()
    private val changes = CatalogChanges()

    /** [publicKey] is a PEM. Without one the product takes logins and calls no API until a change adds a key. */
    fun submitRegister(
        entityId: String,
        settings: ProductSettings,
        publicKey: String?,
        actor: Actor.Operator,
        ip: String? = null,
    ): UUID =
        transaction.execute { dsl ->
            val key = publicKey?.let(ProductKey::ofPem)
            val change = CatalogChange.register(operatorOf(actor), entityId, settings, key, clock.stored(), localServices)
            if (nameHeld(dsl, change)) throw ProductNameTaken()
            submit(dsl, change, ip)
        }

    /** Refused when it changes nothing, and when it would resume a product that runs. */
    fun submitUpdate(
        productId: UUID,
        settings: ProductSettings,
        resume: Boolean,
        actor: Actor.Operator,
        ip: String? = null,
    ): UUID =
        transaction.execute { dsl ->
            val product = findProduct(dsl, productId)
            if (resume && product.suspendedAt == null) throw ForbiddenChange("Product $productId is not suspended")
            val change = CatalogChange.update(operatorOf(actor), product, settings, resume, clock.stored(), localServices)
            if (!resume && change.wanted == product.settings) throw InvalidChange("The change leaves product $productId as it is")
            if (products.holdsName(dsl, checkNotNull(change.wanted).name, except = productId)) throw ProductNameTaken()
            submit(dsl, change, ip)
        }

    fun submitAddKey(
        productId: UUID,
        publicKey: String,
        actor: Actor.Operator,
        ip: String? = null,
    ): UUID =
        transaction.execute { dsl ->
            val product = findProduct(dsl, productId)
            val key = ProductKey.ofPem(publicKey)
            if (product.keys.size >= MAX_KEYS) throw ForbiddenChange("Product $productId holds $MAX_KEYS keys: revoke one first")
            if (product.keys.any { it.kid == key.kid }) throw ForbiddenChange("Product $productId holds key ${key.kid} already")
            submit(dsl, CatalogChange.addKey(operatorOf(actor), product, key, clock.stored()), ip)
        }

    /**
     * The approval that reaches the required number schedules the change and asks `worker` to apply it at its time. It is refused while
     * the change could not apply now, so approvers learn at once what would fail later. Each approval moves the version, so of two
     * operators approving at once one fails and tries again.
     */
    fun approveChange(
        id: UUID,
        actor: Actor.Operator,
        ip: String? = null,
        counts: (String, Instant) -> Boolean,
    ) {
        transaction.execute { dsl ->
            val approver = operatorOf(actor)
            val change = findChange(dsl, id)
            val stillCounts = { approval: ChangeApproval -> counts(approval.operatorId.toString(), approval.approvedAt) }
            val outcome = change.approve(approver, requiredApprovals, clock.stored(), changeDelay, stillCounts)
            if (outcome.schedules) ensureApplicable(dsl, change)
            if (outcome.added) changes.addApproval(dsl, change) else changes.saveDecision(dsl, change)
            val details =
                mapOf(
                    KIND to change.kind.name,
                    "approvals" to change.counted { it.operatorId == approver || stillCounts(it) }.toString(),
                    "required" to requiredApprovals.toString(),
                )
            record(change, CHANGE_APPROVED, approver, ip, details)
            if (outcome.schedules) schedule(dsl, change, approver, ip)
        }
    }

    /**
     * Applies the change `worker` was asked to apply at [version] once its time came, under the rules of now. The change's row is held
     * first, so of a veto and an apply only the first wins, then [counts] is asked in the order of the approvers' ids, so a caller that
     * holds each approver's row holds them in one order. Too few approvals or a product that moved on fail the change for good, written
     * in a transaction of its own while the change is still scheduled at [version]. A change not yet due or any other error goes back to
     * the outbox.
     */
    fun applyScheduled(
        id: UUID,
        version: Long,
        counts: (String, Instant) -> Boolean,
    ): ScheduledOutcome {
        val failure =
            try {
                return transaction.execute { dsl -> applyDue(dsl, id, version, counts) }
            } catch (refused: RuntimeException) {
                if (refused !is TooFewApprovals && refused !is StaleCatalogChange) throw refused
                refused
            }
        return transaction.execute { dsl ->
            val change = scheduledAt(dsl, id, version) ?: return@execute ScheduledOutcome.SKIPPED
            val why = checkNotNull(failure.message)
            change.fail(why)
            changes.saveOutcome(dsl, change)
            record(change, CHANGE_FAILED, deciderOf(change), null, mapOf(KIND to change.kind.name, "failure" to why) + APPLIED_BY_WORKER)
            alert(dsl, change, CatalogAlertFact.FAILED, by = null)
            ScheduledOutcome.FAILED
        }
    }

    /** The reason stays in the change, as for an operator change. */
    fun rejectChange(
        id: UUID,
        reason: String,
        actor: Actor.Operator,
        ip: String? = null,
    ) = decide(id, actor, ip, CHANGE_REJECTED) { operatorId, now -> reject(operatorId, reason, now) }

    fun cancelChange(
        id: UUID,
        actor: Actor.Operator,
        ip: String? = null,
    ) = decide(id, actor, ip, CHANGE_CANCELLED) { operatorId, now -> cancel(operatorId, now) }

    /** Any operator, at any hour, until `worker` applies the change. */
    fun vetoChange(
        id: UUID,
        reason: String,
        actor: Actor.Operator,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            val operatorId = operatorOf(actor)
            val change = changes.lock(dsl, id) ?: throw CatalogChangeNotFound(id)
            change.veto(operatorId, reason, clock.stored())
            changes.saveVeto(dsl, change)
            record(change, CHANGE_VETOED, operatorId, ip, mapOf(KIND to change.kind.name))
            alert(dsl, change, CatalogAlertFact.VETOED, by = operatorId)
        }
    }

    /**
     * Stops the product for every tenant at once. Repeating it changes nothing. Only a change ends it, and one that waits already still
     * applies, so an operator who wants the product to stay stopped vetoes that one.
     */
    fun suspendProduct(
        productId: UUID,
        actor: Actor.Operator,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            val operatorId = operatorOf(actor)
            val product = products.lock(dsl, productId) ?: throw ProductNotFound(productId)
            if (product.suspendedAt != null) return@execute
            products.suspend(dsl, productId, clock.stored())
            changed(dsl, product)
            audit.recordChange(AuditRecord(actor, SUSPENDED, AuditTarget.catalogProduct(productId), ip))
            alert(dsl, product, CatalogAlertFact.SUSPENDED, "SUSPEND", operatorId)
        }
    }

    /** Takes the key away at once, the last one too: without a key the product calls no API and still takes logins. */
    fun revokeKey(
        productId: UUID,
        kid: String,
        actor: Actor.Operator,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            val operatorId = operatorOf(actor)
            val product = products.lock(dsl, productId) ?: throw ProductNotFound(productId)
            if (!products.deleteKey(dsl, productId, kid)) throw ProductKeyNotFound(kid)
            audit.recordChange(AuditRecord(actor, KEY_REVOKED, AuditTarget.catalogProduct(productId), ip, mapOf(KID to kid)))
            alert(dsl, product, CatalogAlertFact.KEY_REVOKED, "REVOKE_KEY", operatorId)
        }
    }

    fun product(id: UUID): ProductView? = transaction.execute { dsl -> products.find(dsl, id)?.view() }

    /** By name. */
    fun products(): List<ProductView> = transaction.execute { dsl -> products.list(dsl).map { it.view() } }

    /** Those of [ids] as they are now, on a connection of its own: a handler asks inside a tenant transaction, once it holds its lock. */
    fun productsOf(ids: Set<UUID>): List<ProductView> =
        transaction.executeSeparately { dsl -> products.list(dsl).filter { it.id in ids }.map { it.view() } }

    /** Refuses a product that does not exist or is stopped, before a tenant asks for it. */
    fun ensureOffered(ids: Set<UUID>) {
        if (ids.isEmpty()) return
        transaction.execute { dsl ->
            ids.forEach { id ->
                if (findProduct(dsl, id).suspendedAt != null) throw ProductSuspended(id)
            }
        }
    }

    fun change(id: UUID): CatalogChangeView? = transaction.execute { dsl -> changes.find(dsl, id)?.view() }

    /** The newest first, up to the cap of the list, which never leaves out a waiting change. */
    fun changes(status: String?): List<CatalogChangeView> {
        val wanted =
            status?.let { name -> ChangeStatus.entries.find { it.name == name } ?: throw InvalidChange("No change status '$name'") }
        return transaction.execute { dsl -> changes.list(dsl, wanted).map { it.view() } }
    }

    /** A run of the CLI has another name than an operator's id, so it changes nothing here even past Security. */
    private fun operatorOf(actor: Actor.Operator): UUID =
        runCatching { UUID.fromString(actor.name) }.getOrNull() ?: throw ForbiddenChange("Only an operator acts on the catalog")

    private fun findProduct(
        dsl: DSLContext,
        id: UUID,
    ): Product = products.find(dsl, id) ?: throw ProductNotFound(id)

    private fun findChange(
        dsl: DSLContext,
        id: UUID,
    ): CatalogChange = changes.find(dsl, id) ?: throw CatalogChangeNotFound(id)

    private fun nameHeld(
        dsl: DSLContext,
        change: CatalogChange,
    ): Boolean = products.holdsName(dsl, checkNotNull(change.wanted).name) || products.holdsEntityId(dsl, checkNotNull(change.entityId))

    /** The partial unique indexes keep one waiting change of a kind per product, and one registration per name and entity ID. */
    private fun submit(
        dsl: DSLContext,
        change: CatalogChange,
        ip: String?,
    ): UUID {
        if (!changes.add(dsl, change)) throw change.productId?.let(::PendingCatalogChangeExists) ?: ProductNameTaken()
        val product = change.productId?.let { mapOf("product" to it.toString()) }.orEmpty()
        record(change, CHANGE_SUBMITTED, change.author, ip, mapOf(KIND to change.kind.name) + product)
        return change.id
    }

    private fun decide(
        id: UUID,
        actor: Actor.Operator,
        ip: String?,
        action: String,
        decision: CatalogChange.(UUID, Instant) -> Unit,
    ) {
        transaction.execute { dsl ->
            val operatorId = operatorOf(actor)
            val change = findChange(dsl, id).apply { decision(operatorId, clock.stored()) }
            changes.saveDecision(dsl, change)
            record(change, action, operatorId, ip, mapOf(KIND to change.kind.name))
        }
    }

    private fun schedule(
        dsl: DSLContext,
        change: CatalogChange,
        approver: UUID,
        ip: String?,
    ) {
        val effectiveAt = checkNotNull(change.effectiveAt)
        record(change, CHANGE_SCHEDULED, approver, ip, mapOf(KIND to change.kind.name, "effective_at" to effectiveAt.toString()))
        val due =
            NewEvent(CatalogEvents.CHANGE_AGGREGATE, change.id, change.version + 1, CatalogEvents.CHANGE_DUE, availableAt = effectiveAt)
        outbox.publish(dsl, due)
        alert(dsl, change, CatalogAlertFact.SCHEDULED, by = approver)
    }

    private fun scheduledAt(
        dsl: DSLContext,
        id: UUID,
        version: Long,
    ): CatalogChange? = changes.lock(dsl, id)?.takeIf { it.status == ChangeStatus.SCHEDULED && it.version == version }

    private fun applyDue(
        dsl: DSLContext,
        id: UUID,
        version: Long,
        counts: (String, Instant) -> Boolean,
    ): ScheduledOutcome {
        val change = scheduledAt(dsl, id, version) ?: return ScheduledOutcome.SKIPPED
        change.ensureDue(clock.stored())
        val counting =
            change.approvals
                .sortedBy { it.operatorId.toString() }
                .filter { counts(it.operatorId.toString(), it.approvedAt) }
                .toSet()
        val counted = change.counted { it in counting }
        if (counted < requiredApprovals) throw TooFewApprovals(change.id, counted, requiredApprovals)
        val (productId, action) = apply(dsl, change)
        change.applied()
        changes.saveOutcome(dsl, change)
        val decider = deciderOf(change)
        val origin = mapOf("change_id" to change.id.toString(), "author" to change.author.toString()) + APPLIED_BY_WORKER
        audit.recordChange(AuditRecord(actorOf(decider), action, AuditTarget.catalogProduct(productId), null, origin))
        val details = mapOf(KIND to change.kind.name, "product" to productId.toString()) + APPLIED_BY_WORKER
        record(change, CHANGE_APPLIED, decider, null, details)
        alert(dsl, change, CatalogAlertFact.APPLIED, by = null)
        return ScheduledOutcome.APPLIED
    }

    /** What [apply] would refuse now, checked without its locks. */
    private fun ensureApplicable(
        dsl: DSLContext,
        change: CatalogChange,
    ) {
        when (change.kind) {
            CatalogChangeKind.REGISTER -> if (nameHeld(dsl, change)) throw StaleCatalogChange(change.id, NAME_HELD)
            CatalogChangeKind.UPDATE -> ensureUnmoved(dsl, change, findProduct(dsl, checkNotNull(change.productId)))
            CatalogChangeKind.ADD_KEY -> ensureRoomForKey(change, findProduct(dsl, checkNotNull(change.productId)))
        }
    }

    private fun apply(
        dsl: DSLContext,
        change: CatalogChange,
    ): Pair<UUID, String> {
        val now = clock.stored()
        if (change.kind == CatalogChangeKind.REGISTER) {
            val product =
                Product(
                    UUID.randomUUID(),
                    checkNotNull(change.entityId),
                    checkNotNull(change.wanted),
                    keys = emptyList(),
                    suspendedAt = null,
                    version = 0,
                    now,
                )
            if (!products.add(dsl, product)) throw StaleCatalogChange(change.id, NAME_HELD)
            change.key?.let { addKey(dsl, change, product.id, it, now) }
            return product.id to REGISTERED
        }
        val product = checkNotNull(products.lock(dsl, checkNotNull(change.productId)))
        if (change.kind == CatalogChangeKind.UPDATE) {
            ensureUnmoved(dsl, change, product)
            products.saveSettings(dsl, product, checkNotNull(change.wanted), change.resume)
            changed(dsl, product)
            return product.id to UPDATED
        }
        ensureRoomForKey(change, product)
        addKey(dsl, change, product.id, checkNotNull(change.key), now)
        return product.id to KEY_ADDED
    }

    private fun addKey(
        dsl: DSLContext,
        change: CatalogChange,
        productId: UUID,
        spki: ByteArray,
        now: Instant,
    ) {
        if (!products.addKey(dsl, productId, ProductKey.of(spki), now)) throw StaleCatalogChange(change.id, KEY_HELD)
    }

    private fun ensureUnmoved(
        dsl: DSLContext,
        change: CatalogChange,
        product: Product,
    ) {
        if (product.version != change.seenVersion) throw StaleCatalogChange(change.id, "the product changed since")
        if (products.holdsName(dsl, checkNotNull(change.wanted).name, except = product.id)) throw StaleCatalogChange(change.id, NAME_HELD)
    }

    private fun ensureRoomForKey(
        change: CatalogChange,
        product: Product,
    ) {
        if (product.keys.size >= MAX_KEYS) throw StaleCatalogChange(change.id, KEYS_FULL)
    }

    /** The event names the product alone: whoever handles it reads the catalog of that moment. */
    private fun changed(
        dsl: DSLContext,
        product: Product,
    ) = outbox.publish(dsl, NewEvent(CatalogEvents.PRODUCT_AGGREGATE, product.id, product.version, CatalogEvents.PRODUCT_CHANGED))

    /** The operator journal takes no system actor, so `worker` records under the approver whose approval scheduled the change. */
    private fun deciderOf(change: CatalogChange): UUID = checkNotNull(change.decidedBy)

    private fun record(
        change: CatalogChange,
        action: String,
        operatorId: UUID,
        ip: String?,
        details: Map<String, String>,
    ) = audit.recordChange(AuditRecord(actorOf(operatorId), action, AuditTarget.catalogChange(change.id), ip, details))

    private fun actorOf(operatorId: UUID) = Actor.Operator(operatorId.toString())

    /** Published in the transaction of the fact at the version it left, so the alert goes out exactly when the fact commits. */
    private fun alert(
        dsl: DSLContext,
        change: CatalogChange,
        fact: CatalogAlertFact,
        by: UUID?,
    ) {
        val name = (change.seen ?: checkNotNull(change.wanted)).name
        val kind = if (change.resume) "RESUME" else change.kind.name
        val alert = CatalogAlert(fact, change.id, kind, name, change.author.toString(), by?.toString(), change.effectiveAt)
        outbox.publish(dsl, NewEvent(CatalogEvents.CHANGE_AGGREGATE, change.id, change.version + 1, CatalogEvents.ALERT, alert))
    }

    private fun alert(
        dsl: DSLContext,
        product: Product,
        fact: CatalogAlertFact,
        kind: String,
        by: UUID,
    ) {
        val alert = CatalogAlert(fact, product.id, kind, product.settings.name, by.toString(), by.toString(), effectiveAt = null)
        outbox.publish(dsl, NewEvent(CatalogEvents.PRODUCT_AGGREGATE, product.id, product.version, CatalogEvents.ALERT, alert))
    }

    private fun Product.view() =
        ProductView(id, entityId, settings, keys.map { ProductKeyView(it.kid, it.addedAt) }, suspendedAt, version, createdAt)

    private fun CatalogChange.view() =
        CatalogChangeView(
            id,
            kind.name,
            status.name,
            productId,
            entityId,
            seen,
            wanted,
            key?.let { ProductKey.of(it).kid },
            resume,
            author,
            createdAt,
            approvals.map { CatalogChangeApprovalView(it.operatorId, it.approvedAt) },
            decidedBy,
            decidedAt,
            reason,
            effectiveAt,
            failure,
            vetoedBy,
            vetoedAt,
            vetoReason,
        )
}

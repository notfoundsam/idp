package idp.tenancy.application

import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.crypto.FieldCipher
import idp.sharedkernel.domain.NotFound
import idp.sharedkernel.outbox.NewEvent
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.persistence.stored
import idp.sharedkernel.scheduling.ScheduledOutcome
import idp.sharedkernel.tenant.Entitlements
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.Plan
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.tenant.TenantStatus
import idp.tenancy.adapters.persistence.TenantRequests
import idp.tenancy.adapters.persistence.Tenants
import idp.tenancy.domain.Approval
import idp.tenancy.domain.Creation
import idp.tenancy.domain.EntitlementChange
import idp.tenancy.domain.ForbiddenTenantChange
import idp.tenancy.domain.InvalidRequest
import idp.tenancy.domain.ProductState
import idp.tenancy.domain.Reinvite
import idp.tenancy.domain.RequestKind
import idp.tenancy.domain.RequestStatus
import idp.tenancy.domain.StaleEntitlements
import idp.tenancy.domain.Subdomain
import idp.tenancy.domain.SubdomainTaken
import idp.tenancy.domain.Tenant
import idp.tenancy.domain.TenantRequest
import idp.tenancy.domain.TooFewRequestApprovals
import org.jooq.DSLContext
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

private const val APPROVED = "tenant.approved"
private const val SUSPENDED = "tenant.suspended"
private const val RESUMED = "tenant.resumed"
private const val OFFBOARDING_CANCELLED = "tenant.offboarding_cancelled"
private const val PLAN_CHANGED = "tenant.plan_changed"
private const val FEATURE_GRANTED = "tenant.feature_granted"
private const val FEATURE_GRANT_REVOKED = "tenant.feature_grant_revoked"
private const val LIMIT_OVERRIDDEN = "tenant.limit_overridden"
private const val LIMIT_OVERRIDE_CLEARED = "tenant.limit_override_cleared"
private const val PRODUCT_ADDED = "tenant.product_added"
private const val PRODUCT_REMOVED = "tenant.product_removed"
private const val MAX_SEARCH_LENGTH = 200
private const val UNLIMITED = "unlimited"
private const val REQUEST_SUBMITTED = "tenant.request_submitted"
private const val REQUEST_APPROVED = "tenant.request_approved"
private const val REQUEST_REJECTED = "tenant.request_rejected"
private const val REQUEST_CANCELLED = "tenant.request_cancelled"
private const val REQUEST_SCHEDULED = "tenant.request_scheduled"
private const val REQUEST_VETOED = "tenant.request_vetoed"
private const val REQUEST_FAILED = "tenant.request_failed"
private const val KIND = "kind"
private val APPLIED_BY_WORKER = mapOf("applied_by" to "worker")
private const val SUBDOMAIN_TRIES = 5

private val RequestChannel.viaCli get() = this == RequestChannel.CLI

class TenancyNotFound(
    id: UUID,
) : NotFound("No tenant $id")

class TenantRequestNotFound(
    id: UUID,
) : NotFound("No tenant request $id")

/** Each run of the CLI has a name of its own, so a request keeps its channel and any run of the CLI may cancel what the CLI submitted. */
enum class RequestChannel {
    API,
    CLI,
}

/** Not a data class: `toString` must not print the contact. */
class TenantCreation(
    val companyName: String,
    val customerRef: String?,
    val subdomain: String?,
    val contact: String,
    val target: Entitlements,
    val products: Set<UUID> = emptySet(),
)

data class RequestApprovalView(
    val operator: String,
    val approvedAt: Instant,
)

/**
 * Operators see the domain of a contact, never the address. Not a data class: the reasons of a rejection and a veto are what an operator
 * wrote about a customer, and `toString` must not print them. A scheduled re-invite takes effect at [effectiveAt], a failed one says why
 * in [failure], and a vetoed one who stopped it and why.
 */
class TenantRequestView(
    val id: UUID,
    val kind: String,
    val status: String,
    val author: String,
    val tenantId: UUID?,
    val companyName: String?,
    val customerRef: String?,
    val subdomain: String?,
    val contactMask: String?,
    val from: Entitlements?,
    val to: Entitlements?,
    val approvals: List<RequestApprovalView>,
    val decidedBy: String?,
    val decidedAt: Instant?,
    val reason: String?,
    val createdAt: Instant,
    val effectiveAt: Instant? = null,
    val failure: String? = null,
    val vetoedBy: String? = null,
    val vetoedAt: Instant? = null,
    val vetoReason: String? = null,
    val fromProducts: Set<UUID>? = null,
    val products: Set<UUID>? = null,
)

/** A product a tenant holds, by its id in the catalog. [state] is the name of a `ProductState`. */
data class HeldProduct(
    val productId: UUID,
    val state: String,
)

data class TenantView(
    val id: UUID,
    val name: String,
    val status: TenantStatus,
    val version: Long,
    val provisioningStep: String?,
    val kekUri: String?,
    val offboardingAfter: Instant?,
    val previousKekUri: String? = null,
    val previousKekDestroyAfter: Instant? = null,
    val entitlements: Entitlements,
    val products: List<HeldProduct> = emptyList(),
) {
    /** Everything that must go to make the tenant's data unreadable, backups included. */
    val keks: List<String> get() = listOfNotNull(kekUri, previousKekUri)
}

/** The last tenant or request of the page before. */
data class ListedCursor(
    val createdAt: Instant,
    val id: UUID,
)

/** Empty [statuses] mean every status. [text] is a part of the name or of the subdomain, in any case. */
data class TenantFilter(
    val text: String? = null,
    val statuses: Set<TenantStatus> = emptySet(),
    val plan: Plan? = null,
)

data class ListedTenant(
    val id: UUID,
    val name: String,
    val address: String?,
    val status: TenantStatus,
    val plan: Plan,
    val products: List<HeldProduct>,
    val createdAt: Instant,
)

/** [next] starts the page after this one, null on the last. */
class RequestPage(
    val requests: List<TenantRequestView>,
    val next: ListedCursor?,
)

data class TenantSite(
    val name: String,
    val host: String,
)

/**
 * `ops` submits, approves, vetoes, suspends and offboards. `worker` provisions, applies scheduled re-invites, deletes and reads the
 * contact. Their KMS rights differ, so `contacts` only encrypts in `ops` and only decrypts in `worker`. A re-invite takes effect
 * [changeDelay] after its last approval.
 */
class TenancyService(
    private val transaction: PlatformTransaction,
    private val audit: AuditLog,
    private val outbox: OutboxPublisher,
    private val contacts: FieldCipher,
    private val baseDomain: String,
    private val clock: Clock = Clock.systemUTC(),
    private val offboardingGrace: Duration = Duration.ofDays(30),
    private val random: SecureRandom = SecureRandom(),
    private val changeDelay: Duration = Duration.ofHours(24),
) {
    init {
        require(!changeDelay.isNegative) { "idp.ops.change-delay must not be negative, not $changeDelay" }
    }

    private val tenants = Tenants()
    private val requests = TenantRequests()

    /** Nothing exists of the tenant until the request is approved, so a rejected or cancelled one leaves nothing behind. */
    fun submitCreation(
        creation: TenantCreation,
        actor: Actor.Operator,
        channel: RequestChannel,
        ip: String? = null,
    ): UUID =
        transaction.execute { dsl ->
            val request =
                TenantRequest.creation(
                    UUID.randomUUID(),
                    actor.name,
                    creation.companyName,
                    creation.customerRef,
                    subdomainFor(dsl, creation.target, creation.subdomain),
                    creation.contact,
                    creation.target,
                    contacts,
                    clock.stored(),
                    channel.viaCli,
                    creation.products,
                )
            submitRequest(dsl, request, actor, ip)
        }

    /**
     * The request keeps the entitlements and products of now, so its approval fails if anything changes them in between. Without
     * [products] the tenant keeps those it holds. The caller checks that they exist: `tenancy` does not know the catalog.
     */
    fun requestEntitlements(
        tenantId: UUID,
        target: Entitlements,
        actor: Actor.Operator,
        channel: RequestChannel,
        ip: String? = null,
        products: Set<UUID>? = null,
    ): UUID =
        transaction.execute { dsl ->
            val tenant = load(dsl, tenantId).apply { ensureEntitlementsChangeable() }
            val request =
                TenantRequest.entitlementChange(
                    UUID.randomUUID(),
                    actor.name,
                    tenant.id,
                    tenant.entitlements,
                    target,
                    clock.stored(),
                    channel.viaCli,
                    tenant.products.keys,
                    products ?: tenant.products.keys,
                )
            submitRequest(dsl, request, actor, ip)
        }

    /** Several may wait for one tenant at once. The tenant must still be active when the last approval applies it. */
    fun requestReinvite(
        tenantId: UUID,
        contact: String,
        actor: Actor.Operator,
        channel: RequestChannel,
        ip: String? = null,
    ): UUID =
        transaction.execute { dsl ->
            val tenant = load(dsl, tenantId).apply { ensureActive() }
            val now = clock.stored()
            val request = TenantRequest.reinvite(UUID.randomUUID(), actor.name, tenant.id, contact, contacts, now, channel.viaCli)
            submitRequest(dsl, request, actor, ip)
        }

    /**
     * The [requiredApprovals]-th approval applies a creation or an entitlement request in the same transaction, so such a request never
     * holds enough approvals without its effect. It schedules a re-invite for [changeDelay] later instead and asks `worker` to apply it
     * then, see [applyScheduledReinvite]; it is refused while the tenant is not active, so approvers learn at once what would fail at
     * its time. Only an approval for which [counts] holds, given its operator and its time, is counted: `tenancy` does not know who is
     * still an operator or since when, so the caller tells. Each approval moves the version, so of two operators approving at once one
     * fails and tries again.
     */
    fun approveRequest(
        id: UUID,
        actor: Actor.Operator,
        requiredApprovals: Int,
        ip: String? = null,
        counts: (String, Instant) -> Boolean,
    ) {
        transaction.execute { dsl ->
            val request = findRequest(dsl, id)
            val stillCounts = { approval: Approval -> counts(approval.operator, approval.approvedAt) }
            val outcome = request.approve(actor.name, requiredApprovals, clock.stored(), changeDelay, stillCounts)
            val schedules = outcome.decides && request.status == RequestStatus.SCHEDULED
            if (schedules) load(dsl, checkNotNull(request.tenantId)).ensureActive()
            val version = if (outcome.added) requests.addApproval(dsl, request) else requests.saveDecision(dsl, request)
            val acting = actor.name.lowercase()
            val details =
                mapOf(
                    "kind" to request.kind.name,
                    "approvals" to request.counted { it.operator == acting || stillCounts(it) }.toString(),
                    "required" to requiredApprovals.toString(),
                )
            audit.recordChange(AuditRecord(actor, REQUEST_APPROVED, request.auditTarget(), ip, details))
            when {
                schedules -> schedule(dsl, request, version, actor, ip)
                outcome.decides -> applyRequest(dsl, request, version, actor, ip)
            }
        }
    }

    /**
     * Applies the re-invite `worker` was asked to apply at [version] once its time came, under the rules of now: [requiredApprovals]
     * approvals for which [counts] still holds, and a tenant still active. The request's row is held first, so of a veto and an apply
     * one waits for the other, and [counts] is asked in the order of the approvers' names, so a caller that holds each approver's row
     * holds them in one order. Too few approvals or a tenant no longer active fail the request for good and erase its contact, written
     * in a transaction of its own and only while it is still scheduled at [version], so a veto committed meanwhile wins. A request not
     * yet due or any other error goes back to the outbox to be retried. The journal has no system actor, so `worker` records under the
     * last approver, with `applied_by` in the details.
     */
    fun applyScheduledReinvite(
        id: UUID,
        version: Long,
        requiredApprovals: Int,
        counts: (String, Instant) -> Boolean,
    ): ScheduledOutcome {
        val failure =
            try {
                return transaction.execute { dsl -> applyDueReinvite(dsl, id, version, requiredApprovals, counts) }
            } catch (refused: RuntimeException) {
                if (refused !is TooFewRequestApprovals && refused !is ForbiddenTenantChange) throw refused
                refused
            }
        return transaction.execute { dsl ->
            val request = scheduledAt(dsl, id, version) ?: return@execute ScheduledOutcome.SKIPPED
            val why = failure.message ?: failure::class.java.simpleName
            request.fail(why)
            val failed = requests.saveOutcome(dsl, request)
            requests.eraseContact(dsl, request.id)
            val details = mapOf(KIND to request.kind.name, "failure" to why) + APPLIED_BY_WORKER
            audit.recordChange(AuditRecord(deciderOf(request), REQUEST_FAILED, request.auditTarget(), null, details))
            alert(dsl, request, failed, TenantRequestAlertFact.FAILED, by = null)
            ScheduledOutcome.FAILED
        }
    }

    /**
     * Any active operator stops a scheduled re-invite, at any hour, until `worker` applies it; the caller tells who is active. The
     * request's row is held, so of a veto and an apply only the first wins. The reason stays in the request, never in the journal, and
     * the contact goes with the veto, since nothing reads it any more.
     */
    fun vetoRequest(
        id: UUID,
        reason: String,
        actor: Actor.Operator,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            val request = requests.lock(dsl, id) ?: throw TenantRequestNotFound(id)
            request.veto(actor.name, reason, clock.stored())
            val vetoed = requests.saveVeto(dsl, request)
            requests.eraseContact(dsl, request.id)
            audit.recordChange(AuditRecord(actor, REQUEST_VETOED, request.auditTarget(), ip, mapOf(KIND to request.kind.name)))
            alert(dsl, request, vetoed, TenantRequestAlertFact.VETOED, by = actor.name)
        }
    }

    /**
     * The reason stays in the request: the journal outlives it and must not carry what an operator wrote about a customer. Nothing
     * reads the contact of a closed request, so it goes with the decision, as it does with a cancellation.
     */
    fun rejectRequest(
        id: UUID,
        reason: String,
        actor: Actor.Operator,
        ip: String? = null,
    ) = decide(id, actor, ip, REQUEST_REJECTED) { reject(actor.name, reason, clock.stored()) }

    /** Any run of the CLI cancels what the CLI submitted. */
    fun cancelRequest(
        id: UUID,
        actor: Actor.Operator,
        channel: RequestChannel,
        ip: String? = null,
    ) = decide(id, actor, ip, REQUEST_CANCELLED) { cancel(actor.name, clock.stored(), channel.viaCli) }

    fun request(id: UUID): TenantRequestView? = transaction.execute { dsl -> requests.find(dsl, id) }?.view()

    /**
     * The newest first. What still waits for an operator is never cut off: the first page holds every such request besides up to [limit]
     * decided ones, and the pages after it only decided ones.
     */
    fun requests(
        status: String?,
        limit: Int,
        before: ListedCursor? = null,
    ): RequestPage {
        val wanted =
            status?.let { name -> RequestStatus.entries.find { it.name == name } ?: throw InvalidRequest("No request status '$name'") }
        val (waiting, decided) = (wanted?.let(::listOf) ?: RequestStatus.entries).partition { it.waiting }
        return transaction.execute { dsl ->
            val open = if (before == null && waiting.isNotEmpty()) requests.list(dsl, waiting) else emptyList()
            val read = if (decided.isEmpty()) emptyList() else requests.page(dsl, decided, limit + 1, before)
            val page = read.take(limit)
            val next = if (read.size > limit) page.last().let { ListedCursor(it.createdAt, it.id) } else null
            RequestPage((open + page).sortedByDescending { it.createdAt }.map { it.view() }, next)
        }
    }

    fun suspend(
        tenantId: UUID,
        actor: Actor.Operator,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            val tenant = load(dsl, tenantId).apply { suspend() }
            publish(dsl, tenant, tenants.save(dsl, tenant), TenancyEvents.SUSPENDED)
            audit.recordChange(AuditRecord(actor, SUSPENDED, AuditTarget.tenant(tenant.id), ip))
        }
    }

    fun resume(
        tenantId: UUID,
        actor: Actor.Operator,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            val tenant = load(dsl, tenantId).apply { resume() }
            publish(dsl, tenant, tenants.save(dsl, tenant), TenancyEvents.RESUMED)
            audit.recordChange(AuditRecord(actor, RESUMED, AuditTarget.tenant(tenant.id), ip))
        }
    }

    /** On a connection of its own, because a `worker` handler calls it inside a tenant transaction. */
    fun standing(tenantId: UUID): TenantView = transaction.executeSeparately { dsl -> load(dsl, tenantId).view() }

    fun entitlements(tenantId: UUID): Entitlements = standing(tenantId).entitlements

    /** On a connection of its own, as [entitlements], so it sees what committed before the caller took its lock. */
    fun heldProducts(tenantId: UUID): Set<UUID> = transaction.executeSeparately { dsl -> load(dsl, tenantId).products.keys }

    /**
     * One event for each tenant that holds the product and has a schema. A tenant still being provisioned gets its own once it is
     * active, see [activate], so no change is lost in between.
     */
    fun announceProduct(productId: UUID) {
        transaction.execute { dsl ->
            tenants.holding(dsl, productId).forEach { publish(dsl, it, it.version, TenancyEvents.PRODUCTS_CHANGED) }
        }
    }

    /** What `worker` found when it brought the Service Provider of the product to the tenant. */
    fun recordProduct(
        tenantId: UUID,
        productId: UUID,
        ready: Boolean,
    ) {
        val state = if (ready) ProductState.READY else ProductState.CONFLICT
        transaction.executeSeparately { dsl -> tenants.saveProductState(dsl, tenantId, productId, state) }
    }

    /** Returns the end of the waiting period. Until then the operator can cancel and the data stays. */
    fun startOffboarding(
        tenantId: UUID,
        actor: Actor.Operator,
        ip: String? = null,
    ): Instant {
        val after = clock.instant().plus(offboardingGrace).truncatedTo(ChronoUnit.SECONDS)
        transaction.execute { dsl ->
            val tenant = load(dsl, tenantId).apply { startOffboarding(after) }
            publish(dsl, tenant, tenants.save(dsl, tenant), TenancyEvents.OFFBOARDING_STARTED, availableAt = after)
            val details = mapOf("after" to after.toString())
            audit.recordChange(AuditRecord(actor, TenancyEvents.OFFBOARDING_STARTED, AuditTarget.tenant(tenant.id), ip, details))
        }
        return after
    }

    /** The waiting event stays in the outbox and finds a tenant of another version, so it does nothing. */
    fun cancelOffboarding(
        tenantId: UUID,
        actor: Actor.Operator,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            val tenant = load(dsl, tenantId).apply { cancelOffboarding() }
            tenants.save(dsl, tenant)
            audit.recordChange(AuditRecord(actor, OFFBOARDING_CANCELLED, AuditTarget.tenant(tenant.id), ip))
        }
    }

    /** `worker` asks before it destroys anything, because its clock may be behind the one that set the waiting period. */
    fun ensureOffboardingDue(tenantId: UUID) {
        transaction.execute { dsl -> load(dsl, tenantId).ensureOffboardingDue(clock.instant()) }
    }

    /**
     * The last step of offboarding, after the KEK and the schema are gone. Not audited: the tenant's journal went with its schema,
     * and the operator's decision is in `platform.operator_audit`.
     */
    fun delete(tenantId: UUID) {
        transaction.execute { dsl -> tenants.save(dsl, load(dsl, tenantId).apply { delete(clock.instant()) }) }
    }

    /** False when the restored database has no such tenant or already knows it is deleted. */
    fun deleteAgain(tenantId: UUID): Boolean =
        transaction.execute { dsl ->
            val tenant = tenants.find(dsl, tenantId)?.takeIf { it.status != TenantStatus.DELETED } ?: return@execute false
            tenants.save(dsl, tenant.apply { deleteAgain() })
            true
        }

    /**
     * The contact of an applied re-invite request. Null once [eraseReinvite] ran, so a redelivered event ends here. The request must
     * be of [tenantId], so an event that names another tenant invites nobody there.
     */
    fun reinviteContact(
        requestId: UUID,
        tenantId: UUID,
    ): String? =
        transaction
            .execute { dsl -> requests.findContact(dsl, requestId) }
            ?.takeIf { it.kind == RequestKind.REINVITE && it.status == RequestStatus.APPROVED }
            ?.also { check(it.tenantId == tenantId) { "Request $requestId is not of tenant $tenantId" } }
            ?.contact(contacts)

    /** The request stays as history, without the address. */
    fun eraseReinvite(requestId: UUID) {
        transaction.execute { dsl -> requests.eraseContact(dsl, requestId) }
    }

    fun startProvisioning(tenantId: UUID) {
        transaction.execute { dsl -> tenants.save(dsl, load(dsl, tenantId).apply { startProvisioning() }) }
    }

    fun recordProvisioningStep(
        tenantId: UUID,
        step: String,
        kekUri: String? = null,
    ) {
        transaction.execute { dsl -> tenants.save(dsl, load(dsl, tenantId).apply { recordStep(step, kekUri) }) }
    }

    /** The first admin is invited before this, so the contact of the creation request goes now and the request stays as history. */
    fun activate(tenantId: UUID) {
        transaction.execute { dsl ->
            val tenant = load(dsl, tenantId).apply { activate() }
            val version = tenants.save(dsl, tenant)
            if (tenant.products.isNotEmpty()) publish(dsl, tenant, version, TenancyEvents.PRODUCTS_CHANGED)
            val creation = requests.findCreationContact(dsl, tenantId) ?: throw TenancyNotFound(tenantId)
            requests.eraseContact(dsl, creation.requestId)
        }
    }

    /** Not audited here: `worker` records the move in the tenant's journal together with the rewrap. */
    fun replaceKek(
        tenantId: UUID,
        next: String,
    ) {
        transaction.execute { dsl -> tenants.save(dsl, load(dsl, tenantId).apply { replaceKek(next) }) }
    }

    fun recordKekRewrapped(
        tenantId: UUID,
        keepPreviousFor: Duration,
    ) {
        transaction.execute { dsl -> tenants.save(dsl, load(dsl, tenantId).apply { recordRewrap(clock.instant().plus(keepPreviousFor)) }) }
    }

    /** After `worker` destroyed it, and only once the backups it opens have expired. */
    fun forgetPreviousKek(tenantId: UUID) {
        transaction.execute { dsl -> tenants.save(dsl, load(dsl, tenantId).apply { forgetPreviousKek(clock.instant()) }) }
    }

    /** Offboarding and a restore destroy every KEK of the other tenants, so a move has nothing to do there. */
    fun tenantsWithKek(): List<TenantView> =
        transaction.execute { dsl ->
            tenants.withKek(dsl, listOf(TenantStatus.ACTIVE, TenantStatus.SUSPENDED)).map { it.view() }
        }

    fun tenant(id: UUID): TenantView? = transaction.execute { dsl -> tenants.find(dsl, id)?.view() }

    /** Up to [limit] tenants, the newest first. */
    fun tenants(
        filter: TenantFilter,
        limit: Int,
        before: ListedCursor? = null,
    ): List<ListedTenant> {
        val text = filter.text?.trim()?.ifEmpty { null }
        if (text != null && (text.length > MAX_SEARCH_LENGTH || text.any(Char::isISOControl))) {
            throw InvalidRequest("A search takes up to $MAX_SEARCH_LENGTH characters and no control characters")
        }
        return transaction.execute { dsl -> tenants.page(dsl, filter.copy(text = text), limit, before) }
    }

    fun address(tenantId: UUID): String? = transaction.execute { dsl -> tenants.domainOf(dsl, tenantId) }

    /** The first admin named in the tenant's creation request. Null once the tenant is active. */
    fun contact(tenantId: UUID): String? = transaction.execute { dsl -> requests.findCreationContact(dsl, tenantId) }?.contact(contacts)

    /** On a connection of its own, because a tenant handler calls it and a tenant role cannot read `platform`. */
    fun site(tenantId: UUID): TenantSite? =
        transaction.executeSeparately { dsl ->
            val tenant = tenants.find(dsl, tenantId) ?: return@executeSeparately null
            val host = tenants.domainOf(dsl, tenantId) ?: return@executeSeparately null
            TenantSite(tenant.name, host)
        }

    private fun load(
        dsl: DSLContext,
        id: UUID,
    ): Tenant = tenants.find(dsl, id) ?: throw TenancyNotFound(id)

    private fun findRequest(
        dsl: DSLContext,
        id: UUID,
    ): TenantRequest = requests.find(dsl, id) ?: throw TenantRequestNotFound(id)

    /** Only `CUSTOM_SUBDOMAIN` buys a chosen address. A free name may still be taken before the last approval, which then fails. */
    private fun subdomainFor(
        dsl: DSLContext,
        target: Entitlements,
        chosen: String?,
    ): Subdomain {
        if (target.has(Feature.CUSTOM_SUBDOMAIN)) {
            val subdomain = Subdomain.chosen(chosen ?: throw InvalidRequest("A tenant with ${Feature.CUSTOM_SUBDOMAIN} needs a subdomain"))
            if (!isFree(dsl, subdomain)) throw SubdomainTaken(subdomain.value)
            return subdomain
        }
        if (chosen != null) throw InvalidRequest("Only a tenant with ${Feature.CUSTOM_SUBDOMAIN} chooses its subdomain")
        repeat(SUBDOMAIN_TRIES) {
            val subdomain = Subdomain.generated(random)
            if (isFree(dsl, subdomain)) return subdomain
        }
        error("No free subdomain after $SUBDOMAIN_TRIES tries")
    }

    private fun isFree(
        dsl: DSLContext,
        subdomain: Subdomain,
    ) = !tenants.domainExists(dsl, subdomain.host(baseDomain)) && !requests.pendingCreationExists(dsl, subdomain)

    private fun submitRequest(
        dsl: DSLContext,
        request: TenantRequest,
        actor: Actor.Operator,
        ip: String?,
    ): UUID {
        requests.add(dsl, request)
        audit.recordChange(AuditRecord(actor, REQUEST_SUBMITTED, request.auditTarget(), ip, mapOf("kind" to request.kind.name)))
        return request.id
    }

    private fun decide(
        id: UUID,
        actor: Actor.Operator,
        ip: String?,
        action: String,
        decision: TenantRequest.() -> Unit,
    ) {
        transaction.execute { dsl ->
            val request = findRequest(dsl, id).apply(decision)
            requests.saveDecision(dsl, request)
            requests.eraseContact(dsl, request.id)
            audit.recordChange(AuditRecord(actor, action, request.auditTarget(), ip, mapOf(KIND to request.kind.name)))
        }
    }

    /** The audited and published side of the last approval of a re-invite. Nothing reaches the tenant before `worker` applies it. */
    private fun schedule(
        dsl: DSLContext,
        request: TenantRequest,
        version: Long,
        actor: Actor.Operator,
        ip: String?,
    ) {
        val effectiveAt = checkNotNull(request.effectiveAt)
        val details = mapOf(KIND to request.kind.name, "effective_at" to effectiveAt.toString())
        audit.recordChange(AuditRecord(actor, REQUEST_SCHEDULED, request.auditTarget(), ip, details))
        outbox.publish(
            dsl,
            NewEvent(TenancyEvents.REQUEST_AGGREGATE, request.id, version, TenancyEvents.REQUEST_DUE, availableAt = effectiveAt),
        )
        alert(dsl, request, version, TenantRequestAlertFact.SCHEDULED, by = actor.name)
    }

    /** Published in the transaction of the fact, so the alert goes out exactly when the fact commits, and outside any tenant. */
    private fun alert(
        dsl: DSLContext,
        request: TenantRequest,
        version: Long,
        fact: TenantRequestAlertFact,
        by: String?,
    ) {
        val host = request.tenantId?.let { tenants.domainOf(dsl, it) }
        val alert = TenantRequestAlert(fact, request.id, request.kind.name, host, request.author, by, request.effectiveAt)
        outbox.publish(dsl, NewEvent(TenancyEvents.REQUEST_AGGREGATE, request.id, version, TenancyEvents.REQUEST_ALERT, alert))
    }

    private fun applyDueReinvite(
        dsl: DSLContext,
        id: UUID,
        version: Long,
        requiredApprovals: Int,
        counts: (String, Instant) -> Boolean,
    ): ScheduledOutcome {
        val request = scheduledAt(dsl, id, version) ?: return ScheduledOutcome.SKIPPED
        request.ensureDue(clock.stored())
        val counting =
            request.approvals
                .sortedBy { it.operator }
                .filter { counts(it.operator, it.approvedAt) }
                .toSet()
        val counted = request.counted { it in counting }
        if (counted < requiredApprovals) throw TooFewRequestApprovals(request.id, counted, requiredApprovals)
        val tenant = load(dsl, checkNotNull(request.tenantId)).apply { ensureActive() }
        request.applied()
        val applied = requests.saveOutcome(dsl, request)
        publishReinvite(dsl, tenant, request)
        alert(dsl, request, applied, TenantRequestAlertFact.APPLIED, by = null)
        val details = request.origin() + APPLIED_BY_WORKER
        audit.recordChange(
            AuditRecord(deciderOf(request), TenancyEvents.ADMIN_REINVITE_REQUESTED, AuditTarget.tenant(tenant.id), null, details),
        )
        return ScheduledOutcome.APPLIED
    }

    /** The request held, while it is still scheduled at [version]: anything else means a veto or another delivery got there first. */
    private fun scheduledAt(
        dsl: DSLContext,
        id: UUID,
        version: Long,
    ): TenantRequest? = requests.lock(dsl, id)?.takeIf { it.status == RequestStatus.SCHEDULED && it.version == version }

    private fun deciderOf(request: TenantRequest) = Actor.Operator(checkNotNull(request.decidedBy))

    /** The records of the effect name the last approver as actor, and the request and its author in the details. */
    private fun applyRequest(
        dsl: DSLContext,
        request: TenantRequest,
        version: Long,
        actor: Actor.Operator,
        ip: String?,
    ) {
        val origin = request.origin()
        when (val payload = request.payload) {
            is Creation -> create(dsl, request, version, actor, ip)
            is EntitlementChange -> {
                val tenant = load(dsl, checkNotNull(request.tenantId))
                val moved = tenant.entitlements != payload.from || tenant.products.keys != payload.fromProducts
                if (moved) throw StaleEntitlements(tenant.id)
                tenant.replaceEntitlements(payload.to, payload.products)
                val saved = tenants.saveEntitlements(dsl, tenant, payload.from, payload.fromProducts)
                publish(dsl, tenant, saved, TenancyEvents.ENTITLEMENTS_CHANGED)
                (entitlementRecords(payload.from, payload.to) + productRecords(payload)).forEach { (action, details) ->
                    audit.recordChange(AuditRecord(actor, action, AuditTarget.tenant(tenant.id), ip, details + origin))
                }
            }
            is Reinvite -> error("A re-invite is scheduled, never applied with its last approval")
        }
    }

    private fun publishReinvite(
        dsl: DSLContext,
        tenant: Tenant,
        request: TenantRequest,
    ) {
        TenantContext.with(TenantContext(tenant.id, tenant.kekUri)) {
            outbox.publish(dsl, NewEvent(TenancyEvents.REINVITE_AGGREGATE, request.id, 0, TenancyEvents.ADMIN_REINVITE_REQUESTED))
        }
    }

    /** The tenant of an approved creation, straight in `APPROVED` with its domain, grants and overrides. */
    private fun create(
        dsl: DSLContext,
        request: TenantRequest,
        version: Long,
        actor: Actor.Operator,
        ip: String?,
    ): Tenant {
        val payload = request.payload as Creation
        val tenant = Tenant.approved(UUID.randomUUID(), payload.companyName, payload.target, payload.products)
        tenants.add(dsl, tenant)
        if (!tenants.addDomain(dsl, payload.subdomain.host(baseDomain), tenant.id)) throw SubdomainTaken(payload.subdomain.value)
        request.linkTenant(tenant.id)
        requests.saveDecision(dsl, request, version)
        publish(dsl, tenant, tenant.version, TenancyEvents.APPROVED)
        audit.recordChange(AuditRecord(actor, APPROVED, AuditTarget.tenant(tenant.id), ip, request.origin()))
        return tenant
    }

    private fun TenantRequest.origin() = mapOf("request_id" to id.toString(), "author" to author)

    /** One record per changed item, with the detail keys of the direct changes, so the journal reads the same either way. */
    private fun entitlementRecords(
        from: Entitlements,
        to: Entitlements,
    ): List<Pair<String, Map<String, String>>> {
        val records = mutableListOf<Pair<String, Map<String, String>>>()
        if (from.plan != to.plan) records += PLAN_CHANGED to mapOf("from" to from.plan.name, "to" to to.plan.name)
        (to.grants - from.grants).sorted().forEach { records += FEATURE_GRANTED to mapOf("feature" to it.name) }
        (from.grants - to.grants).sorted().forEach { records += FEATURE_GRANT_REVOKED to mapOf("feature" to it.name) }
        to.overrides
            .filter { (limit, value) -> from.overrides[limit] != value }
            .toSortedMap()
            .forEach { (limit, value) ->
                val before = from.limit(limit)?.toString() ?: UNLIMITED
                records += LIMIT_OVERRIDDEN to mapOf("limit" to limit.name, "from" to before, "to" to value.toString())
            }
        (from.overrides.keys - to.overrides.keys).sorted().forEach { records += LIMIT_OVERRIDE_CLEARED to mapOf("limit" to it.name) }
        return records
    }

    private fun productRecords(change: EntitlementChange): List<Pair<String, Map<String, String>>> =
        (change.products - change.fromProducts).sorted().map { PRODUCT_ADDED to mapOf("product" to it.toString()) } +
            (change.fromProducts - change.products).sorted().map { PRODUCT_REMOVED to mapOf("product" to it.toString()) }

    private fun TenantRequest.auditTarget() = AuditTarget.tenantRequest(id, tenantId)

    private fun TenantRequest.view(): TenantRequestView {
        val creation = payload as? Creation
        val change = payload as? EntitlementChange
        val contact = creation?.contact ?: (payload as? Reinvite)?.contact
        return TenantRequestView(
            id,
            kind.name,
            status.name,
            author,
            tenantId,
            creation?.companyName,
            creation?.customerRef,
            creation?.subdomain?.value,
            contact?.mask,
            change?.from,
            creation?.target ?: change?.to,
            approvals.map { RequestApprovalView(it.operator, it.approvedAt) },
            decidedBy,
            decidedAt,
            reason,
            createdAt,
            effectiveAt,
            failure,
            vetoedBy,
            vetoedAt,
            vetoReason,
            change?.fromProducts,
            creation?.products ?: change?.products,
        )
    }

    /** The publisher takes `tenant_id` from the context, and `ops` runs outside any tenant. */
    private fun publish(
        dsl: DSLContext,
        tenant: Tenant,
        version: Long,
        type: String,
        availableAt: Instant? = null,
    ) {
        TenantContext.with(TenantContext(tenant.id, tenant.kekUri)) {
            outbox.publish(dsl, NewEvent(TenancyEvents.AGGREGATE, tenant.id, version, type, availableAt = availableAt))
        }
    }

    private fun Tenant.view() =
        TenantView(
            id,
            name,
            status,
            version,
            provisioningStep,
            kekUri,
            offboardingAfter,
            previousKekUri,
            previousKekDestroyAfter,
            entitlements,
            products.map { (productId, state) -> HeldProduct(productId, state.name) },
        )
}

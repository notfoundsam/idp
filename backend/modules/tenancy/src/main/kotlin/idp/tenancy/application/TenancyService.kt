package idp.tenancy.application

import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.crypto.FieldCipher
import idp.sharedkernel.domain.NotFound
import idp.sharedkernel.outbox.NewEvent
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.tenant.Entitlements
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.Plan
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.tenant.TenantStatus
import idp.tenancy.adapters.persistence.TenantRequests
import idp.tenancy.adapters.persistence.Tenants
import idp.tenancy.domain.Creation
import idp.tenancy.domain.EntitlementChange
import idp.tenancy.domain.InvalidRequest
import idp.tenancy.domain.Reinvite
import idp.tenancy.domain.RequestKind
import idp.tenancy.domain.RequestStatus
import idp.tenancy.domain.StaleEntitlements
import idp.tenancy.domain.Subdomain
import idp.tenancy.domain.SubdomainTaken
import idp.tenancy.domain.Tenant
import idp.tenancy.domain.TenantRequest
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
private const val UNLIMITED = "unlimited"
private const val REQUEST_SUBMITTED = "tenant.request_submitted"
private const val REQUEST_APPROVED = "tenant.request_approved"
private const val REQUEST_REJECTED = "tenant.request_rejected"
private const val REQUEST_CANCELLED = "tenant.request_cancelled"
private const val SERVICE_ADMIN_REINVITED = "tenant.service_admin_reinvited"
private const val SUBDOMAIN_TRIES = 5

class TenancyNotFound(
    id: UUID,
) : NotFound("No tenant $id")

class ServiceTenantNotFound : NotFound("No service tenant")

class TenantRequestNotFound(
    id: UUID,
) : NotFound("No tenant request $id")

/** Not a data class: `toString` must not print the contact. */
class TenantCreation(
    val companyName: String,
    val customerRef: String?,
    val subdomain: String?,
    val contact: String,
    val target: Entitlements,
)

data class RequestApprovalView(
    val operator: String,
    val approvedAt: Instant,
)

/** Operators see the domain of a contact, never the address. */
data class TenantRequestView(
    val id: UUID,
    val kind: String,
    val status: String,
    val author: String,
    val tenantId: UUID?,
    val companyName: String?,
    val customerRef: String?,
    val subdomain: String?,
    val contactDomain: String?,
    val from: Entitlements?,
    val to: Entitlements?,
    val approvals: List<RequestApprovalView>,
    val decidedBy: String?,
    val decidedAt: Instant?,
    val reason: String?,
    val createdAt: Instant,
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
) {
    /** Everything that must go to make the tenant's data unreadable, backups included. */
    val keks: List<String> get() = listOfNotNull(kekUri, previousKekUri)
}

data class TenantSite(
    val name: String,
    val host: String,
)

data class BootstrappedServiceTenant(
    val requestId: UUID,
    val tenantId: UUID,
)

/**
 * `ops` submits, approves, suspends and offboards. `worker` provisions, deletes and reads the contact.
 * Their KMS rights differ, so `contacts` only encrypts in `ops` and only decrypts in `worker`.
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
) {
    private val tenants = Tenants()
    private val requests = TenantRequests()

    /** Nothing exists of the tenant until the request is approved, so a rejected or cancelled one leaves nothing behind. */
    fun submitCreation(
        creation: TenantCreation,
        actor: Actor.Operator,
        ip: String? = null,
        viaCli: Boolean = false,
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
                    clock.instant(),
                    viaCli,
                )
            submitRequest(dsl, request, actor, ip)
        }

    /** The request keeps the entitlements of now, so its approval fails if anything changes them in between. */
    fun requestEntitlements(
        tenantId: UUID,
        target: Entitlements,
        actor: Actor.Operator,
        ip: String? = null,
        viaCli: Boolean = false,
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
                    clock.instant(),
                    viaCli,
                )
            submitRequest(dsl, request, actor, ip)
        }

    /** Several may wait for one tenant at once. The tenant must still be active when the last approval applies it. */
    fun requestReinvite(
        tenantId: UUID,
        contact: String,
        actor: Actor.Operator,
        ip: String? = null,
        viaCli: Boolean = false,
    ): UUID =
        transaction.execute { dsl ->
            val tenant = load(dsl, tenantId).apply { ensureActive() }
            val request = TenantRequest.reinvite(UUID.randomUUID(), actor.name, tenant.id, contact, contacts, clock.instant(), viaCli)
            submitRequest(dsl, request, actor, ip)
        }

    /**
     * Break-glass: how operators get back into `ops` when none of them can log in to approve. It reaches the service tenant alone,
     * so it opens no way past the approvals to a customer. The request stays as history, approved by its author.
     */
    fun reinviteServiceTenantAdmin(
        contact: String,
        actor: Actor.Operator,
        ip: String? = null,
        viaCli: Boolean = false,
    ): UUID =
        transaction.execute { dsl ->
            val tenantId = tenants.tenantOf(dsl, Subdomain.serviceTenant().host(baseDomain)) ?: throw ServiceTenantNotFound()
            val tenant = load(dsl, tenantId).apply { ensureActive() }
            val now = clock.instant()
            val request = TenantRequest.reinvite(UUID.randomUUID(), actor.name, tenant.id, contact, contacts, now, viaCli)
            requests.add(dsl, request)
            request.approveAsBreakGlass(actor.name, tenant, now)
            requests.saveDecision(dsl, request)
            publishReinvite(dsl, tenant, request)
            val details = mapOf("request_id" to request.id.toString())
            audit.recordChange(AuditRecord(actor, SERVICE_ADMIN_REINVITED, AuditTarget.tenant(tenant.id), ip, details))
            request.id
        }

    /**
     * The [requiredApprovals]-th approval applies the request in the same transaction, so a request never holds enough approvals
     * without its effect. Each approval moves the version, so of two operators approving at once one fails and tries again.
     */
    fun approveRequest(
        id: UUID,
        actor: Actor.Operator,
        requiredApprovals: Int,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            val request = findRequest(dsl, id)
            val known = request.approvals.size
            val applies = request.approve(actor.name, requiredApprovals, clock.instant())
            val version = if (request.approvals.size > known) requests.addApproval(dsl, request) else requests.saveDecision(dsl, request)
            val details =
                mapOf(
                    "kind" to request.kind.name,
                    "approvals" to request.approvals.size.toString(),
                    "required" to requiredApprovals.toString(),
                )
            audit.recordChange(AuditRecord(actor, REQUEST_APPROVED, request.auditTarget(), ip, details))
            if (applies) applyRequest(dsl, request, version, actor, ip)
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
    ) = decide(id, actor, ip, REQUEST_REJECTED) { reject(actor.name, reason, clock.instant()) }

    /** Any run of the CLI cancels what the CLI submitted, so [viaCli] says whether the CLI cancels. */
    fun cancelRequest(
        id: UUID,
        actor: Actor.Operator,
        ip: String? = null,
        viaCli: Boolean = false,
    ) = decide(id, actor, ip, REQUEST_CANCELLED) { cancel(actor.name, clock.instant(), viaCli) }

    fun request(id: UUID): TenantRequestView? = transaction.execute { dsl -> requests.find(dsl, id) }?.view()

    /** At most the newest 100. */
    fun requests(status: String?): List<TenantRequestView> {
        val wanted =
            status?.let { name -> RequestStatus.entries.find { it.name == name } ?: throw InvalidRequest("No request status '$name'") }
        return transaction.execute { dsl -> requests.list(dsl, wanted) }.map { it.view() }
    }

    /**
     * The only way to the reserved name, so only the bootstrap of `ops` may call it. No operator can log in to approve before the
     * service tenant exists, so its request is approved by the bootstrap alone and `worker` provisions it like any other.
     * `ops` cannot reach a tenant schema, so the event asks `worker` to make the tenant the IdP of `ops` once it is provisioned.
     * One transaction holds every step, so a failed run leaves the name free for the next one.
     */
    fun bootstrapServiceTenant(
        companyName: String,
        contact: String,
        actor: Actor.Operator,
        ip: String? = null,
        viaCli: Boolean = false,
    ): BootstrappedServiceTenant =
        transaction.execute { dsl ->
            val subdomain = Subdomain.serviceTenant()
            if (tenants.domainExists(dsl, subdomain.host(baseDomain))) throw SubdomainTaken(subdomain.value)
            val now = clock.instant()
            val target = Entitlements(Plan.HUB)
            val request =
                TenantRequest.creation(
                    UUID.randomUUID(),
                    actor.name,
                    companyName,
                    null,
                    subdomain,
                    contact,
                    target,
                    contacts,
                    now,
                    viaCli,
                )
            submitRequest(dsl, request, actor, ip)
            request.approveAsBootstrap(actor.name, now)
            val tenant = create(dsl, request, request.version, actor, ip)
            publish(dsl, tenant, tenant.version, TenancyEvents.SERVICE_TENANT_BOOTSTRAPPED)
            BootstrappedServiceTenant(request.id, tenant.id)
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
            tenants.save(dsl, tenant)
            audit.recordChange(AuditRecord(actor, RESUMED, AuditTarget.tenant(tenant.id), ip))
        }
    }

    /** On a connection of its own, because a `worker` handler calls it inside a tenant transaction. */
    fun entitlements(tenantId: UUID): Entitlements = transaction.executeSeparately { dsl -> load(dsl, tenantId).entitlements }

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
            tenants.save(dsl, load(dsl, tenantId).apply { activate() })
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
            audit.recordChange(AuditRecord(actor, action, request.auditTarget(), ip, mapOf("kind" to request.kind.name)))
        }
    }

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
                if (tenant.entitlements != payload.from) throw StaleEntitlements(tenant.id)
                tenant.replaceEntitlements(payload.to)
                publish(dsl, tenant, tenants.saveEntitlements(dsl, tenant, payload.from), TenancyEvents.ENTITLEMENTS_CHANGED)
                entitlementRecords(payload.from, payload.to).forEach { (action, details) ->
                    audit.recordChange(AuditRecord(actor, action, AuditTarget.tenant(tenant.id), ip, details + origin))
                }
            }
            is Reinvite -> {
                val tenant = load(dsl, checkNotNull(request.tenantId)).apply { ensureActive() }
                publishReinvite(dsl, tenant, request)
                audit.recordChange(AuditRecord(actor, TenancyEvents.ADMIN_REINVITE_REQUESTED, AuditTarget.tenant(tenant.id), ip, origin))
            }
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
        val tenant = Tenant.approved(UUID.randomUUID(), payload.companyName, payload.target)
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

    private fun TenantRequest.auditTarget() = AuditTarget.tenantRequest(id, tenantId)

    private fun TenantRequest.view(): TenantRequestView {
        val view =
            TenantRequestView(
                id,
                kind.name,
                status.name,
                author,
                tenantId,
                companyName = null,
                customerRef = null,
                subdomain = null,
                contactDomain = null,
                from = null,
                to = null,
                approvals.map { RequestApprovalView(it.operator, it.approvedAt) },
                decidedBy,
                decidedAt,
                reason,
                createdAt,
            )
        return when (val payload = payload) {
            is Creation ->
                view.copy(
                    companyName = payload.companyName,
                    customerRef = payload.customerRef,
                    subdomain = payload.subdomain.value,
                    contactDomain = payload.contact.domain,
                    to = payload.target,
                )
            is EntitlementChange -> view.copy(from = payload.from, to = payload.to)
            is Reinvite -> view.copy(contactDomain = payload.contact.domain)
        }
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
        )
}

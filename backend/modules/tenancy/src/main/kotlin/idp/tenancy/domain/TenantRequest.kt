package idp.tenancy.domain

import idp.sharedkernel.crypto.FieldCipher
import idp.sharedkernel.crypto.FieldContext
import idp.sharedkernel.domain.Conflict
import idp.sharedkernel.domain.DomainRuleViolation
import idp.sharedkernel.tenant.Entitlements
import java.time.Duration
import java.time.Instant
import java.util.UUID

internal const val REQUEST_CONTACT_FIELD = "tenant_requests.contact_ciphertext"
private const val MAX_COMPANY_NAME_LENGTH = 200
private const val MAX_CUSTOMER_REF_LENGTH = 100
private const val MAX_REASON_LENGTH = 500
private const val MAX_CONTACT_LENGTH = 254
private val EMAIL = Regex("""[^@\s]+@[^@\s]+""")

class InvalidRequest(
    message: String,
) : DomainRuleViolation(message)

class ForbiddenRequestChange(
    message: String,
) : DomainRuleViolation(message)

class PendingRequestExists(
    tenantId: UUID,
) : Conflict("Tenant $tenantId already has a pending entitlement request")

/** The tenant's entitlements moved since the request was submitted, so its target no longer says what the approvers saw. */
class StaleEntitlements(
    tenantId: UUID,
) : Conflict("The entitlements of tenant $tenantId changed since the request was submitted")

/** A scheduled re-invite whose time has not come yet, so the event comes back later. */
class RequestNotDue(
    id: UUID,
    effectiveAt: Instant,
) : Conflict("Request $id takes effect at $effectiveAt")

/** Only a scheduled request is vetoed: a pending one is rejected or cancelled, and a decided one is over. */
class RequestNotScheduled(
    id: UUID,
    status: String,
) : Conflict("Request $id is $status, not scheduled")

/** At the time of the apply, too few of the request's approvals still count. */
class TooFewRequestApprovals(
    id: UUID,
    counted: Int,
    required: Int,
) : Conflict("Request $id holds $counted of the $required approvals it needs")

internal enum class RequestKind {
    CREATE,
    ENTITLEMENTS,
    REINVITE,
}

/**
 * `APPROVED` means the request took effect. Only a re-invite waits for its time first: `SCHEDULED` until then, `VETOED` when an
 * operator stopped it meanwhile, `FAILED` when it no longer applied at that time.
 */
internal enum class RequestStatus {
    PENDING,
    SCHEDULED,
    APPROVED,
    REJECTED,
    CANCELLED,
    VETOED,
    FAILED,
    ;

    /** An operator still approves, rejects, cancels or vetoes it. */
    val waiting: Boolean get() = this == PENDING || this == SCHEDULED
}

/** Only `worker` can open the ciphertext. `ops` writes it and reads back the domain alone, which is all operators see. */
internal class SealedContact(
    val ciphertext: ByteArray?,
    val domain: String?,
) {
    /** What operators see of the address. Null once erased. */
    val mask: String? get() = domain?.let { "***@$it" }

    override fun toString() = mask ?: "erased"

    companion object {
        fun of(
            contact: String,
            requestId: UUID,
            cipher: FieldCipher,
        ): SealedContact {
            if (contact.length > MAX_CONTACT_LENGTH || !EMAIL.matches(contact)) throw InvalidRequest("A contact must be an email address")
            val ciphertext = cipher.encrypt(contact.toByteArray(), FieldContext(REQUEST_CONTACT_FIELD, requestId))
            return SealedContact(ciphertext, contact.substringAfter('@'))
        }
    }
}

/** The part of a request `worker` may read: the contact, and enough to tell which request it belongs to. */
internal class RequestContact(
    val requestId: UUID,
    val kind: RequestKind,
    val tenantId: UUID?,
    val status: RequestStatus,
    private val ciphertext: ByteArray?,
) {
    /** Null once erased. */
    fun contact(cipher: FieldCipher): String? =
        ciphertext?.let { cipher.decrypt(it, FieldContext(REQUEST_CONTACT_FIELD, requestId)).decodeToString() }
}

internal sealed interface RequestPayload {
    val kind: RequestKind
}

internal class Creation(
    val companyName: String,
    val customerRef: String?,
    val subdomain: Subdomain,
    val contact: SealedContact,
    val target: Entitlements,
    val products: Set<UUID> = emptySet(),
) : RequestPayload {
    override val kind get() = RequestKind.CREATE
}

/** Everything the tenant holds before and after: its entitlements and the ids of its products. */
internal data class EntitlementChange(
    val from: Entitlements,
    val to: Entitlements,
    val fromProducts: Set<UUID> = emptySet(),
    val products: Set<UUID> = fromProducts,
) : RequestPayload {
    override val kind get() = RequestKind.ENTITLEMENTS
}

internal class Reinvite(
    val contact: SealedContact,
) : RequestPayload {
    override val kind get() = RequestKind.REINVITE
}

/** Whether an approval added or renewed its row, and whether the request is now decided: applied at once, or scheduled. */
internal enum class ApprovalOutcome(
    val added: Boolean,
    val decides: Boolean,
) {
    ADDED(added = true, decides = false),
    ADDED_AND_DECIDES(added = true, decides = true),

    /** Lowering the required number left a request with enough approvals, which nothing else would decide. */
    REPEAT_DECIDES(added = false, decides = true),
}

/** Stored lowercased, so `Alice` and `alice` count once. */
internal data class Approval(
    val operator: String,
    val approvedAt: Instant,
)

/**
 * Changes a tenant only after approvals by operators other than its author. Nobody edits a request, so the payload never changes.
 * [viaCli] marks a request the CLI submitted: each run of the CLI has a name of its own, and any run may cancel it.
 */
internal class TenantRequest(
    val id: UUID,
    val author: String,
    val viaCli: Boolean,
    tenantId: UUID?,
    val payload: RequestPayload,
    status: RequestStatus,
    decidedBy: String?,
    decidedAt: Instant?,
    reason: String?,
    approvals: List<Approval>,
    val createdAt: Instant,
    val version: Long,
    effectiveAt: Instant? = null,
    failure: String? = null,
    vetoedBy: String? = null,
    vetoedAt: Instant? = null,
    vetoReason: String? = null,
) {
    var tenantId = tenantId
        private set
    var status = status
        private set
    var decidedBy = decidedBy
        private set
    var decidedAt = decidedAt
        private set
    var reason = reason
        private set
    var effectiveAt = effectiveAt
        private set
    var failure = failure
        private set
    var vetoedBy = vetoedBy
        private set
    var vetoedAt = vetoedAt
        private set
    var vetoReason = vetoReason
        private set
    private val approved = approvals.toMutableList()
    val approvals: List<Approval> get() = approved.toList()

    val kind get() = payload.kind

    /**
     * A request that holds [required] approvals with this one is decided. A re-invite is scheduled to take effect after [delay], since
     * it hands a tenant to a new admin; any other request applies at once, and the caller applies it in the same transaction. Only an
     * approval for which [counts] holds is one of them, so the caller can void the approvals of an operator who left or was
     * re-enrolled. An operator whose earlier approval went void approves again, and the new approval takes the place of the old one,
     * last. A repeated approval is refused unless the request already holds enough.
     */
    fun approve(
        operator: String,
        required: Int,
        now: Instant,
        delay: Duration,
        counts: (Approval) -> Boolean,
    ): ApprovalOutcome {
        require(required >= 1) { "A request needs at least one approval" }
        ensureDecidable(operator, "approve")
        val name = operator.lowercase()
        val earlier = approved.find { it.operator == name }
        val repeated = earlier != null && counts(earlier)
        if (!repeated) {
            approved.remove(earlier)
            approved += Approval(name, now)
        }
        val counted = counted { it.operator == name || counts(it) }
        if (repeated && counted < required) throw ForbiddenRequestChange("$operator already approved request $id")
        if (counted < required) return ApprovalOutcome.ADDED
        if (kind == RequestKind.REINVITE) {
            decide(RequestStatus.SCHEDULED, operator, now)
            effectiveAt = now.plus(delay)
        } else {
            decide(RequestStatus.APPROVED, operator, now)
        }
        return if (repeated) ApprovalOutcome.REPEAT_DECIDES else ApprovalOutcome.ADDED_AND_DECIDES
    }

    fun counted(counts: (Approval) -> Boolean): Int = approved.count(counts)

    /** Refuses until [effectiveAt], so nothing applies a request before its time, whatever delivers it early. */
    fun ensureDue(now: Instant) {
        ensureScheduled()
        val at = checkNotNull(effectiveAt)
        if (now < at) throw RequestNotDue(id, at)
    }

    /** The request took effect. Who decided it and when stays as the last approval left it. */
    fun applied() {
        ensureScheduled()
        status = RequestStatus.APPROVED
    }

    /** The request no longer applies at its time, for the reason [why], which `ops` shows beside it. */
    fun fail(why: String) {
        ensureScheduled()
        status = RequestStatus.FAILED
        failure = why
    }

    /**
     * Any operator stops a scheduled request before it applies, its author and approvers included, and the request is final: its author
     * submits it again. Who decided it and when stays as the last approval left it.
     */
    fun veto(
        operator: String,
        reason: String,
        now: Instant,
    ) {
        ensureScheduled()
        val trimmed = validReason(reason)
        status = RequestStatus.VETOED
        vetoedBy = operator
        vetoedAt = now
        vetoReason = trimmed
    }

    fun reject(
        operator: String,
        reason: String,
        now: Instant,
    ) {
        ensureDecidable(operator, "reject")
        val trimmed = validReason(reason)
        decide(RequestStatus.REJECTED, operator, now)
        this.reason = trimmed
    }

    /** [viaCli] tells that the CLI cancels, which may cancel what any of its runs submitted. */
    fun cancel(
        operator: String,
        now: Instant,
        viaCli: Boolean,
    ) {
        ensurePending()
        if (!isAuthor(operator) && !(viaCli && this.viaCli)) throw ForbiddenRequestChange("Only the author cancels request $id")
        decide(RequestStatus.CANCELLED, operator, now)
    }

    /** The tenant of a creation exists only once the request is approved. */
    fun linkTenant(tenantId: UUID) {
        if (kind != RequestKind.CREATE || status != RequestStatus.APPROVED || this.tenantId != null) {
            throw ForbiddenRequestChange("Request $id links no tenant")
        }
        this.tenantId = tenantId
    }

    private fun validReason(reason: String): String {
        val trimmed = reason.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_REASON_LENGTH) {
            throw InvalidRequest("A reason needs 1 to $MAX_REASON_LENGTH characters")
        }
        return trimmed
    }

    private fun ensureScheduled() {
        if (status != RequestStatus.SCHEDULED) throw RequestNotScheduled(id, status.name)
    }

    private fun ensureDecidable(
        operator: String,
        action: String,
    ) {
        ensurePending()
        if (isAuthor(operator)) throw ForbiddenRequestChange("The author of request $id cannot $action it")
    }

    private fun ensurePending() {
        if (status != RequestStatus.PENDING) throw ForbiddenRequestChange("Request $id is already $status")
    }

    private fun isAuthor(operator: String) = operator.lowercase() == author.lowercase()

    private fun decide(
        status: RequestStatus,
        operator: String,
        now: Instant,
    ) {
        this.status = status
        decidedBy = operator
        decidedAt = now
    }

    companion object {
        fun creation(
            id: UUID,
            author: String,
            companyName: String,
            customerRef: String?,
            subdomain: Subdomain,
            contact: String,
            target: Entitlements,
            cipher: FieldCipher,
            now: Instant,
            viaCli: Boolean,
            products: Set<UUID> = emptySet(),
        ): TenantRequest {
            val name = companyName.trim()
            if (name.isEmpty() || name.length > MAX_COMPANY_NAME_LENGTH) {
                throw InvalidRequest("A company name needs 1 to $MAX_COMPANY_NAME_LENGTH characters")
            }
            val reference = customerRef?.trim()?.ifEmpty { null }
            if (reference != null && reference.length > MAX_CUSTOMER_REF_LENGTH) {
                throw InvalidRequest("A customer reference has at most $MAX_CUSTOMER_REF_LENGTH characters")
            }
            requireTarget(target)
            val payload = Creation(name, reference, subdomain, SealedContact.of(contact, id, cipher), target, products)
            return pending(id, author, viaCli, tenantId = null, payload, now)
        }

        fun entitlementChange(
            id: UUID,
            author: String,
            tenantId: UUID,
            from: Entitlements,
            to: Entitlements,
            now: Instant,
            viaCli: Boolean,
            fromProducts: Set<UUID> = emptySet(),
            products: Set<UUID> = fromProducts,
        ): TenantRequest {
            requireTarget(to)
            if (from == to && fromProducts == products) throw InvalidRequest("Tenant $tenantId already has these entitlements")
            return pending(id, author, viaCli, tenantId, EntitlementChange(from, to, fromProducts, products), now)
        }

        fun reinvite(
            id: UUID,
            author: String,
            tenantId: UUID,
            contact: String,
            cipher: FieldCipher,
            now: Instant,
            viaCli: Boolean,
        ): TenantRequest = pending(id, author, viaCli, tenantId, Reinvite(SealedContact.of(contact, id, cipher)), now)

        private fun requireTarget(target: Entitlements) {
            val redundant = target.grants intersect target.plan.features
            if (redundant.isNotEmpty()) throw InvalidRequest("Plan ${target.plan} already has ${redundant.sorted().joinToString()}")
            if (target.overrides.values.any { it < 0 }) throw InvalidRequest("A limit cannot be negative")
        }

        private fun pending(
            id: UUID,
            author: String,
            viaCli: Boolean,
            tenantId: UUID?,
            payload: RequestPayload,
            now: Instant,
        ): TenantRequest {
            if (author.isBlank()) throw InvalidRequest("A request needs an author")
            return TenantRequest(
                id,
                author,
                viaCli,
                tenantId,
                payload,
                RequestStatus.PENDING,
                null,
                null,
                null,
                emptyList(),
                now,
                version = 0,
            )
        }
    }
}

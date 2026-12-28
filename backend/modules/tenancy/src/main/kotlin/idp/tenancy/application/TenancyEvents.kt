package idp.tenancy.application

import java.time.Instant
import java.util.UUID

object TenancyEvents {
    const val AGGREGATE = "tenant"
    const val REINVITE_AGGREGATE = "admin_reinvite"
    const val APPROVED = "tenant.approved"
    const val SUSPENDED = "tenant.suspended"

    /** Work that a suspended tenant did not get goes on. */
    const val RESUMED = "tenant.resumed"

    /** Waits in the outbox until the end of the waiting period. */
    const val OFFBOARDING_STARTED = "tenant.offboarding_started"
    const val ADMIN_REINVITE_REQUESTED = "tenant.admin_reinvite_requested"
    const val ENTITLEMENTS_CHANGED = "tenant.entitlements_changed"

    /** A product the tenant holds changed, or the tenant that holds some just became active. */
    const val PRODUCTS_CHANGED = "tenant.products_changed"
    const val REQUEST_AGGREGATE = "tenant_request"

    /** Waits in the outbox until a scheduled request takes effect, published at the version its last approval left. */
    const val REQUEST_DUE = "tenant_request.due"

    /** `worker` mails every active operator and the security address, see [TenantRequestAlert]. */
    const val REQUEST_ALERT = "tenant_request.alert"
}

enum class TenantRequestAlertFact {
    SCHEDULED,
    VETOED,
    APPLIED,
    FAILED,
}

/**
 * What happened to a request that changes who administers a tenant, published in the transaction of the fact. [tenant] is the host of
 * the tenant, never its contact. [author] submitted the request, and [by] caused the fact: the last approver of a scheduled request, the
 * operator who vetoed it, or null when `worker` applied it or failed it. `tenancy` does not know operators, so both are names as the
 * journal records them.
 */
data class TenantRequestAlert(
    val fact: TenantRequestAlertFact,
    val id: UUID,
    val kind: String,
    val tenant: String?,
    val author: String,
    val by: String?,
    val effectiveAt: Instant?,
)

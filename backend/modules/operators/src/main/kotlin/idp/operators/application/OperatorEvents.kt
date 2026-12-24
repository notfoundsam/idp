package idp.operators.application

import java.time.Instant
import java.util.UUID

object OperatorEvents {
    const val AGGREGATE = "operator"

    /** `worker` mails the operator a link to enrol a passkey. */
    const val ENROLMENT_REQUESTED = "operator.enrolment_requested"

    const val CHANGE_AGGREGATE = "operator_change"

    /** Available from the change's `effective_at`, when `worker` applies it if it is still scheduled at the event's version. */
    const val CHANGE_DUE = "operator_change.due"

    /** `worker` mails every active operator and the security address, see [OperatorAlert]. */
    const val ALERT = "operator.alert"
}

enum class OperatorAlertFact {
    SCHEDULED,
    VETOED,
    APPLIED,
    FAILED,

    /** A run of the CLI's break-glass, which acts at once. */
    BREAK_GLASS,

    /** A run of the CLI's break-glass that its rules refused, so it changed nothing. */
    BREAK_GLASS_REFUSED,
}

/**
 * What happened to who holds power over `ops`, published in the transaction of the fact. [id] is the change's, or the operator's for a
 * [OperatorAlertFact.BREAK_GLASS] run, whose [kind] is `ADD`, `REENROL` or `GRANT_APPROVER`. A refused run has a transaction of its
 * own, and a refused addition, which names no operator yet, an [id] of its own. [target] is the display name of the
 * operator the change is about, never an address. [author] submitted the change or ran the CLI, and [by] caused the fact: the last
 * approver of a scheduled change, the operator who vetoed it, or null when `worker` applied it or failed it.
 */
data class OperatorAlert(
    val fact: OperatorAlertFact,
    val id: UUID,
    val kind: String,
    val target: String?,
    val author: String,
    val by: String?,
    val effectiveAt: Instant?,
)

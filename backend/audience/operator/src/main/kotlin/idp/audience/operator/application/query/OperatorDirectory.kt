package idp.audience.operator.application.query

import idp.operators.application.OperatorView
import idp.operators.application.OperatorsService
import java.time.Instant

/** The statuses a tenant request and an operator change wait in, for approvals or for their time. */
private val WAITING = setOf("PENDING", "SCHEDULED")

/**
 * Who stands behind each name an operator acts under, its id. A new operator may take the display name of a removed one, so a removed
 * operator's name says so. A run of the CLI acts under its IAM name and has none.
 */
internal class OperatorDirectory(
    operators: List<OperatorView>,
) {
    private val byId = operators.associateBy { it.id.toString() }

    fun nameOf(id: String): String? = byId[id]?.let { if (it.removed) "${it.displayName} (removed)" else it.displayName }

    /**
     * By the rule of `operators`, which knows who is still an operator and an approver and since when: the one of
     * [OperatorsService.countsApproval], read from the list already loaded.
     */
    fun counts(
        id: String,
        approvedAt: Instant,
    ): Boolean = byId[id]?.countsApprovalAt(approvedAt) == true

    /** While a request or change waits for approvals or for its time, the approvals that count; once decided, every approval it got. */
    fun <T> counted(
        status: String,
        approvals: List<T>,
        operator: (T) -> String,
        approvedAt: (T) -> Instant,
    ): List<T> = if (status in WAITING) approvals.filter { counts(operator(it), approvedAt(it)) } else approvals
}

internal fun OperatorsService.directory() = OperatorDirectory(operators())

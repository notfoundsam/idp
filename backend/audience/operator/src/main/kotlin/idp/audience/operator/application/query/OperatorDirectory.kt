package idp.audience.operator.application.query

import idp.operators.application.OperatorView
import idp.operators.application.OperatorsService

private const val ACTIVE = "ACTIVE"
private const val REMOVED = "REMOVED"
private const val PENDING = "PENDING"

/**
 * Who stands behind each name an operator acts under, its id. A new operator may take the display name of a removed one, so a removed
 * operator's name says so. A run of the CLI acts under its IAM name and has none.
 */
internal class OperatorDirectory(
    operators: List<OperatorView>,
) {
    private val byId = operators.associateBy { it.id.toString() }

    fun nameOf(id: String): String? = byId[id]?.let { if (it.status == REMOVED) "${it.displayName} (removed)" else it.displayName }

    /** Only an active operator's approval counts. */
    fun isActive(id: String): Boolean = byId[id]?.status == ACTIVE

    /** While a request or change waits, the approvals that count; once decided, every approval it got. */
    fun <T> counted(
        status: String,
        approvals: List<T>,
        operator: (T) -> String,
    ): List<T> = if (status == PENDING) approvals.filter { isActive(operator(it)) } else approvals
}

internal fun OperatorsService.directory() = OperatorDirectory(operators())

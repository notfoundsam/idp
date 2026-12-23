package idp.audience.operator.application.query

import idp.operators.application.OperatorView
import idp.operators.application.OperatorsService
import java.time.Instant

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

    /**
     * An approval counts while its operator is active and made it after its sessions last ended, so one made before a re-enrolment, a
     * removal or a removed passkey stays void.
     */
    fun counts(
        id: String,
        approvedAt: Instant,
    ): Boolean = byId[id]?.let { it.status == ACTIVE && approvedAt.isAfter(it.sessionsValidAfter) } == true

    /** While a request or change waits, the approvals that count; once decided, every approval it got. */
    fun <T> counted(
        status: String,
        approvals: List<T>,
        operator: (T) -> String,
        approvedAt: (T) -> Instant,
    ): List<T> = if (status == PENDING) approvals.filter { counts(operator(it), approvedAt(it)) } else approvals
}

internal fun OperatorsService.directory() = OperatorDirectory(operators())

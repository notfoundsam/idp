package idp.audience.operator.application.query

import idp.audience.operator.application.command.operatorId
import idp.operators.application.OperatorsService
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query
import idp.sharedkernel.bus.TransactionScope
import java.time.Instant
import java.util.UUID

/** The passkeys of the operator of the session, the oldest first. */
class ListPasskeys : Query<List<PasskeyResponse>> {
    override val transaction = TransactionScope.PLATFORM
}

data class PasskeyResponse(
    val id: UUID,
    val label: String?,
    val createdAt: Instant,
    val lastUsedAt: Instant?,
    val backedUp: Boolean,
)

class ListPasskeysHandler(
    private val operators: OperatorsService,
) : MessageHandler<ListPasskeys, List<PasskeyResponse>> {
    override val messageType = ListPasskeys::class

    override fun handle(message: ListPasskeys): List<PasskeyResponse> =
        operators.passkeysOf(operatorId()).map { PasskeyResponse(it.id, it.label, it.createdAt, it.lastUsedAt, it.backedUp) }
}

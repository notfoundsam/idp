package idp.audience.operator.application.command

import idp.operators.application.OperatorsService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import java.time.Instant
import java.util.UUID

/**
 * Takes no fresh login: it takes a way in away, and never the last one. Every session of the operator ends, and the answer is the
 * moment they ended, after which the caller keeps its own session alive.
 */
data class RemovePasskey(
    val id: UUID,
) : Command<Instant> {
    override val transaction = TransactionScope.PLATFORM
}

class RemovePasskeyHandler(
    private val operators: OperatorsService,
) : MessageHandler<RemovePasskey, Instant> {
    override val messageType = RemovePasskey::class

    override fun handle(message: RemovePasskey): Instant {
        operators.holdCallerSession(exclusive = true)
        return operators.removePasskey(operatorId(), message.id, operatorIp())
    }
}

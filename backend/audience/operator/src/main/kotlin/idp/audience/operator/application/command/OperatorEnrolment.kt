package idp.audience.operator.application.command

import idp.operators.application.OperatorAttestation
import idp.operators.application.OperatorRegistrationOptions
import idp.operators.application.OperatorsService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import java.util.UUID

/** Not a data class: `toString` must not print the token of the mailed link. */
class BeginOperatorEnrolment(
    val token: String,
) : Command<OperatorRegistrationOptions> {
    override val transaction = TransactionScope.NONE
}

class BeginOperatorEnrolmentHandler(
    private val operators: OperatorsService,
) : MessageHandler<BeginOperatorEnrolment, OperatorRegistrationOptions> {
    override val messageType = BeginOperatorEnrolment::class

    override fun handle(message: BeginOperatorEnrolment): OperatorRegistrationOptions =
        operators.enrolmentOptions(message.token, operatorIp())
}

/** Not a data class: `toString` must not print the token. [host] is the relying party, as in [FinishOperatorLogin]. */
class FinishOperatorEnrolment(
    val token: String,
    val attestation: OperatorAttestation,
    val challenge: ByteArray,
    val host: String,
    val label: String?,
) : Command<UUID> {
    override val transaction = TransactionScope.NONE
}

class FinishOperatorEnrolmentHandler(
    private val operators: OperatorsService,
) : MessageHandler<FinishOperatorEnrolment, UUID> {
    override val messageType = FinishOperatorEnrolment::class

    override fun handle(message: FinishOperatorEnrolment): UUID =
        operators.enrol(message.token, message.attestation, message.challenge, message.host, message.label, operatorIp())
}

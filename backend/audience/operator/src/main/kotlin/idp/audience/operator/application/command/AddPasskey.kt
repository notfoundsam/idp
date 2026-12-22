package idp.audience.operator.application.command

import idp.operators.application.OperatorAttestation
import idp.operators.application.OperatorsService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import idp.sharedkernel.security.RequiresFreshAuthentication
import java.util.UUID

/** A fresh login first, so the options of a passkey the operator then cannot add are never handed out. */
class BeginPasskeyAddition :
    Command<EnrolmentOptions>,
    RequiresFreshAuthentication {
    override val transaction = TransactionScope.PLATFORM
}

class BeginPasskeyAdditionHandler(
    private val operators: OperatorsService,
) : MessageHandler<BeginPasskeyAddition, EnrolmentOptions> {
    override val messageType = BeginPasskeyAddition::class

    override fun handle(message: BeginPasskeyAddition): EnrolmentOptions {
        val options = operators.passkeyOptions(operatorId())
        return EnrolmentOptions(
            options.challenge,
            options.userHandle,
            options.name,
            options.displayName,
            options.algorithms,
            options.excludeCredentials,
        )
    }
}

/** A stolen session alone must not add a way in that outlives it. [host] is the relying party, as in [FinishOperatorLogin]. */
class AddPasskey(
    val attestation: OperatorAttestation,
    val challenge: ByteArray,
    val host: String,
    val label: String?,
) : Command<UUID>,
    RequiresFreshAuthentication {
    override val transaction = TransactionScope.PLATFORM
}

class AddPasskeyHandler(
    private val operators: OperatorsService,
) : MessageHandler<AddPasskey, UUID> {
    override val messageType = AddPasskey::class

    override fun handle(message: AddPasskey): UUID =
        operators.addPasskey(operatorId(), message.attestation, message.challenge, message.host, message.label, operatorIp())
}

package idp.audience.operator.application.command

import idp.operators.application.LoggedInOperator
import idp.operators.application.OperatorAssertion
import idp.operators.application.OperatorsService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope

/** A challenge for a discoverable passkey of anyone: the caller keeps it in the HTTP session and hands it back with the assertion. */
class BeginOperatorLogin : Command<ByteArray> {
    override val transaction = TransactionScope.NONE
}

class BeginOperatorLoginHandler(
    private val operators: OperatorsService,
) : MessageHandler<BeginOperatorLogin, ByteArray> {
    override val messageType = BeginOperatorLogin::class

    override fun handle(message: BeginOperatorLogin) = operators.loginOptions()
}

/** [host] is the one the request came to, the relying party. */
class FinishOperatorLogin(
    val assertion: OperatorAssertion,
    val challenge: ByteArray,
    val host: String,
) : Command<LoggedInOperator> {
    override val transaction = TransactionScope.NONE
}

class FinishOperatorLoginHandler(
    private val operators: OperatorsService,
) : MessageHandler<FinishOperatorLogin, LoggedInOperator> {
    override val messageType = FinishOperatorLogin::class

    override fun handle(message: FinishOperatorLogin): LoggedInOperator =
        operators.login(message.assertion, message.challenge, message.host, operatorIp())
}

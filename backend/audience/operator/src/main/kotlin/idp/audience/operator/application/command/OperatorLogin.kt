package idp.audience.operator.application.command

import idp.operators.application.OperatorAssertion
import idp.operators.application.OperatorsService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import java.time.Instant
import java.util.UUID

/** A challenge for a discoverable passkey of anyone: the caller keeps it in the HTTP session and hands it back with the assertion. */
class BeginOperatorLogin : Command<LoginChallenge> {
    override val transaction = TransactionScope.NONE
}

class LoginChallenge(
    val challenge: ByteArray,
)

class BeginOperatorLoginHandler(
    private val operators: OperatorsService,
) : MessageHandler<BeginOperatorLogin, LoginChallenge> {
    override val messageType = BeginOperatorLogin::class

    override fun handle(message: BeginOperatorLogin) = LoginChallenge(operators.loginOptions().challenge)
}

/**
 * [host] is the one the request came to, the relying party. The service records a refusal outside its transaction, so this runs in
 * none.
 */
class FinishOperatorLogin(
    val assertion: OperatorAssertion,
    val challenge: ByteArray,
    val host: String,
) : Command<SignedInOperator> {
    override val transaction = TransactionScope.NONE
}

/** [authenticatedAt] is what the session keeps, and what every later request checks against the operator's row. */
class SignedInOperator(
    val id: UUID,
    val displayName: String,
    val authenticatedAt: Instant,
)

class FinishOperatorLoginHandler(
    private val operators: OperatorsService,
) : MessageHandler<FinishOperatorLogin, SignedInOperator> {
    override val messageType = FinishOperatorLogin::class

    override fun handle(message: FinishOperatorLogin): SignedInOperator {
        val operator = operators.login(message.assertion, message.challenge, message.host, operatorIp())
        return SignedInOperator(operator.id, operator.displayName, operator.authenticatedAt)
    }
}

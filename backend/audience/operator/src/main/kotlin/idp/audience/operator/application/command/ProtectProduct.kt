package idp.audience.operator.application.command

import idp.catalog.application.CatalogService
import idp.operators.application.OperatorsService
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import java.util.UUID

/** Stops a product for every tenant at once. Only a change ends it. */
data class SuspendProduct(
    val id: UUID,
) : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

class SuspendProductHandler(
    private val catalog: CatalogService,
    private val operators: OperatorsService,
) : MessageHandler<SuspendProduct, Unit> {
    override val messageType = SuspendProduct::class

    override fun handle(message: SuspendProduct) {
        operators.holdCallerSession()
        catalog.suspendProduct(message.id, operator(), operatorIp())
    }
}

data class RevokeProductKey(
    val id: UUID,
    val kid: String,
) : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

class RevokeProductKeyHandler(
    private val catalog: CatalogService,
    private val operators: OperatorsService,
) : MessageHandler<RevokeProductKey, Unit> {
    override val messageType = RevokeProductKey::class

    override fun handle(message: RevokeProductKey) {
        operators.holdCallerSession()
        catalog.revokeKey(message.id, message.kid, operator(), operatorIp())
    }
}

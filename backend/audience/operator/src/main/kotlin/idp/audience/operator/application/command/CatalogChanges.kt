package idp.audience.operator.application.command

import idp.audience.operator.application.WorkingHours
import idp.catalog.application.CatalogService
import idp.catalog.application.ProductSettings
import idp.operators.application.OperatorsService
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import idp.sharedkernel.domain.DomainRuleViolation
import java.util.UUID

class CatalogChangeIncomplete :
    DomainRuleViolation("A REGISTER names an entity ID and settings, an UPDATE a product and settings, an ADD_KEY a product and a key")

enum class CatalogChangeKind {
    REGISTER,
    UPDATE,
    ADD_KEY,
}

/** [entityId] and maybe [publicKey] come with a REGISTER, [productId] with any other kind, and [resume] with an UPDATE alone. */
data class SubmitCatalogChange(
    val kind: CatalogChangeKind,
    val productId: UUID? = null,
    val entityId: String? = null,
    val settings: ProductSettings? = null,
    val publicKey: String? = null,
    val resume: Boolean = false,
) : Command<UUID> {
    override val transaction = TransactionScope.PLATFORM
}

class SubmitCatalogChangeHandler(
    private val catalog: CatalogService,
    private val operators: OperatorsService,
    private val hours: WorkingHours,
) : MessageHandler<SubmitCatalogChange, UUID> {
    override val messageType = SubmitCatalogChange::class

    override fun handle(message: SubmitCatalogChange): UUID {
        hours.ensureOpen()
        operators.holdCallerSession()
        return when (message.kind) {
            CatalogChangeKind.REGISTER ->
                catalog.submitRegister(
                    missing(message.entityId),
                    missing(message.settings),
                    message.publicKey,
                    operator(),
                    operatorIp(),
                )
            CatalogChangeKind.UPDATE ->
                catalog.submitUpdate(missing(message.productId), missing(message.settings), message.resume, operator(), operatorIp())
            CatalogChangeKind.ADD_KEY ->
                catalog.submitAddKey(missing(message.productId), missing(message.publicKey), operator(), operatorIp())
        }
    }

    private fun <T> missing(value: T?): T = value ?: throw CatalogChangeIncomplete()
}

data class ApproveCatalogChange(
    val id: UUID,
) : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

/** Only an active approver approves, its row held until the approval commits, and an approval counts as for an operator change. */
class ApproveCatalogChangeHandler(
    private val catalog: CatalogService,
    private val operators: OperatorsService,
    private val hours: WorkingHours,
) : MessageHandler<ApproveCatalogChange, Unit> {
    override val messageType = ApproveCatalogChange::class

    override fun handle(message: ApproveCatalogChange) {
        hours.ensureOpen()
        operators.holdCallerSession()
        operators.ensureApprover(operatorId(), AuditTarget.catalogChange(message.id), operatorIp())
        catalog.approveChange(message.id, operator(), operatorIp(), operators::countsApproval)
    }
}

/** Not a data class: the reason is what an operator wrote about a colleague's change, and it stays in the change alone. */
class RejectCatalogChange(
    val id: UUID,
    val reason: String,
) : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

class RejectCatalogChangeHandler(
    private val catalog: CatalogService,
    private val operators: OperatorsService,
) : MessageHandler<RejectCatalogChange, Unit> {
    override val messageType = RejectCatalogChange::class

    override fun handle(message: RejectCatalogChange) {
        operators.holdCallerSession()
        catalog.rejectChange(message.id, message.reason, operator(), operatorIp())
    }
}

/** Not a data class, as [RejectCatalogChange]. */
class VetoCatalogChange(
    val id: UUID,
    val reason: String,
) : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

class VetoCatalogChangeHandler(
    private val catalog: CatalogService,
    private val operators: OperatorsService,
) : MessageHandler<VetoCatalogChange, Unit> {
    override val messageType = VetoCatalogChange::class

    override fun handle(message: VetoCatalogChange) {
        operators.holdCallerSession()
        catalog.vetoChange(message.id, message.reason, operator(), operatorIp())
    }
}

data class CancelCatalogChange(
    val id: UUID,
) : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

class CancelCatalogChangeHandler(
    private val catalog: CatalogService,
    private val operators: OperatorsService,
) : MessageHandler<CancelCatalogChange, Unit> {
    override val messageType = CancelCatalogChange::class

    override fun handle(message: CancelCatalogChange) {
        operators.holdCallerSession()
        catalog.cancelChange(message.id, operator(), operatorIp())
    }
}

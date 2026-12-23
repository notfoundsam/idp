package archfixtures.workinghours.audience.operator.application.command

import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.Query

internal fun ensureWorkingHours() = Unit

class Violation : Command<Unit>

class ViolationHandler : MessageHandler<Violation, Unit> {
    override val messageType = Violation::class

    override fun handle(message: Violation) = Unit
}

class SubmitTenantRequest : Command<Unit>

class SubmitTenantRequestHandler : MessageHandler<SubmitTenantRequest, Unit> {
    override val messageType = SubmitTenantRequest::class

    override fun handle(message: SubmitTenantRequest) {
        System.nanoTime()
        ensureWorkingHours()
    }
}

class ApproveRequest : Command<Unit>

class ApproveRequestHandler : MessageHandler<ApproveRequest, Unit> {
    override val messageType = ApproveRequest::class

    override fun handle(message: ApproveRequest) {
        ensureWorkingHours()
        System.nanoTime()
    }
}

class RejectRequest : Command<Unit>

class RejectRequestHandler : MessageHandler<RejectRequest, Unit> {
    override val messageType = RejectRequest::class

    override fun handle(message: RejectRequest) = ensureWorkingHours()
}

class GetRequest : Query<Unit>

class GetRequestHandler : MessageHandler<GetRequest, Unit> {
    override val messageType = GetRequest::class

    override fun handle(message: GetRequest) = ensureWorkingHours()
}

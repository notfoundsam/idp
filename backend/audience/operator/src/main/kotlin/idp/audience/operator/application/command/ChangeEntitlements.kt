package idp.audience.operator.application.command

import idp.sharedkernel.bus.Command
import idp.sharedkernel.bus.MessageHandler
import idp.sharedkernel.bus.TransactionScope
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.Limit
import idp.sharedkernel.tenant.Plan
import idp.tenancy.application.TenancyService
import java.util.UUID

data class ChangePlan(
    val id: UUID,
    val plan: Plan,
) : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

data class GrantFeature(
    val id: UUID,
    val feature: Feature,
) : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

data class RevokeFeature(
    val id: UUID,
    val feature: Feature,
) : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

data class OverrideLimit(
    val id: UUID,
    val limit: Limit,
    val value: Long,
) : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

data class ClearLimitOverride(
    val id: UUID,
    val limit: Limit,
) : Command<Unit> {
    override val transaction = TransactionScope.PLATFORM
}

class ChangePlanHandler(
    private val tenancy: TenancyService,
) : MessageHandler<ChangePlan, Unit> {
    override val messageType = ChangePlan::class

    override fun handle(message: ChangePlan) {
        tenancy.changePlan(message.id, message.plan, operator(), operatorIp())
    }
}

class GrantFeatureHandler(
    private val tenancy: TenancyService,
) : MessageHandler<GrantFeature, Unit> {
    override val messageType = GrantFeature::class

    override fun handle(message: GrantFeature) {
        tenancy.grantFeature(message.id, message.feature, operator(), operatorIp())
    }
}

class RevokeFeatureHandler(
    private val tenancy: TenancyService,
) : MessageHandler<RevokeFeature, Unit> {
    override val messageType = RevokeFeature::class

    override fun handle(message: RevokeFeature) {
        tenancy.revokeGrant(message.id, message.feature, operator(), operatorIp())
    }
}

class OverrideLimitHandler(
    private val tenancy: TenancyService,
) : MessageHandler<OverrideLimit, Unit> {
    override val messageType = OverrideLimit::class

    override fun handle(message: OverrideLimit) {
        tenancy.overrideLimit(message.id, message.limit, message.value, operator(), operatorIp())
    }
}

class ClearLimitOverrideHandler(
    private val tenancy: TenancyService,
) : MessageHandler<ClearLimitOverride, Unit> {
    override val messageType = ClearLimitOverride::class

    override fun handle(message: ClearLimitOverride) {
        tenancy.clearLimitOverride(message.id, message.limit, operator(), operatorIp())
    }
}

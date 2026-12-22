package idp.audience.operator

import idp.audience.operator.application.command.ApproveApplication
import idp.audience.operator.application.command.ApproveRequest
import idp.audience.operator.application.command.BootstrapServiceTenant
import idp.audience.operator.application.command.CancelOffboarding
import idp.audience.operator.application.command.CancelRequest
import idp.audience.operator.application.command.ChangePlan
import idp.audience.operator.application.command.ClearLimitOverride
import idp.audience.operator.application.command.GrantFeature
import idp.audience.operator.application.command.OffboardTenant
import idp.audience.operator.application.command.OverrideLimit
import idp.audience.operator.application.command.ReinviteServiceTenantAdmin
import idp.audience.operator.application.command.RejectRequest
import idp.audience.operator.application.command.RequestAdminReinvite
import idp.audience.operator.application.command.RequestEntitlements
import idp.audience.operator.application.command.ResumeTenant
import idp.audience.operator.application.command.RevokeFeature
import idp.audience.operator.application.command.SubmitApplication
import idp.audience.operator.application.command.SubmitTenantRequest
import idp.audience.operator.application.command.SuspendTenant
import idp.audience.operator.application.command.reinvite.ReinviteAdmin
import idp.audience.operator.application.query.GetApplication
import idp.audience.operator.application.query.GetRequest
import idp.audience.operator.application.query.GetTenant
import idp.audience.operator.application.query.ListRequests
import idp.sharedkernel.bus.Message
import idp.sharedkernel.security.Permission
import idp.sharedkernel.security.Role
import idp.sharedkernel.security.SecurityConfig
import kotlin.reflect.KClass

private val MANAGE = Permission("tenants.manage")
private val READ = Permission("tenants.read")
private val BOOTSTRAP = Permission("tenants.bootstrap")
private val ENTITLEMENTS = Permission("tenants.entitlements")
private val APPROVE = Permission("tenants.approve")

object OperatorSecurityConfig : SecurityConfig {
    val OPERATOR = Role("Operator")

    /**
     * Whoever IAM lets start the one-off container. Only this role bootstraps and re-invites an admin of the service tenant, and the
     * API never holds it. It never approves.
     */
    val OPERATOR_CLI = Role("OperatorCli")

    override val permissions: Map<KClass<out Message<*>>, Permission?> =
        mapOf(
            SubmitApplication::class to MANAGE,
            ApproveApplication::class to MANAGE,
            SuspendTenant::class to MANAGE,
            ResumeTenant::class to MANAGE,
            OffboardTenant::class to MANAGE,
            CancelOffboarding::class to MANAGE,
            ReinviteAdmin::class to MANAGE,
            ChangePlan::class to ENTITLEMENTS,
            GrantFeature::class to ENTITLEMENTS,
            RevokeFeature::class to ENTITLEMENTS,
            OverrideLimit::class to ENTITLEMENTS,
            ClearLimitOverride::class to ENTITLEMENTS,
            GetTenant::class to READ,
            GetApplication::class to READ,
            BootstrapServiceTenant::class to BOOTSTRAP,
            ReinviteServiceTenantAdmin::class to BOOTSTRAP,
            SubmitTenantRequest::class to MANAGE,
            RequestAdminReinvite::class to MANAGE,
            CancelRequest::class to MANAGE,
            RequestEntitlements::class to ENTITLEMENTS,
            ApproveRequest::class to APPROVE,
            RejectRequest::class to APPROVE,
            GetRequest::class to READ,
            ListRequests::class to READ,
        )

    override val roles: Map<Role, Set<Permission>> =
        mapOf(
            OPERATOR to setOf(MANAGE, READ, ENTITLEMENTS, APPROVE),
            OPERATOR_CLI to setOf(MANAGE, READ, ENTITLEMENTS, BOOTSTRAP),
        )
}

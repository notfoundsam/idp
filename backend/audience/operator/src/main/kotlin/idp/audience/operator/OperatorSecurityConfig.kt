package idp.audience.operator

import idp.audience.operator.application.command.AddPasskey
import idp.audience.operator.application.command.ApproveCatalogChange
import idp.audience.operator.application.command.ApproveOperatorChange
import idp.audience.operator.application.command.ApproveRequest
import idp.audience.operator.application.command.BeginOperatorEnrolment
import idp.audience.operator.application.command.BeginOperatorLogin
import idp.audience.operator.application.command.BeginPasskeyAddition
import idp.audience.operator.application.command.BreakGlassAddOperator
import idp.audience.operator.application.command.BreakGlassGrantApprover
import idp.audience.operator.application.command.BreakGlassReenrolOperator
import idp.audience.operator.application.command.CancelCatalogChange
import idp.audience.operator.application.command.CancelOffboarding
import idp.audience.operator.application.command.CancelOperatorChange
import idp.audience.operator.application.command.CancelRequest
import idp.audience.operator.application.command.FinishOperatorEnrolment
import idp.audience.operator.application.command.FinishOperatorLogin
import idp.audience.operator.application.command.OffboardTenant
import idp.audience.operator.application.command.RejectCatalogChange
import idp.audience.operator.application.command.RejectOperatorChange
import idp.audience.operator.application.command.RejectRequest
import idp.audience.operator.application.command.RemovePasskey
import idp.audience.operator.application.command.RequestAdminReinvite
import idp.audience.operator.application.command.RequestEntitlements
import idp.audience.operator.application.command.ResumeTenant
import idp.audience.operator.application.command.RevokeProductKey
import idp.audience.operator.application.command.SubmitCatalogChange
import idp.audience.operator.application.command.SubmitOperatorChange
import idp.audience.operator.application.command.SubmitTenantRequest
import idp.audience.operator.application.command.SuspendProduct
import idp.audience.operator.application.command.SuspendTenant
import idp.audience.operator.application.command.VetoCatalogChange
import idp.audience.operator.application.command.VetoOperatorChange
import idp.audience.operator.application.command.VetoRequest
import idp.audience.operator.application.query.GetCatalogChange
import idp.audience.operator.application.query.GetOperatorChange
import idp.audience.operator.application.query.GetProduct
import idp.audience.operator.application.query.GetRequest
import idp.audience.operator.application.query.GetTenant
import idp.audience.operator.application.query.ListCatalogChanges
import idp.audience.operator.application.query.ListOperatorChanges
import idp.audience.operator.application.query.ListOperators
import idp.audience.operator.application.query.ListPasskeys
import idp.audience.operator.application.query.ListProducts
import idp.audience.operator.application.query.ListRequests
import idp.audience.operator.application.query.ListTenants
import idp.sharedkernel.bus.Message
import idp.sharedkernel.security.Permission
import idp.sharedkernel.security.Role
import idp.sharedkernel.security.SecurityConfig
import kotlin.reflect.KClass

private val MANAGE = Permission("tenants.manage")
private val READ = Permission("tenants.read")
private val ENTITLEMENTS = Permission("tenants.entitlements")
private val APPROVE = Permission("tenants.approve")
private val VETO = Permission("tenants.veto")
private val OPERATORS_READ = Permission("operators.read")
private val OPERATORS_REQUEST = Permission("operators.request")
private val OPERATORS_APPROVE = Permission("operators.approve")
private val OPERATORS_VETO = Permission("operators.veto")
private val CATALOG_READ = Permission("catalog.read")
private val CATALOG_SUBMIT = Permission("catalog.submit")
private val CATALOG_APPROVE = Permission("catalog.approve")
private val CATALOG_VETO = Permission("catalog.veto")
private val CATALOG_PROTECT = Permission("catalog.protect")
private val BREAK_GLASS = Permission("operators.break_glass")
private val OWN_PASSKEYS = Permission("operators.own_passkeys")

object OperatorSecurityConfig : SecurityConfig {
    val OPERATOR = Role("Operator")

    /**
     * Whoever IAM lets start the one-off container. Only this role adds, re-enrols or makes an approver by the break-glass, and the API
     * never holds it. It never submits an operator or catalog change, never approves and never vetoes a change or a request.
     */
    val OPERATOR_CLI = Role("OperatorCli")

    override val permissions: Map<KClass<out Message<*>>, Permission?> =
        mapOf(
            SuspendTenant::class to MANAGE,
            ResumeTenant::class to MANAGE,
            OffboardTenant::class to MANAGE,
            CancelOffboarding::class to MANAGE,
            GetTenant::class to READ,
            ListTenants::class to READ,
            SubmitTenantRequest::class to MANAGE,
            RequestAdminReinvite::class to MANAGE,
            CancelRequest::class to MANAGE,
            RequestEntitlements::class to ENTITLEMENTS,
            ApproveRequest::class to APPROVE,
            RejectRequest::class to APPROVE,
            VetoRequest::class to VETO,
            GetRequest::class to READ,
            ListRequests::class to READ,
            BeginOperatorLogin::class to null,
            FinishOperatorLogin::class to null,
            BeginOperatorEnrolment::class to null,
            FinishOperatorEnrolment::class to null,
            ListOperators::class to OPERATORS_READ,
            ListOperatorChanges::class to OPERATORS_READ,
            GetOperatorChange::class to OPERATORS_READ,
            SubmitOperatorChange::class to OPERATORS_REQUEST,
            CancelOperatorChange::class to OPERATORS_REQUEST,
            ApproveOperatorChange::class to OPERATORS_APPROVE,
            RejectOperatorChange::class to OPERATORS_APPROVE,
            VetoOperatorChange::class to OPERATORS_VETO,
            ListProducts::class to CATALOG_READ,
            GetProduct::class to CATALOG_READ,
            ListCatalogChanges::class to CATALOG_READ,
            GetCatalogChange::class to CATALOG_READ,
            SubmitCatalogChange::class to CATALOG_SUBMIT,
            CancelCatalogChange::class to CATALOG_SUBMIT,
            ApproveCatalogChange::class to CATALOG_APPROVE,
            RejectCatalogChange::class to CATALOG_APPROVE,
            VetoCatalogChange::class to CATALOG_VETO,
            SuspendProduct::class to CATALOG_PROTECT,
            RevokeProductKey::class to CATALOG_PROTECT,
            BreakGlassAddOperator::class to BREAK_GLASS,
            BreakGlassReenrolOperator::class to BREAK_GLASS,
            BreakGlassGrantApprover::class to BREAK_GLASS,
            ListPasskeys::class to OWN_PASSKEYS,
            BeginPasskeyAddition::class to OWN_PASSKEYS,
            AddPasskey::class to OWN_PASSKEYS,
            RemovePasskey::class to OWN_PASSKEYS,
        )

    override val roles: Map<Role, Set<Permission>> =
        mapOf(
            OPERATOR to
                setOf(
                    MANAGE,
                    READ,
                    ENTITLEMENTS,
                    APPROVE,
                    VETO,
                    OPERATORS_READ,
                    OPERATORS_REQUEST,
                    OPERATORS_APPROVE,
                    OPERATORS_VETO,
                    CATALOG_READ,
                    CATALOG_SUBMIT,
                    CATALOG_APPROVE,
                    CATALOG_VETO,
                    CATALOG_PROTECT,
                    OWN_PASSKEYS,
                ),
            OPERATOR_CLI to setOf(MANAGE, READ, ENTITLEMENTS, BREAK_GLASS, OPERATORS_READ, CATALOG_READ),
        )
}

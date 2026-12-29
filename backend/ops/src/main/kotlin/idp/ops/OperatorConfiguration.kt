package idp.ops

import idp.audience.operator.OperatorSecurityConfig
import idp.audience.operator.application.WorkingHours
import idp.audience.operator.application.command.AddPasskeyHandler
import idp.audience.operator.application.command.ApproveCatalogChangeHandler
import idp.audience.operator.application.command.ApproveOperatorChangeHandler
import idp.audience.operator.application.command.ApproveRequestHandler
import idp.audience.operator.application.command.BeginOperatorEnrolmentHandler
import idp.audience.operator.application.command.BeginOperatorLoginHandler
import idp.audience.operator.application.command.BeginPasskeyAdditionHandler
import idp.audience.operator.application.command.BreakGlassAddOperatorHandler
import idp.audience.operator.application.command.BreakGlassGrantApproverHandler
import idp.audience.operator.application.command.BreakGlassReenrolOperatorHandler
import idp.audience.operator.application.command.CancelCatalogChangeHandler
import idp.audience.operator.application.command.CancelOffboardingHandler
import idp.audience.operator.application.command.CancelOperatorChangeHandler
import idp.audience.operator.application.command.CancelRequestHandler
import idp.audience.operator.application.command.FinishOperatorEnrolmentHandler
import idp.audience.operator.application.command.FinishOperatorLoginHandler
import idp.audience.operator.application.command.OffboardTenantHandler
import idp.audience.operator.application.command.RejectCatalogChangeHandler
import idp.audience.operator.application.command.RejectOperatorChangeHandler
import idp.audience.operator.application.command.RejectRequestHandler
import idp.audience.operator.application.command.RemovePasskeyHandler
import idp.audience.operator.application.command.RequestAdminReinviteHandler
import idp.audience.operator.application.command.RequestEntitlementsHandler
import idp.audience.operator.application.command.ResumeTenantHandler
import idp.audience.operator.application.command.RevokeProductKeyHandler
import idp.audience.operator.application.command.SubmitCatalogChangeHandler
import idp.audience.operator.application.command.SubmitOperatorChangeHandler
import idp.audience.operator.application.command.SubmitTenantRequestHandler
import idp.audience.operator.application.command.SuspendProductHandler
import idp.audience.operator.application.command.SuspendTenantHandler
import idp.audience.operator.application.command.VetoCatalogChangeHandler
import idp.audience.operator.application.command.VetoOperatorChangeHandler
import idp.audience.operator.application.command.VetoRequestHandler
import idp.audience.operator.application.query.GetCatalogChangeHandler
import idp.audience.operator.application.query.GetOperatorChangeHandler
import idp.audience.operator.application.query.GetProductHandler
import idp.audience.operator.application.query.GetRequestHandler
import idp.audience.operator.application.query.GetTenantHandler
import idp.audience.operator.application.query.ListCatalogChangesHandler
import idp.audience.operator.application.query.ListOperatorChangesHandler
import idp.audience.operator.application.query.ListOperatorsHandler
import idp.audience.operator.application.query.ListPasskeysHandler
import idp.audience.operator.application.query.ListProductsHandler
import idp.audience.operator.application.query.ListRequestsHandler
import idp.audience.operator.application.query.ListTenantsHandler
import idp.audience.operator.web.EnvironmentOpsController
import idp.audience.operator.web.OperatorFailureAdvice
import idp.audience.operator.web.OperatorOpsController
import idp.audience.operator.web.OperatorSessions
import idp.audience.operator.web.ProductOpsController
import idp.audience.operator.web.RequestOpsController
import idp.audience.operator.web.SessionOpsController
import idp.audience.operator.web.TenantOpsController
import idp.catalog.application.CatalogService
import idp.operators.application.ApprovalRules
import idp.operators.application.OperatorChangesService
import idp.operators.application.OperatorEmailDomains
import idp.operators.application.OperatorsService
import idp.ops.web.LOCAL
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.bus.CommandBus
import idp.sharedkernel.bus.QueryBus
import idp.sharedkernel.crypto.FieldCipher
import idp.sharedkernel.crypto.KeyManagementService
import idp.sharedkernel.crypto.adapter.KeyManagementSettings
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.security.SecurityConfig
import idp.sharedkernel.tenant.PlatformTransaction
import idp.tenancy.application.TenancyService
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment
import org.springframework.core.env.Profiles
import java.time.Clock
import java.time.Duration

@Configuration(proxyBeanMethods = false)
class OperatorConfiguration(
    @Value("\${idp.ops.required-approvals}") count: Int,
    @Value("\${idp.ops.max-approvers}") max: Int,
    @Value("\${idp.ops.approver-grant-cooldown}") grantCooldown: Duration,
    @Value("\${idp.ops.change-delay}") changeDelay: Duration,
) {
    private val rules = ApprovalRules(count, max, grantCooldown)

    private val requiredApprovals = rules.requiredApprovals

    /** Positive, so every change waits long enough for a veto before `worker` applies it. */
    private val changeDelay = changeDelay.also { require(it.isPositive) { "idp.ops.change-delay must be positive, not $it" } }

    /** The credentials allow `Encrypt` alone, so `FieldCipher` here can store a contact and never read one. */
    @Bean
    fun keyManagement(
        @Value("\${idp.kms.new-keys}") newKeys: String,
        @Value("\${idp.kms.openbao.address}") openBaoAddress: String,
        @Value("\${idp.kms.openbao.token}") openBaoToken: String,
        @Value("\${idp.kms.aws.region}") awsRegion: String,
        @Value("\${idp.kms.aws.key-policy}") awsKeyPolicy: String,
    ): KeyManagementService = KeyManagementSettings(newKeys, openBaoAddress, openBaoToken, awsRegion, awsKeyPolicy).service()

    @Bean
    fun tenancyService(
        platform: PlatformTransaction,
        audit: AuditLog,
        kms: KeyManagementService,
        @Value("\${idp.kms.platform-kek-uri}") platformKekUri: String,
        @Value("\${idp.tenants.base-domain}") baseDomain: String,
        @Value("\${idp.tenants.offboarding-grace}") offboardingGrace: Duration,
        clock: Clock,
    ) = TenancyService(
        platform,
        audit,
        OutboxPublisher(clock),
        FieldCipher.platform(kms, platformKekUri),
        baseDomain,
        clock,
        offboardingGrace,
        changeDelay = changeDelay,
    )

    /** Tests move it to reach the end of a challenge or a session. */
    @Bean
    @ConditionalOnMissingBean
    fun clock(): Clock = Clock.systemUTC()

    @Bean
    fun operatorsService(
        platform: PlatformTransaction,
        audit: AuditLog,
        clock: Clock,
    ) = OperatorsService(platform, audit, clock)

    @Bean
    fun operatorChangesService(
        platform: PlatformTransaction,
        audit: AuditLog,
        @Value("\${idp.ops.operator-email-domains}") emailDomains: List<String>,
        clock: Clock,
    ) = OperatorChangesService(platform, audit, OutboxPublisher(clock), OperatorEmailDomains(emailDomains), rules, changeDelay, clock)

    /** `start` before `end`, or `ops` does not start. */
    @Bean
    fun workingHours(
        @Value("\${idp.ops.working-hours.zone}") zone: String,
        @Value("\${idp.ops.working-hours.start}") start: String,
        @Value("\${idp.ops.working-hours.end}") end: String,
        @Value("\${idp.ops.working-hours.days}") days: String,
        clock: Clock,
    ) = WorkingHours.of(zone, start, end, days, clock)

    @Bean
    fun operatorSecurityConfig(): SecurityConfig = OperatorSecurityConfig

    @Bean
    @ConditionalOnWebApplication
    fun operatorFailureAdvice() = OperatorFailureAdvice()

    @Bean
    fun beginOperatorLoginHandler(operators: OperatorsService) = BeginOperatorLoginHandler(operators)

    @Bean
    fun finishOperatorLoginHandler(operators: OperatorsService) = FinishOperatorLoginHandler(operators)

    @Bean
    fun beginOperatorEnrolmentHandler(operators: OperatorsService) = BeginOperatorEnrolmentHandler(operators)

    @Bean
    fun finishOperatorEnrolmentHandler(operators: OperatorsService) = FinishOperatorEnrolmentHandler(operators)

    @Bean
    fun suspendTenantHandler(
        tenancy: TenancyService,
        operators: OperatorsService,
    ) = SuspendTenantHandler(tenancy, operators)

    @Bean
    fun resumeTenantHandler(
        tenancy: TenancyService,
        operators: OperatorsService,
    ) = ResumeTenantHandler(tenancy, operators)

    @Bean
    fun offboardTenantHandler(
        tenancy: TenancyService,
        operators: OperatorsService,
    ) = OffboardTenantHandler(tenancy, operators)

    @Bean
    fun cancelOffboardingHandler(
        tenancy: TenancyService,
        operators: OperatorsService,
    ) = CancelOffboardingHandler(tenancy, operators)

    @Bean
    fun getTenantHandler(
        tenancy: TenancyService,
        catalog: CatalogService,
    ) = GetTenantHandler(tenancy, catalog)

    @Bean
    fun listTenantsHandler(
        tenancy: TenancyService,
        catalog: CatalogService,
    ) = ListTenantsHandler(tenancy, catalog)

    @Bean
    fun submitTenantRequestHandler(
        tenancy: TenancyService,
        operators: OperatorsService,
        hours: WorkingHours,
        catalog: CatalogService,
    ) = SubmitTenantRequestHandler(tenancy, operators, hours, catalog)

    @Bean
    fun requestEntitlementsHandler(
        tenancy: TenancyService,
        operators: OperatorsService,
        hours: WorkingHours,
        catalog: CatalogService,
    ) = RequestEntitlementsHandler(tenancy, operators, hours, catalog)

    @Bean
    fun requestAdminReinviteHandler(
        tenancy: TenancyService,
        operators: OperatorsService,
        hours: WorkingHours,
    ) = RequestAdminReinviteHandler(tenancy, operators, hours)

    @Bean
    fun approveRequestHandler(
        tenancy: TenancyService,
        operators: OperatorsService,
        hours: WorkingHours,
    ) = ApproveRequestHandler(tenancy, operators, requiredApprovals, hours)

    @Bean
    fun rejectRequestHandler(
        tenancy: TenancyService,
        operators: OperatorsService,
    ) = RejectRequestHandler(tenancy, operators)

    @Bean
    fun vetoRequestHandler(
        tenancy: TenancyService,
        operators: OperatorsService,
    ) = VetoRequestHandler(tenancy, operators)

    @Bean
    fun cancelRequestHandler(
        tenancy: TenancyService,
        operators: OperatorsService,
    ) = CancelRequestHandler(tenancy, operators)

    @Bean
    fun getRequestHandler(
        tenancy: TenancyService,
        operators: OperatorsService,
        catalog: CatalogService,
    ) = GetRequestHandler(tenancy, operators, requiredApprovals, catalog)

    @Bean
    fun listRequestsHandler(
        tenancy: TenancyService,
        operators: OperatorsService,
        catalog: CatalogService,
    ) = ListRequestsHandler(tenancy, operators, requiredApprovals, catalog)

    @Bean
    fun listOperatorsHandler(operators: OperatorsService) = ListOperatorsHandler(operators)

    @Bean
    fun listOperatorChangesHandler(
        changes: OperatorChangesService,
        operators: OperatorsService,
    ) = ListOperatorChangesHandler(changes, operators)

    @Bean
    fun getOperatorChangeHandler(
        changes: OperatorChangesService,
        operators: OperatorsService,
    ) = GetOperatorChangeHandler(changes, operators)

    @Bean
    fun submitOperatorChangeHandler(
        changes: OperatorChangesService,
        operators: OperatorsService,
        hours: WorkingHours,
    ) = SubmitOperatorChangeHandler(changes, operators, hours)

    @Bean
    fun approveOperatorChangeHandler(
        changes: OperatorChangesService,
        operators: OperatorsService,
        hours: WorkingHours,
    ) = ApproveOperatorChangeHandler(changes, operators, hours)

    @Bean
    fun rejectOperatorChangeHandler(
        changes: OperatorChangesService,
        operators: OperatorsService,
    ) = RejectOperatorChangeHandler(changes, operators)

    @Bean
    fun vetoOperatorChangeHandler(
        changes: OperatorChangesService,
        operators: OperatorsService,
    ) = VetoOperatorChangeHandler(changes, operators)

    @Bean
    fun cancelOperatorChangeHandler(
        changes: OperatorChangesService,
        operators: OperatorsService,
    ) = CancelOperatorChangeHandler(changes, operators)

    @Bean
    fun catalogService(
        platform: PlatformTransaction,
        audit: AuditLog,
        clock: Clock,
        environment: Environment,
        @Value("\${idp.egress.allow-local}") localServices: Boolean,
    ): CatalogService {
        check(!(localServices && environment.acceptsProfiles(Profiles.of("prod | staging")))) {
            "Local addresses are refused as services in a deployed profile"
        }
        return CatalogService(platform, audit, OutboxPublisher(clock), requiredApprovals, changeDelay, clock, localServices)
    }

    @Bean
    fun submitCatalogChangeHandler(
        catalog: CatalogService,
        operators: OperatorsService,
        hours: WorkingHours,
    ) = SubmitCatalogChangeHandler(catalog, operators, hours)

    @Bean
    fun approveCatalogChangeHandler(
        catalog: CatalogService,
        operators: OperatorsService,
        hours: WorkingHours,
    ) = ApproveCatalogChangeHandler(catalog, operators, hours)

    @Bean
    fun rejectCatalogChangeHandler(
        catalog: CatalogService,
        operators: OperatorsService,
    ) = RejectCatalogChangeHandler(catalog, operators)

    @Bean
    fun vetoCatalogChangeHandler(
        catalog: CatalogService,
        operators: OperatorsService,
    ) = VetoCatalogChangeHandler(catalog, operators)

    @Bean
    fun cancelCatalogChangeHandler(
        catalog: CatalogService,
        operators: OperatorsService,
    ) = CancelCatalogChangeHandler(catalog, operators)

    @Bean
    fun suspendProductHandler(
        catalog: CatalogService,
        operators: OperatorsService,
    ) = SuspendProductHandler(catalog, operators)

    @Bean
    fun revokeProductKeyHandler(
        catalog: CatalogService,
        operators: OperatorsService,
    ) = RevokeProductKeyHandler(catalog, operators)

    @Bean
    fun listProductsHandler(catalog: CatalogService) = ListProductsHandler(catalog)

    @Bean
    fun getProductHandler(catalog: CatalogService) = GetProductHandler(catalog)

    @Bean
    fun listCatalogChangesHandler(
        catalog: CatalogService,
        operators: OperatorsService,
    ) = ListCatalogChangesHandler(catalog, operators, requiredApprovals)

    @Bean
    fun getCatalogChangeHandler(
        catalog: CatalogService,
        operators: OperatorsService,
    ) = GetCatalogChangeHandler(catalog, operators, requiredApprovals)

    @Bean
    fun productOpsController(
        commands: CommandBus,
        queries: QueryBus,
    ) = ProductOpsController(commands, queries)

    @Bean
    fun breakGlassAddOperatorHandler(changes: OperatorChangesService) = BreakGlassAddOperatorHandler(changes)

    @Bean
    fun breakGlassReenrolOperatorHandler(changes: OperatorChangesService) = BreakGlassReenrolOperatorHandler(changes)

    @Bean
    fun breakGlassGrantApproverHandler(changes: OperatorChangesService) = BreakGlassGrantApproverHandler(changes)

    @Bean
    fun listPasskeysHandler(operators: OperatorsService) = ListPasskeysHandler(operators)

    @Bean
    fun beginPasskeyAdditionHandler(operators: OperatorsService) = BeginPasskeyAdditionHandler(operators)

    @Bean
    fun addPasskeyHandler(operators: OperatorsService) = AddPasskeyHandler(operators)

    @Bean
    fun removePasskeyHandler(operators: OperatorsService) = RemovePasskeyHandler(operators)

    @Bean
    fun requestOpsController(
        commands: CommandBus,
        queries: QueryBus,
    ) = RequestOpsController(commands, queries)

    @Bean
    fun tenantOpsController(
        commands: CommandBus,
        queries: QueryBus,
    ) = TenantOpsController(commands, queries)

    @Bean
    @ConditionalOnWebApplication
    fun sessionOpsController(
        commands: CommandBus,
        sessions: OperatorSessions,
        hours: WorkingHours,
    ) = SessionOpsController(commands, sessions, hours)

    @Bean
    @ConditionalOnWebApplication
    fun operatorOpsController(
        commands: CommandBus,
        queries: QueryBus,
        sessions: OperatorSessions,
    ) = OperatorOpsController(commands, queries, sessions)

    /** Only the service shows a banner, so the CLI starts without the label. */
    @Bean
    @ConditionalOnWebApplication
    fun environmentOpsController(
        @Value("\${idp.ops.environment-label}") label: String,
        environment: Environment,
    ): EnvironmentOpsController {
        val local = environment.acceptsProfiles(Profiles.of(LOCAL))
        check(label.isNotBlank() || local) { "OPS_ENVIRONMENT_LABEL must name the environment outside the $LOCAL profile" }
        return EnvironmentOpsController(label.ifBlank { LOCAL })
    }
}

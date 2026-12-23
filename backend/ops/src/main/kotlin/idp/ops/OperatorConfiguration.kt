package idp.ops

import idp.audience.operator.OperatorSecurityConfig
import idp.audience.operator.application.WorkingHours
import idp.audience.operator.application.command.AddPasskeyHandler
import idp.audience.operator.application.command.ApproveOperatorChangeHandler
import idp.audience.operator.application.command.ApproveRequestHandler
import idp.audience.operator.application.command.BeginOperatorEnrolmentHandler
import idp.audience.operator.application.command.BeginOperatorLoginHandler
import idp.audience.operator.application.command.BeginPasskeyAdditionHandler
import idp.audience.operator.application.command.BreakGlassAddOperatorHandler
import idp.audience.operator.application.command.BreakGlassGrantApproverHandler
import idp.audience.operator.application.command.BreakGlassReenrolOperatorHandler
import idp.audience.operator.application.command.CancelOffboardingHandler
import idp.audience.operator.application.command.CancelOperatorChangeHandler
import idp.audience.operator.application.command.CancelRequestHandler
import idp.audience.operator.application.command.FinishOperatorEnrolmentHandler
import idp.audience.operator.application.command.FinishOperatorLoginHandler
import idp.audience.operator.application.command.OffboardTenantHandler
import idp.audience.operator.application.command.RejectOperatorChangeHandler
import idp.audience.operator.application.command.RejectRequestHandler
import idp.audience.operator.application.command.RemovePasskeyHandler
import idp.audience.operator.application.command.RequestAdminReinviteHandler
import idp.audience.operator.application.command.RequestEntitlementsHandler
import idp.audience.operator.application.command.ResumeTenantHandler
import idp.audience.operator.application.command.SubmitOperatorChangeHandler
import idp.audience.operator.application.command.SubmitTenantRequestHandler
import idp.audience.operator.application.command.SuspendTenantHandler
import idp.audience.operator.application.command.VetoOperatorChangeHandler
import idp.audience.operator.application.command.VetoRequestHandler
import idp.audience.operator.application.query.GetOperatorChangeHandler
import idp.audience.operator.application.query.GetRequestHandler
import idp.audience.operator.application.query.GetTenantHandler
import idp.audience.operator.application.query.ListOperatorChangesHandler
import idp.audience.operator.application.query.ListOperatorsHandler
import idp.audience.operator.application.query.ListPasskeysHandler
import idp.audience.operator.application.query.ListRequestsHandler
import idp.audience.operator.web.EnvironmentOpsController
import idp.audience.operator.web.OperatorFailureAdvice
import idp.audience.operator.web.OperatorOpsController
import idp.audience.operator.web.OperatorSessions
import idp.audience.operator.web.RequestOpsController
import idp.audience.operator.web.SessionOpsController
import idp.audience.operator.web.TenantOpsController
import idp.operators.application.ApproverGrants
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
) {
    /** Below one a request would apply without any approval but its author's submission. */
    private val requiredApprovals = count.also { require(it >= 1) { "idp.ops.required-approvals must be at least 1, not $it" } }

    /** One more than the approvals, so a change can still find its approvals while its target is an approver. */
    private val maxApprovers =
        max.also {
            require(it >= requiredApprovals + 1) {
                "idp.ops.max-approvers must be at least idp.ops.required-approvals + 1, ${requiredApprovals + 1}, not $it"
            }
        }

    private val grants = ApproverGrants(maxApprovers, grantCooldown)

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
        @Value("\${idp.ops.change-delay}") changeDelay: Duration,
        clock: Clock,
    ): TenancyService {
        require(changeDelay.isPositive) { "idp.ops.change-delay must be positive, not $changeDelay" }
        return TenancyService(
            platform,
            audit,
            OutboxPublisher(clock),
            FieldCipher.platform(kms, platformKekUri),
            baseDomain,
            clock,
            offboardingGrace,
            changeDelay = changeDelay,
        )
    }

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

    /** Positive, so every change waits long enough for a veto before `worker` applies it. */
    @Bean
    fun operatorChangesService(
        platform: PlatformTransaction,
        audit: AuditLog,
        @Value("\${idp.ops.operator-email-domains}") emailDomains: List<String>,
        @Value("\${idp.ops.change-delay}") changeDelay: Duration,
        clock: Clock,
    ): OperatorChangesService {
        require(changeDelay.isPositive) { "idp.ops.change-delay must be positive, not $changeDelay" }
        return OperatorChangesService(platform, audit, OutboxPublisher(clock), OperatorEmailDomains(emailDomains), changeDelay, clock)
    }

    /** `start` before `end`, or `ops` does not start. */
    @Bean
    fun workingHours(
        @Value("\${idp.ops.working-hours.zone}") zone: String,
        @Value("\${idp.ops.working-hours.start}") start: String,
        @Value("\${idp.ops.working-hours.end}") end: String,
        @Value("\${idp.ops.working-hours.days}") days: String,
    ) = WorkingHours.of(zone, start, end, days)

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
    fun getTenantHandler(tenancy: TenancyService) = GetTenantHandler(tenancy)

    @Bean
    fun submitTenantRequestHandler(
        tenancy: TenancyService,
        operators: OperatorsService,
        hours: WorkingHours,
        clock: Clock,
    ) = SubmitTenantRequestHandler(tenancy, operators, hours, clock)

    @Bean
    fun requestEntitlementsHandler(
        tenancy: TenancyService,
        operators: OperatorsService,
        hours: WorkingHours,
        clock: Clock,
    ) = RequestEntitlementsHandler(tenancy, operators, hours, clock)

    @Bean
    fun requestAdminReinviteHandler(
        tenancy: TenancyService,
        operators: OperatorsService,
        hours: WorkingHours,
        clock: Clock,
    ) = RequestAdminReinviteHandler(tenancy, operators, hours, clock)

    @Bean
    fun approveRequestHandler(
        tenancy: TenancyService,
        operators: OperatorsService,
        hours: WorkingHours,
        clock: Clock,
    ) = ApproveRequestHandler(tenancy, operators, requiredApprovals, hours, clock)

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
    ) = GetRequestHandler(tenancy, operators, requiredApprovals)

    @Bean
    fun listRequestsHandler(
        tenancy: TenancyService,
        operators: OperatorsService,
    ) = ListRequestsHandler(tenancy, operators, requiredApprovals)

    @Bean
    fun listOperatorsHandler(operators: OperatorsService) = ListOperatorsHandler(operators)

    @Bean
    fun listOperatorChangesHandler(
        changes: OperatorChangesService,
        operators: OperatorsService,
    ) = ListOperatorChangesHandler(changes, operators, requiredApprovals)

    @Bean
    fun getOperatorChangeHandler(
        changes: OperatorChangesService,
        operators: OperatorsService,
    ) = GetOperatorChangeHandler(changes, operators, requiredApprovals)

    @Bean
    fun submitOperatorChangeHandler(
        changes: OperatorChangesService,
        operators: OperatorsService,
        hours: WorkingHours,
        clock: Clock,
    ) = SubmitOperatorChangeHandler(changes, operators, grants, hours, clock)

    @Bean
    fun approveOperatorChangeHandler(
        changes: OperatorChangesService,
        operators: OperatorsService,
        hours: WorkingHours,
        clock: Clock,
    ) = ApproveOperatorChangeHandler(changes, operators, requiredApprovals, grants, hours, clock)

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
    fun breakGlassAddOperatorHandler(changes: OperatorChangesService) = BreakGlassAddOperatorHandler(changes, requiredApprovals)

    @Bean
    fun breakGlassReenrolOperatorHandler(changes: OperatorChangesService) = BreakGlassReenrolOperatorHandler(changes, requiredApprovals)

    @Bean
    fun breakGlassGrantApproverHandler(changes: OperatorChangesService) =
        BreakGlassGrantApproverHandler(changes, requiredApprovals, maxApprovers)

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
        clock: Clock,
    ) = SessionOpsController(commands, sessions, hours, clock)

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

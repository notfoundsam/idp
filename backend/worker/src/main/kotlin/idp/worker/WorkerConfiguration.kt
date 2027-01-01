package idp.worker

import idp.audit.application.AuditService
import idp.audit.application.OperatorAuditService
import idp.authentication.application.AuthenticationService
import idp.authentication.application.TrustedDeviceService
import idp.catalog.application.CatalogEvents
import idp.catalog.application.CatalogService
import idp.federation.application.FederationEvents
import idp.federation.application.FederationService
import idp.identity.application.DirectoryTokenService
import idp.identity.application.GroupService
import idp.identity.application.IdentityService
import idp.identity.application.PasskeyService
import idp.identity.application.TotpService
import idp.identity.application.UserImportEvents
import idp.identity.application.UserImportService
import idp.operators.application.ApprovalRules
import idp.operators.application.OperatorChangesService
import idp.operators.application.OperatorEmailDomains
import idp.operators.application.OperatorEvents
import idp.operators.application.OperatorsService
import idp.operators.application.OpsHost
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.crypto.FieldCipher
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.crypto.KeyManagementService
import idp.sharedkernel.crypto.SigningKeys
import idp.sharedkernel.crypto.adapter.KeyManagementSettings
import idp.sharedkernel.erasure.ErasureJournal
import idp.sharedkernel.erasure.adapter.ErasureJournalSettings
import idp.sharedkernel.mail.adapter.aws.SesMailTransport
import idp.sharedkernel.migration.TenantMigrationRunner
import idp.sharedkernel.migration.TenantSchemaFactory
import idp.sharedkernel.observability.Failures
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.persistence.DatabaseLogin
import idp.sharedkernel.scheduling.ScheduledJob
import idp.sharedkernel.scheduling.TenantCleanup
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantTransaction
import idp.tenancy.application.TenancyEvents
import idp.tenancy.application.TenancyService
import idp.worker.crypto.KekMoveJob
import idp.worker.crypto.PreviousKekJob
import idp.worker.handlers.AccountResetMailHandler
import idp.worker.handlers.CatalogChangeDueHandler
import idp.worker.handlers.DirectoryTokenMailHandler
import idp.worker.handlers.EmailChangeMailHandler
import idp.worker.handlers.EmailChangedMailHandler
import idp.worker.handlers.ErasureJournalHandler
import idp.worker.handlers.FactorAddedMailHandler
import idp.worker.handlers.InvitationMailHandler
import idp.worker.handlers.LoginPressureMailHandler
import idp.worker.handlers.OperatorAlertMailHandler
import idp.worker.handlers.OperatorChangeDueHandler
import idp.worker.handlers.OperatorEnrolmentMailHandler
import idp.worker.handlers.PasswordResetMailHandler
import idp.worker.handlers.ProductChangedHandler
import idp.worker.handlers.ReinviteAdminHandler
import idp.worker.handlers.TenantProductsHandler
import idp.worker.handlers.TenantRequestDueHandler
import idp.worker.handlers.TenantSuspendedHandler
import idp.worker.handlers.UserImportHandler
import idp.worker.handlers.catalogAlert
import idp.worker.handlers.operatorAlert
import idp.worker.handlers.tenantRequestAlert
import idp.worker.mail.MailAddress
import idp.worker.mail.MailDispatcher
import idp.worker.mail.MailRecipients
import idp.worker.mail.MailTemplates
import idp.worker.mail.TransportMailSender
import idp.worker.offboarding.TenantOffboardingProcess
import idp.worker.provisioning.TenantProvisioningProcess
import idp.worker.seed.LOCAL_ONLY
import idp.worker.seed.localApprovalCounts
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment
import org.springframework.core.env.Profiles
import org.springframework.mail.javamail.JavaMailSender
import java.time.Duration
import javax.sql.DataSource

@Configuration(proxyBeanMethods = false)
class WorkerConfiguration(
    @Value("\${idp.ops.change-delay}") changeDelay: Duration,
) {
    /** Positive, as `ops` refuses any other, so every change and re-invite waited long enough for a veto. */
    private val changeDelay = changeDelay.also { require(it.isPositive) { "idp.ops.change-delay must be positive, not $it" } }

    @Bean
    fun platformTransaction(dataSource: DataSource) = PlatformTransaction(dataSource)

    @Bean
    fun tenantTransaction(dataSource: DataSource) = TenantTransaction(dataSource)

    @Bean
    fun keyManagementSettings(
        @Value("\${idp.kms.new-keys}") newKeys: String,
        @Value("\${idp.kms.openbao.address}") openBaoAddress: String,
        @Value("\${idp.kms.openbao.token}") openBaoToken: String,
        @Value("\${idp.kms.aws.region}") awsRegion: String,
        @Value("\${idp.kms.aws.key-policy}") awsKeyPolicy: String,
    ) = KeyManagementSettings(newKeys, openBaoAddress, openBaoToken, awsRegion, awsKeyPolicy)

    @Bean
    fun keyManagement(settings: KeyManagementSettings): KeyManagementService = settings.service()

    @Bean
    fun signingKeys(
        settings: KeyManagementSettings,
        @Value("\${idp.kms.signing-key-uris}") uris: List<String>,
    ): SigningKeys = settings.signingKeys(uris)

    @Bean
    fun keyHierarchy(
        kms: KeyManagementService,
        transaction: TenantTransaction,
        platform: PlatformTransaction,
        @Value("\${idp.kms.key-cache-ttl}") ttl: Duration,
    ) = KeyHierarchy(kms, transaction, platform, ttl)

    @Bean
    fun kekMoveJob(
        tenancy: TenancyService,
        kms: KeyManagementService,
        keys: KeyHierarchy,
        transaction: TenantTransaction,
        audit: AuditLog,
        @Value("\${idp.kms.new-keys}") newKeys: String,
        @Value("\${idp.kms.previous-kek-retention}") retention: Duration,
        failures: Failures,
    ): ScheduledJob = KekMoveJob(tenancy, kms, keys, transaction, audit, newKeys, retention, failures)

    @Bean
    fun previousKekJob(
        tenancy: TenancyService,
        kms: KeyManagementService,
        transaction: TenantTransaction,
        audit: AuditLog,
        failures: Failures,
    ): ScheduledJob = PreviousKekJob(tenancy, kms, transaction, audit, failures)

    @Bean
    fun auditLog(
        transaction: TenantTransaction,
        keys: KeyHierarchy,
    ) = AuditService(transaction, keys)

    @Bean
    fun tenancyService(
        platform: PlatformTransaction,
        audit: AuditLog,
        kms: KeyManagementService,
        @Value("\${idp.kms.platform-kek-uri}") platformKekUri: String,
        @Value("\${idp.tenants.base-domain}") baseDomain: String,
    ) = TenancyService(platform, audit, OutboxPublisher(), FieldCipher.platform(kms, platformKekUri), baseDomain)

    @Bean
    fun identityService(
        transaction: TenantTransaction,
        keys: KeyHierarchy,
        audit: AuditLog,
    ) = IdentityService(transaction, keys, audit, OutboxPublisher())

    @Bean
    fun federationService(
        transaction: TenantTransaction,
        keys: KeyHierarchy,
        audit: AuditLog,
        identity: IdentityService,
    ) = FederationService(transaction, keys, audit, identity)

    @Bean
    fun samlRequestCleanup(federation: FederationService): TenantCleanup = federation.requestCleanup

    @Bean
    fun invitationCleanup(identity: IdentityService): TenantCleanup = identity.invitationCleanup

    @Bean
    fun recoveryCleanup(identity: IdentityService): TenantCleanup = identity.recoveryCleanup

    @Bean
    fun passkeyChallengeCleanup(identity: IdentityService): TenantCleanup = identity.passkeyChallengeCleanup

    @Bean
    fun noticeCleanup(identity: IdentityService): TenantCleanup = identity.noticeCleanup

    /** `worker` starts no flow. The two credential services are here only because the service reads factors through them. */
    @Bean
    fun authenticationService(
        transaction: TenantTransaction,
        keys: KeyHierarchy,
        audit: AuditLog,
        identity: IdentityService,
        devices: TrustedDeviceService,
    ) = AuthenticationService(
        transaction,
        keys,
        audit,
        identity,
        TotpService(transaction, keys, audit, OutboxPublisher()),
        PasskeyService(transaction, audit, OutboxPublisher()),
        devices,
    )

    @Bean
    fun trustedDeviceService(
        transaction: TenantTransaction,
        audit: AuditLog,
    ) = TrustedDeviceService(transaction, audit)

    @Bean
    fun flowCleanup(authentication: AuthenticationService): TenantCleanup = authentication.flowCleanup

    @Bean
    fun sessionCleanup(authentication: AuthenticationService): TenantCleanup = authentication.sessionCleanup

    @Bean
    fun deviceCleanup(devices: TrustedDeviceService): TenantCleanup = devices.cleanup

    @Bean
    fun tenantSuspendedHandler(authentication: AuthenticationService) = TenantSuspendedHandler(authentication)

    @Bean
    fun mailDispatcher(
        smtp: JavaMailSender,
        identity: IdentityService,
        environment: Environment,
        @Value("\${idp.mail.from}") from: String,
        @Value("\${idp.mail.ses-region}") sesRegion: String,
    ): MailDispatcher {
        check(sesRegion.isNotBlank() || !environment.acceptsProfiles(Profiles.of("prod | staging"))) {
            "MAIL_SES_REGION is missing: a deployed worker sends through the API of SES, whose rights come from its task role"
        }
        val sender = if (sesRegion.isBlank()) smtp else TransportMailSender(SesMailTransport.create(sesRegion))
        return MailDispatcher(sender, mailRecipients(identity), MailTemplates(), from)
    }

    @Bean
    fun invitationMailHandler(
        identity: IdentityService,
        tenancy: TenancyService,
        mail: MailDispatcher,
    ) = InvitationMailHandler(identity, tenancy, mail)

    @Bean
    fun passwordResetMailHandler(
        identity: IdentityService,
        tenancy: TenancyService,
        mail: MailDispatcher,
    ) = PasswordResetMailHandler(identity, tenancy, mail)

    @Bean
    fun emailChangeMailHandler(
        identity: IdentityService,
        tenancy: TenancyService,
        mail: MailDispatcher,
    ) = EmailChangeMailHandler(identity, tenancy, mail)

    @Bean
    fun emailChangedMailHandler(
        identity: IdentityService,
        tenancy: TenancyService,
        mail: MailDispatcher,
    ) = EmailChangedMailHandler(identity, tenancy, mail)

    @Bean
    fun passkeyAddedMailHandler(
        tenancy: TenancyService,
        mail: MailDispatcher,
    ) = FactorAddedMailHandler.passkey(tenancy, mail)

    @Bean
    fun totpAddedMailHandler(
        tenancy: TenancyService,
        mail: MailDispatcher,
    ) = FactorAddedMailHandler.totp(tenancy, mail)

    @Bean
    fun passwordChangedMailHandler(
        tenancy: TenancyService,
        mail: MailDispatcher,
    ) = AccountResetMailHandler.password(tenancy, mail)

    @Bean
    fun mfaResetMailHandler(
        tenancy: TenancyService,
        mail: MailDispatcher,
    ) = AccountResetMailHandler.mfa(tenancy, mail)

    @Bean
    fun directoryTokenService(
        transaction: TenantTransaction,
        audit: AuditService,
    ) = DirectoryTokenService(transaction, audit, OutboxPublisher())

    @Bean
    fun userImportService(
        transaction: TenantTransaction,
        keys: KeyHierarchy,
        audit: AuditService,
        identity: IdentityService,
    ) = UserImportService(transaction, keys, audit, OutboxPublisher(), identity, GroupService(transaction, audit))

    @Bean
    fun userImportCleanup(imports: UserImportService): TenantCleanup = imports.cleanup

    @Bean
    fun userImportCheckHandler(
        tenancy: TenancyService,
        imports: UserImportService,
    ) = UserImportHandler("user-import-check", UserImportEvents.CHECK_DUE, tenancy, imports, imports::check)

    @Bean
    fun userImportBatchHandler(
        tenancy: TenancyService,
        imports: UserImportService,
    ) = UserImportHandler("user-import-batch", UserImportEvents.BATCH_DUE, tenancy, imports, imports::applyNext)

    @Bean
    fun directoryTokenJob(
        tenancy: TenancyService,
        tokens: DirectoryTokenService,
        failures: Failures,
    ) = DirectoryTokenJob(tenancy, tokens, failures)

    @Bean
    fun directoryTokenMailHandler(
        tokens: DirectoryTokenService,
        identity: IdentityService,
        tenancy: TenancyService,
        mail: MailDispatcher,
    ) = DirectoryTokenMailHandler(tokens, identity, tenancy, mail)

    @Bean
    fun loginPressureMailHandler(
        identity: IdentityService,
        audit: AuditService,
        tenancy: TenancyService,
        mail: MailDispatcher,
    ) = LoginPressureMailHandler(identity, audit, tenancy, mail)

    /**
     * Only [OperatorsService.issueEnrolment], which records nothing, [OperatorsService.holdsApproval] and [OperatorsService.operators],
     * which the alerts read, run here.
     */
    @Bean
    fun operatorsService(platform: PlatformTransaction) = OperatorsService(platform, OperatorAuditService(platform))

    /** Read at startup, so a task without the domains fails at once rather than when it first applies an added operator. */
    @Bean
    fun operatorEmailDomains(
        @Value("\${idp.ops.operator-email-domains}") domains: List<String>,
    ) = OperatorEmailDomains(domains)

    /** The rules of `ops`, checked again when a change applies, and refused at startup as `ops` refuses them. */
    @Bean
    fun approvalRules(
        @Value("\${idp.ops.required-approvals}") requiredApprovals: Int,
        @Value("\${idp.ops.max-approvers}") maxApprovers: Int,
        @Value("\${idp.ops.approver-grant-cooldown}") cooldown: Duration,
    ) = ApprovalRules(requiredApprovals, maxApprovers, cooldown)

    /** Applies the operator changes `ops` scheduled, recording in the operator journal as `ops` does. */
    @Bean
    fun operatorChangesService(
        platform: PlatformTransaction,
        domains: OperatorEmailDomains,
        rules: ApprovalRules,
    ) = OperatorChangesService(platform, OperatorAuditService(platform), OutboxPublisher(), domains, rules, changeDelay)

    @Bean
    fun operatorChangeDueHandler(changes: OperatorChangesService) = OperatorChangeDueHandler(changes)

    /**
     * Applies the re-invites `ops` scheduled, recording in the operator journal as `ops` does, never in the tenant's. An approval counts
     * by the rule of `operators`, its operator's row held until the apply commits; locally the approvals of `approve-local` count too, as
     * its operator stands in for a second one.
     */
    @Bean
    fun tenantRequestDueHandler(
        platform: PlatformTransaction,
        operators: OperatorsService,
        kms: KeyManagementService,
        environment: Environment,
        rules: ApprovalRules,
        @Value("\${idp.kms.platform-kek-uri}") platformKekUri: String,
        @Value("\${idp.tenants.base-domain}") baseDomain: String,
    ): TenantRequestDueHandler {
        val tenancy = operatorJournalTenancy(platform, kms, platformKekUri, baseDomain, changeDelay)
        val counts = if (environment.acceptsProfiles(Profiles.of(LOCAL_ONLY))) localApprovalCounts(operators) else operators::holdsApproval
        return TenantRequestDueHandler(tenancy, rules.requiredApprovals, counts)
    }

    /** Applies the changes of the catalog `ops` scheduled, recording in the operator journal as `ops` does. */
    @Bean
    fun catalogService(
        platform: PlatformTransaction,
        rules: ApprovalRules,
    ) = CatalogService(platform, OperatorAuditService(platform), OutboxPublisher(), rules.requiredApprovals, changeDelay)

    @Bean
    fun catalogChangeDueHandler(
        catalog: CatalogService,
        operators: OperatorsService,
    ) = CatalogChangeDueHandler(catalog, operators::holdsApproval)

    @Bean
    fun productChangedHandler(tenancy: TenancyService) = ProductChangedHandler(tenancy)

    @Bean
    fun heldProductsHandler(
        tenancy: TenancyService,
        catalog: CatalogService,
        federation: FederationService,
    ) = TenantProductsHandler("held-products", TenancyEvents.ENTITLEMENTS_CHANGED, tenancy, catalog, federation)

    @Bean
    fun changedProductsHandler(
        tenancy: TenancyService,
        catalog: CatalogService,
        federation: FederationService,
    ) = TenantProductsHandler("changed-products", TenancyEvents.PRODUCTS_CHANGED, tenancy, catalog, federation)

    /** The tenant removed an SP of its own, whose entity ID a product may have waited for. */
    @Bean
    fun freedProductsHandler(
        tenancy: TenancyService,
        catalog: CatalogService,
        federation: FederationService,
    ) = TenantProductsHandler("freed-products", FederationEvents.SP_REMOVED, tenancy, catalog, federation)

    @Bean
    fun operatorEnrolmentMailHandler(
        operators: OperatorsService,
        platform: PlatformTransaction,
        mail: MailDispatcher,
        @Value("\${idp.tenants.base-domain}") baseDomain: String,
    ) = OperatorEnrolmentMailHandler(operators, platform, mail, OpsHost.of(baseDomain))

    @Bean
    fun operatorAlertMailHandler(
        operators: OperatorsService,
        mail: MailDispatcher,
        @Value("\${idp.tenants.base-domain}") baseDomain: String,
        @Value("\${idp.ops.security-alert-email}") securityAddress: String,
        @Value("\${idp.ops.working-hours.zone}") zone: String,
    ) = OperatorAlertMailHandler(
        "operator-alert-mail",
        OperatorEvents.ALERT,
        ::operatorAlert,
        operators,
        mail,
        OpsHost.of(baseDomain),
        securityAddress,
        zone,
    )

    @Bean
    fun tenantRequestAlertMailHandler(
        operators: OperatorsService,
        mail: MailDispatcher,
        @Value("\${idp.tenants.base-domain}") baseDomain: String,
        @Value("\${idp.ops.security-alert-email}") securityAddress: String,
        @Value("\${idp.ops.working-hours.zone}") zone: String,
    ) = OperatorAlertMailHandler(
        "tenant-request-alert-mail",
        TenancyEvents.REQUEST_ALERT,
        ::tenantRequestAlert,
        operators,
        mail,
        OpsHost.of(baseDomain),
        securityAddress,
        zone,
    )

    @Bean
    fun catalogAlertMailHandler(
        operators: OperatorsService,
        mail: MailDispatcher,
        @Value("\${idp.tenants.base-domain}") baseDomain: String,
        @Value("\${idp.ops.security-alert-email}") securityAddress: String,
        @Value("\${idp.ops.working-hours.zone}") zone: String,
    ) = OperatorAlertMailHandler(
        "catalog-alert-mail",
        CatalogEvents.ALERT,
        ::catalogAlert,
        operators,
        mail,
        OpsHost.of(baseDomain),
        securityAddress,
        zone,
    )

    @Bean
    fun reinviteAdminHandler(
        tenancy: TenancyService,
        identity: IdentityService,
        authentication: AuthenticationService,
        transaction: TenantTransaction,
    ) = ReinviteAdminHandler(tenancy, identity, authentication, transaction)

    @Bean
    fun erasureJournal(
        @Value("\${idp.erasures.s3.bucket}") bucket: String,
        @Value("\${idp.erasures.s3.region}") region: String,
        @Value("\${idp.erasures.file}") file: String,
    ): ErasureJournal = ErasureJournalSettings(bucket, region, file).journal()

    @Bean
    fun erasureJournalHandler(journal: ErasureJournal) = ErasureJournalHandler(journal)

    /** No pool and no bean: provisioning is rare, and a second `DataSource` bean would switch off the runtime one. */
    @Bean
    fun tenantProvisioningProcess(
        tenancy: TenancyService,
        kms: KeyManagementService,
        keys: KeyHierarchy,
        identity: IdentityService,
        federation: FederationService,
        login: DatabaseLogin,
        @Value("\${idp.provisioner.url}") url: String,
        @Value("\${idp.provisioner.username}") username: String,
        @Value("\${idp.provisioner.password}") password: String,
    ): TenantProvisioningProcess {
        val provisioner = login.dataSource(url, username, password)
        return TenantProvisioningProcess(
            tenancy,
            TenantSchemaFactory(provisioner),
            TenantMigrationRunner(provisioner),
            kms,
            keys,
            identity,
            federation,
        )
    }

    /** Through the provisioner for the same reason as [tenantProvisioningProcess]: only `idp_owner` drops a schema and a role. */
    @Bean
    fun tenantOffboardingProcess(
        tenancy: TenancyService,
        kms: KeyManagementService,
        journal: ErasureJournal,
        login: DatabaseLogin,
        @Value("\${idp.provisioner.url}") url: String,
        @Value("\${idp.provisioner.username}") username: String,
        @Value("\${idp.provisioner.password}") password: String,
    ) = TenantOffboardingProcess(tenancy, TenantSchemaFactory(login.dataSource(url, username, password)), kms, journal)

    private fun mailRecipients(identity: IdentityService) =
        MailRecipients { userId, which ->
            when (which) {
                MailAddress.CURRENT -> identity.emailOf(userId)
                MailAddress.PENDING -> identity.pendingEmailOf(userId)
                MailAddress.PREVIOUS -> identity.previousEmailOf(userId)
            }
        }
}

/**
 * Decides tenant requests as `ops` does, recording in the operator journal, never in a tenant's: the re-invites `worker` applies, and
 * locally, through the provisioner since `worker_runtime` may not decide requests, those of the local operators. A re-invite they
 * approve waits [changeDelay], as one of `ops` does.
 */
internal fun operatorJournalTenancy(
    platform: PlatformTransaction,
    kms: KeyManagementService,
    platformKekUri: String,
    baseDomain: String,
    changeDelay: Duration,
) = TenancyService(
    platform,
    OperatorAuditService(platform),
    OutboxPublisher(),
    FieldCipher.platform(kms, platformKekUri),
    baseDomain,
    changeDelay = changeDelay,
)

package idp.app.admin

import idp.audience.admin.AdminSecurityConfig
import idp.audience.admin.AdminThrottleConfig
import idp.audience.admin.application.command.ActivateProvisioningHandler
import idp.audience.admin.application.command.AddGroupMembersHandler
import idp.audience.admin.application.command.AssignGroupsHandler
import idp.audience.admin.application.command.AssignUsersHandler
import idp.audience.admin.application.command.BlockUserHandler
import idp.audience.admin.application.command.CancelUserImportHandler
import idp.audience.admin.application.command.ChangeGroupHandler
import idp.audience.admin.application.command.ChangeSpSettingsHandler
import idp.audience.admin.application.command.ChangeUsernameHandler
import idp.audience.admin.application.command.CheckProvisioningHandler
import idp.audience.admin.application.command.CompleteKeyRotationHandler
import idp.audience.admin.application.command.ConnectProvisioningHandler
import idp.audience.admin.application.command.CreateDirectoryTokenHandler
import idp.audience.admin.application.command.CreateGroupHandler
import idp.audience.admin.application.command.DeleteGroupHandler
import idp.audience.admin.application.command.DemoteToUserHandler
import idp.audience.admin.application.command.DisconnectDirectoryHandler
import idp.audience.admin.application.command.EndAllSessionsHandler
import idp.audience.admin.application.command.EndUserSessionsHandler
import idp.audience.admin.application.command.EraseUserHandler
import idp.audience.admin.application.command.InviteUserHandler
import idp.audience.admin.application.command.IssueActivationLinksHandler
import idp.audience.admin.application.command.IssueResetLinkHandler
import idp.audience.admin.application.command.PauseProvisioningHandler
import idp.audience.admin.application.command.PromoteToAdminHandler
import idp.audience.admin.application.command.RegisterServiceProviderHandler
import idp.audience.admin.application.command.RemoveEmailHandler
import idp.audience.admin.application.command.RemoveGroupMembersHandler
import idp.audience.admin.application.command.RemoveProvisioningHandler
import idp.audience.admin.application.command.RemoveServiceProviderHandler
import idp.audience.admin.application.command.ResendInvitationHandler
import idp.audience.admin.application.command.ResetMfaHandler
import idp.audience.admin.application.command.ResetPolicyHandler
import idp.audience.admin.application.command.RevokeDirectoryTokenHandler
import idp.audience.admin.application.command.SavePolicyHandler
import idp.audience.admin.application.command.StartKeyRotationHandler
import idp.audience.admin.application.command.StartUserImportHandler
import idp.audience.admin.application.command.SyncProvisioningHandler
import idp.audience.admin.application.command.UnassignGroupsHandler
import idp.audience.admin.application.command.UnassignUsersHandler
import idp.audience.admin.application.command.UnblockUserHandler
import idp.audience.admin.application.command.UploadUserImportHandler
import idp.audience.admin.application.query.FindUserByLoginHandler
import idp.audience.admin.application.query.GetAssignedGroupsHandler
import idp.audience.admin.application.query.GetAssignedUsersHandler
import idp.audience.admin.application.query.GetDirectoryHandler
import idp.audience.admin.application.query.GetEntitlementsHandler
import idp.audience.admin.application.query.GetGroupHandler
import idp.audience.admin.application.query.GetLatestUserImportHandler
import idp.audience.admin.application.query.GetOverviewHandler
import idp.audience.admin.application.query.GetPolicyHandler
import idp.audience.admin.application.query.GetProvisioningHandler
import idp.audience.admin.application.query.GetServiceProviderHandler
import idp.audience.admin.application.query.GetUserCardHandler
import idp.audience.admin.application.query.JournalNames
import idp.audience.admin.application.query.ListGroupMembersHandler
import idp.audience.admin.application.query.ListGroupsHandler
import idp.audience.admin.application.query.ListServiceProvidersHandler
import idp.audience.admin.application.query.ListSigningKeysHandler
import idp.audience.admin.application.query.ListUsersHandler
import idp.audience.admin.application.query.ListedUsers
import idp.audience.admin.application.query.ReadJournalHandler
import idp.audience.admin.application.query.salesContactOf
import idp.audience.admin.web.AdminAuditController
import idp.audience.admin.web.AdminDirectoryController
import idp.audience.admin.web.AdminEntitlementsController
import idp.audience.admin.web.AdminGroupsController
import idp.audience.admin.web.AdminOverviewController
import idp.audience.admin.web.AdminPolicyController
import idp.audience.admin.web.AdminProvisioningController
import idp.audience.admin.web.AdminServiceProvidersController
import idp.audience.admin.web.AdminUserImportsController
import idp.audience.admin.web.AdminUsersController
import idp.audience.admin.web.IfMatchAdvice
import idp.audit.application.AuditService
import idp.authentication.application.AuthenticationService
import idp.catalog.application.ProductAccounts
import idp.federation.application.FederationService
import idp.identity.application.AccessLinkService
import idp.identity.application.DirectoryService
import idp.identity.application.DirectoryTokenService
import idp.identity.application.GroupService
import idp.identity.application.IdentityService
import idp.identity.application.UserImportService
import idp.outbound.application.Egress
import idp.outbound.application.OutboundService
import idp.sharedkernel.bus.CommandBus
import idp.sharedkernel.bus.QueryBus
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.security.SecurityConfig
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantTransaction
import idp.sharedkernel.throttle.ThrottleConfig
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.env.Environment
import org.springframework.core.env.Profiles

@Configuration(proxyBeanMethods = false)
class AdminConfiguration {
    @Bean
    fun adminSecurityConfig(): SecurityConfig = AdminSecurityConfig

    @Bean
    fun adminThrottleConfig(): ThrottleConfig = AdminThrottleConfig

    @Bean
    fun inviteUserHandler(
        identity: IdentityService,
        groups: GroupService,
    ) = InviteUserHandler(identity, groups)

    @Bean
    fun issueActivationLinksHandler(links: AccessLinkService) = IssueActivationLinksHandler(links)

    @Bean
    fun issueResetLinkHandler(links: AccessLinkService) = IssueResetLinkHandler(links)

    @Bean
    fun changeUsernameHandler(identity: IdentityService) = ChangeUsernameHandler(identity)

    @Bean
    fun resendInvitationHandler(identity: IdentityService) = ResendInvitationHandler(identity)

    @Bean
    fun promoteToAdminHandler(identity: IdentityService) = PromoteToAdminHandler(identity)

    @Bean
    fun demoteToUserHandler(identity: IdentityService) = DemoteToUserHandler(identity)

    @Bean
    fun blockUserHandler(
        identity: IdentityService,
        authentication: AuthenticationService,
    ) = BlockUserHandler(identity, authentication)

    @Bean
    fun unblockUserHandler(identity: IdentityService) = UnblockUserHandler(identity)

    @Bean
    fun eraseUserHandler(identity: IdentityService) = EraseUserHandler(identity)

    @Bean
    fun resetMfaHandler(
        identity: IdentityService,
        authentication: AuthenticationService,
    ) = ResetMfaHandler(identity, authentication)

    @Bean
    fun removeEmailHandler(
        identity: IdentityService,
        authentication: AuthenticationService,
    ) = RemoveEmailHandler(identity, authentication)

    @Bean
    fun endUserSessionsHandler(
        identity: IdentityService,
        authentication: AuthenticationService,
    ) = EndUserSessionsHandler(identity, authentication)

    @Bean
    fun endAllSessionsHandler(authentication: AuthenticationService) = EndAllSessionsHandler(authentication)

    @Bean
    fun savePolicyHandler(authentication: AuthenticationService) = SavePolicyHandler(authentication)

    @Bean
    fun resetPolicyHandler(authentication: AuthenticationService) = ResetPolicyHandler(authentication)

    @Bean
    fun getPolicyHandler(authentication: AuthenticationService) = GetPolicyHandler(authentication)

    @Bean
    fun findUserByLoginHandler(identity: IdentityService) = FindUserByLoginHandler(identity)

    @Bean
    fun listedUsers(audit: AuditService) = ListedUsers(audit)

    @Bean
    fun listUsersHandler(
        identity: IdentityService,
        groups: GroupService,
        federation: FederationService,
        listed: ListedUsers,
    ) = ListUsersHandler(identity, groups, federation, listed)

    @Bean
    fun getUserCardHandler(
        identity: IdentityService,
        links: AccessLinkService,
        groups: GroupService,
        federation: FederationService,
        audit: AuditService,
        names: JournalNames,
    ) = GetUserCardHandler(identity, links, groups, federation, audit, names)

    @Bean
    fun listServiceProvidersHandler(federation: FederationService) = ListServiceProvidersHandler(federation)

    @Bean
    fun getServiceProviderHandler(federation: FederationService) = GetServiceProviderHandler(federation)

    @Bean
    fun registerServiceProviderHandler(federation: FederationService) = RegisterServiceProviderHandler(federation)

    @Bean
    fun changeSpSettingsHandler(federation: FederationService) = ChangeSpSettingsHandler(federation)

    @Bean
    fun removeServiceProviderHandler(federation: FederationService) = RemoveServiceProviderHandler(federation)

    @Bean
    fun getAssignedUsersHandler(
        federation: FederationService,
        identity: IdentityService,
        listed: ListedUsers,
    ) = GetAssignedUsersHandler(federation, identity, listed)

    @Bean
    fun assignUsersHandler(federation: FederationService) = AssignUsersHandler(federation)

    @Bean
    fun unassignUsersHandler(federation: FederationService) = UnassignUsersHandler(federation)

    @Bean
    fun listSigningKeysHandler(federation: FederationService) = ListSigningKeysHandler(federation)

    @Bean
    fun startKeyRotationHandler(federation: FederationService) = StartKeyRotationHandler(federation)

    @Bean
    fun completeKeyRotationHandler(federation: FederationService) = CompleteKeyRotationHandler(federation)

    @Bean
    fun listGroupsHandler(groups: GroupService) = ListGroupsHandler(groups)

    @Bean
    fun getGroupHandler(
        groups: GroupService,
        federation: FederationService,
    ) = GetGroupHandler(groups, federation)

    @Bean
    fun listGroupMembersHandler(
        groups: GroupService,
        identity: IdentityService,
        listed: ListedUsers,
    ) = ListGroupMembersHandler(groups, identity, listed)

    @Bean
    fun createGroupHandler(groups: GroupService) = CreateGroupHandler(groups)

    @Bean
    fun changeGroupHandler(groups: GroupService) = ChangeGroupHandler(groups)

    @Bean
    fun deleteGroupHandler(groups: GroupService) = DeleteGroupHandler(groups)

    @Bean
    fun addGroupMembersHandler(groups: GroupService) = AddGroupMembersHandler(groups)

    @Bean
    fun removeGroupMembersHandler(groups: GroupService) = RemoveGroupMembersHandler(groups)

    @Bean
    fun getAssignedGroupsHandler(
        federation: FederationService,
        groups: GroupService,
    ) = GetAssignedGroupsHandler(federation, groups)

    @Bean
    fun assignGroupsHandler(federation: FederationService) = AssignGroupsHandler(federation)

    @Bean
    fun unassignGroupsHandler(federation: FederationService) = UnassignGroupsHandler(federation)

    @Bean
    fun adminGroupsController(
        commands: CommandBus,
        queries: QueryBus,
    ) = AdminGroupsController(commands, queries)

    @Bean
    fun getDirectoryHandler(
        directory: DirectoryService,
        tokens: DirectoryTokenService,
    ) = GetDirectoryHandler(directory, tokens)

    @Bean
    fun createDirectoryTokenHandler(tokens: DirectoryTokenService) = CreateDirectoryTokenHandler(tokens)

    @Bean
    fun revokeDirectoryTokenHandler(tokens: DirectoryTokenService) = RevokeDirectoryTokenHandler(tokens)

    @Bean
    fun disconnectDirectoryHandler(directory: DirectoryService) = DisconnectDirectoryHandler(directory)

    @Bean
    fun adminDirectoryController(
        commands: CommandBus,
        queries: QueryBus,
    ) = AdminDirectoryController(commands, queries)

    @Bean
    fun userImportService(
        transaction: TenantTransaction,
        keys: KeyHierarchy,
        audit: AuditService,
        identity: IdentityService,
        groups: GroupService,
    ) = UserImportService(transaction, keys, audit, OutboxPublisher(), identity, groups)

    @Bean
    fun getLatestUserImportHandler(imports: UserImportService) = GetLatestUserImportHandler(imports)

    @Bean
    fun uploadUserImportHandler(imports: UserImportService) = UploadUserImportHandler(imports)

    @Bean
    fun startUserImportHandler(imports: UserImportService) = StartUserImportHandler(imports)

    @Bean
    fun cancelUserImportHandler(imports: UserImportService) = CancelUserImportHandler(imports)

    @Bean
    fun adminUserImportsController(
        commands: CommandBus,
        queries: QueryBus,
    ) = AdminUserImportsController(commands, queries)

    /** Only stores connections and announces them: `worker` alone calls a service, so the way out of the network is not named here. */
    @Bean
    fun outboundService(
        transaction: TenantTransaction,
        keys: KeyHierarchy,
        audit: AuditService,
        federation: FederationService,
        environment: Environment,
        @Value("\${idp.egress.allow-local}") allowLocal: Boolean,
    ): OutboundService {
        val egress = Egress(proxy = null, allowLocal, deployed = environment.acceptsProfiles(Profiles.of("prod | staging")))
        return OutboundService(transaction, keys, audit, OutboxPublisher(), federation, egress)
    }

    @Bean
    fun getProvisioningHandler(
        outbound: OutboundService,
        federation: FederationService,
        identity: IdentityService,
        products: ProductAccounts,
    ) = GetProvisioningHandler(outbound, federation, identity, products)

    @Bean
    fun productAccounts(platform: PlatformTransaction) = ProductAccounts(platform)

    @Bean
    fun activateProvisioningHandler(
        outbound: OutboundService,
        federation: FederationService,
        products: ProductAccounts,
    ) = ActivateProvisioningHandler(outbound, federation, products)

    @Bean
    fun checkProvisioningHandler(outbound: OutboundService) = CheckProvisioningHandler(outbound)

    @Bean
    fun connectProvisioningHandler(outbound: OutboundService) = ConnectProvisioningHandler(outbound)

    @Bean
    fun pauseProvisioningHandler(outbound: OutboundService) = PauseProvisioningHandler(outbound)

    @Bean
    fun removeProvisioningHandler(outbound: OutboundService) = RemoveProvisioningHandler(outbound)

    @Bean
    fun syncProvisioningHandler(outbound: OutboundService) = SyncProvisioningHandler(outbound)

    @Bean
    fun adminProvisioningController(
        commands: CommandBus,
        queries: QueryBus,
    ) = AdminProvisioningController(commands, queries)

    @Bean
    fun journalNames(
        identity: IdentityService,
        groups: GroupService,
        federation: FederationService,
        tokens: DirectoryTokenService,
    ) = JournalNames(identity, groups, federation, tokens)

    @Bean
    fun readJournalHandler(
        audit: AuditService,
        listed: ListedUsers,
        names: JournalNames,
    ) = ReadJournalHandler(audit, listed, names)

    @Bean
    fun getEntitlementsHandler(
        identity: IdentityService,
        @Value("\${idp.sales-contact}") salesContact: String,
    ) = GetEntitlementsHandler(identity, salesContactOf(salesContact))

    @Bean
    fun getOverviewHandler(
        identity: IdentityService,
        groups: GroupService,
        federation: FederationService,
        outbound: OutboundService,
        tokens: DirectoryTokenService,
        audit: AuditService,
        names: JournalNames,
    ) = GetOverviewHandler(identity, groups, federation, outbound, tokens, audit, names)

    @Bean
    fun adminOverviewController(queries: QueryBus) = AdminOverviewController(queries)

    @Bean
    fun adminAuditController(queries: QueryBus) = AdminAuditController(queries)

    @Bean
    fun adminEntitlementsController(queries: QueryBus) = AdminEntitlementsController(queries)

    @Bean
    fun adminServiceProvidersController(
        commands: CommandBus,
        queries: QueryBus,
    ) = AdminServiceProvidersController(commands, queries)

    @Bean
    fun adminUsersController(
        commands: CommandBus,
        queries: QueryBus,
    ) = AdminUsersController(commands, queries)

    @Bean
    fun adminPolicyController(
        commands: CommandBus,
        queries: QueryBus,
    ) = AdminPolicyController(commands, queries)

    @Bean
    fun ifMatchAdvice() = IfMatchAdvice()
}

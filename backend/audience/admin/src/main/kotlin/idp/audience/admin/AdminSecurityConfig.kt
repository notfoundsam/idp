package idp.audience.admin

import idp.audience.admin.application.command.ActivateProvisioning
import idp.audience.admin.application.command.AddGroupMembers
import idp.audience.admin.application.command.AssignGroups
import idp.audience.admin.application.command.AssignUsers
import idp.audience.admin.application.command.BlockUser
import idp.audience.admin.application.command.CancelUserImport
import idp.audience.admin.application.command.ChangeGroup
import idp.audience.admin.application.command.ChangeSpSettings
import idp.audience.admin.application.command.ChangeUsername
import idp.audience.admin.application.command.CheckProvisioning
import idp.audience.admin.application.command.CompleteKeyRotation
import idp.audience.admin.application.command.ConnectProvisioning
import idp.audience.admin.application.command.CreateDirectoryToken
import idp.audience.admin.application.command.CreateGroup
import idp.audience.admin.application.command.DeleteGroup
import idp.audience.admin.application.command.DemoteToUser
import idp.audience.admin.application.command.DisconnectDirectory
import idp.audience.admin.application.command.EndAllSessions
import idp.audience.admin.application.command.EndUserSessions
import idp.audience.admin.application.command.EraseUser
import idp.audience.admin.application.command.InviteUser
import idp.audience.admin.application.command.IssueActivationLinks
import idp.audience.admin.application.command.IssueResetLink
import idp.audience.admin.application.command.PauseProvisioning
import idp.audience.admin.application.command.PromoteToAdmin
import idp.audience.admin.application.command.RegisterServiceProvider
import idp.audience.admin.application.command.RemoveEmail
import idp.audience.admin.application.command.RemoveGroupMembers
import idp.audience.admin.application.command.RemoveProvisioning
import idp.audience.admin.application.command.RemoveServiceProvider
import idp.audience.admin.application.command.ResendInvitation
import idp.audience.admin.application.command.ResetMfa
import idp.audience.admin.application.command.ResetPolicy
import idp.audience.admin.application.command.RevokeDirectoryToken
import idp.audience.admin.application.command.SavePolicy
import idp.audience.admin.application.command.StartKeyRotation
import idp.audience.admin.application.command.StartUserImport
import idp.audience.admin.application.command.SyncProvisioning
import idp.audience.admin.application.command.UnassignGroups
import idp.audience.admin.application.command.UnassignUsers
import idp.audience.admin.application.command.UnblockUser
import idp.audience.admin.application.command.UploadUserImport
import idp.audience.admin.application.query.FindUserByLogin
import idp.audience.admin.application.query.GetAssignedGroups
import idp.audience.admin.application.query.GetAssignedUsers
import idp.audience.admin.application.query.GetDirectory
import idp.audience.admin.application.query.GetEntitlements
import idp.audience.admin.application.query.GetGroup
import idp.audience.admin.application.query.GetLatestUserImport
import idp.audience.admin.application.query.GetOverview
import idp.audience.admin.application.query.GetPolicy
import idp.audience.admin.application.query.GetProvisioning
import idp.audience.admin.application.query.GetServiceProvider
import idp.audience.admin.application.query.GetUserCard
import idp.audience.admin.application.query.ListGroupMembers
import idp.audience.admin.application.query.ListGroups
import idp.audience.admin.application.query.ListServiceProviders
import idp.audience.admin.application.query.ListSigningKeys
import idp.audience.admin.application.query.ListUsers
import idp.audience.admin.application.query.ReadJournal
import idp.sharedkernel.bus.Message
import idp.sharedkernel.security.Permission
import idp.sharedkernel.security.Role
import idp.sharedkernel.security.SecurityConfig
import idp.sharedkernel.security.UserRole
import kotlin.reflect.KClass

private val MANAGE_USERS = Permission("admin.users")
private val MANAGE_POLICY = Permission("admin.policy")
private val MANAGE_SERVICE_PROVIDERS = Permission("admin.service_providers")
private val MANAGE_SIGNING_KEYS = Permission("admin.signing_keys")
private val MANAGE_GROUPS = Permission("admin.groups")
private val MANAGE_DIRECTORY = Permission("admin.directory")
private val READ_AUDIT = Permission("admin.audit")
private val READ_ENTITLEMENTS = Permission("admin.entitlements")
private val READ_OVERVIEW = Permission("admin.overview")

/**
 * Only an admin of the tenant of the request. A session belongs to the tenant whose schema holds it, so an admin of another tenant has
 * no session here, and a user of another tenant reads as missing.
 */
object AdminSecurityConfig : SecurityConfig {
    override val permissions: Map<KClass<out Message<*>>, Permission?> =
        mapOf(
            FindUserByLogin::class to MANAGE_USERS,
            GetUserCard::class to MANAGE_USERS,
            ListUsers::class to MANAGE_USERS,
            InviteUser::class to MANAGE_USERS,
            ResendInvitation::class to MANAGE_USERS,
            IssueActivationLinks::class to MANAGE_USERS,
            IssueResetLink::class to MANAGE_USERS,
            ChangeUsername::class to MANAGE_USERS,
            PromoteToAdmin::class to MANAGE_USERS,
            DemoteToUser::class to MANAGE_USERS,
            BlockUser::class to MANAGE_USERS,
            UnblockUser::class to MANAGE_USERS,
            EraseUser::class to MANAGE_USERS,
            ResetMfa::class to MANAGE_USERS,
            RemoveEmail::class to MANAGE_USERS,
            EndUserSessions::class to MANAGE_USERS,
            EndAllSessions::class to MANAGE_USERS,
            GetPolicy::class to MANAGE_POLICY,
            SavePolicy::class to MANAGE_POLICY,
            ResetPolicy::class to MANAGE_POLICY,
            ListServiceProviders::class to MANAGE_SERVICE_PROVIDERS,
            GetServiceProvider::class to MANAGE_SERVICE_PROVIDERS,
            RegisterServiceProvider::class to MANAGE_SERVICE_PROVIDERS,
            ChangeSpSettings::class to MANAGE_SERVICE_PROVIDERS,
            RemoveServiceProvider::class to MANAGE_SERVICE_PROVIDERS,
            GetAssignedUsers::class to MANAGE_SERVICE_PROVIDERS,
            AssignUsers::class to MANAGE_SERVICE_PROVIDERS,
            UnassignUsers::class to MANAGE_SERVICE_PROVIDERS,
            GetProvisioning::class to MANAGE_SERVICE_PROVIDERS,
            ActivateProvisioning::class to MANAGE_SERVICE_PROVIDERS,
            CheckProvisioning::class to MANAGE_SERVICE_PROVIDERS,
            ConnectProvisioning::class to MANAGE_SERVICE_PROVIDERS,
            PauseProvisioning::class to MANAGE_SERVICE_PROVIDERS,
            RemoveProvisioning::class to MANAGE_SERVICE_PROVIDERS,
            SyncProvisioning::class to MANAGE_SERVICE_PROVIDERS,
            ListSigningKeys::class to MANAGE_SIGNING_KEYS,
            StartKeyRotation::class to MANAGE_SIGNING_KEYS,
            CompleteKeyRotation::class to MANAGE_SIGNING_KEYS,
            ListGroups::class to MANAGE_GROUPS,
            GetGroup::class to MANAGE_GROUPS,
            ListGroupMembers::class to MANAGE_GROUPS,
            CreateGroup::class to MANAGE_GROUPS,
            ChangeGroup::class to MANAGE_GROUPS,
            DeleteGroup::class to MANAGE_GROUPS,
            AddGroupMembers::class to MANAGE_GROUPS,
            RemoveGroupMembers::class to MANAGE_GROUPS,
            GetAssignedGroups::class to MANAGE_GROUPS,
            AssignGroups::class to MANAGE_GROUPS,
            UnassignGroups::class to MANAGE_GROUPS,
            GetDirectory::class to MANAGE_DIRECTORY,
            CreateDirectoryToken::class to MANAGE_DIRECTORY,
            RevokeDirectoryToken::class to MANAGE_DIRECTORY,
            DisconnectDirectory::class to MANAGE_DIRECTORY,
            GetLatestUserImport::class to MANAGE_DIRECTORY,
            UploadUserImport::class to MANAGE_DIRECTORY,
            StartUserImport::class to MANAGE_DIRECTORY,
            CancelUserImport::class to MANAGE_DIRECTORY,
            ReadJournal::class to READ_AUDIT,
            GetEntitlements::class to READ_ENTITLEMENTS,
            GetOverview::class to READ_OVERVIEW,
        )

    override val roles: Map<Role, Set<Permission>> =
        mapOf(
            UserRole.TENANT_ADMIN.role to
                setOf(
                    MANAGE_USERS,
                    MANAGE_POLICY,
                    MANAGE_SERVICE_PROVIDERS,
                    MANAGE_SIGNING_KEYS,
                    MANAGE_GROUPS,
                    MANAGE_DIRECTORY,
                    READ_AUDIT,
                    READ_ENTITLEMENTS,
                    READ_OVERVIEW,
                ),
        )
}

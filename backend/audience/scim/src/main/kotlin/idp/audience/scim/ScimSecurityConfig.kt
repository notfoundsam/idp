package idp.audience.scim

import idp.audience.scim.application.command.ChangeScimGroup
import idp.audience.scim.application.command.ChangeScimUser
import idp.audience.scim.application.command.CreateScimGroup
import idp.audience.scim.application.command.CreateScimUser
import idp.audience.scim.application.command.DeleteScimGroup
import idp.audience.scim.application.command.DeleteScimUser
import idp.audience.scim.application.query.FindScimGroups
import idp.audience.scim.application.query.FindScimUsers
import idp.audience.scim.application.query.GetScimGroup
import idp.audience.scim.application.query.GetScimUser
import idp.sharedkernel.bus.Message
import idp.sharedkernel.security.Permission
import idp.sharedkernel.security.Role
import idp.sharedkernel.security.SecurityConfig
import kotlin.reflect.KClass

private val PROVISION = Permission("scim.provision")

/** The directory of the customer, in the tenant whose token it holds. It is no admin: it decides no role and nothing about services. */
object ScimSecurityConfig : SecurityConfig {
    /** Given only to a caller whose token was checked, never to a session. */
    val DIRECTORY = Role("DIRECTORY")

    override val permissions: Map<KClass<out Message<*>>, Permission?> =
        mapOf(
            CreateScimUser::class to PROVISION,
            ChangeScimUser::class to PROVISION,
            DeleteScimUser::class to PROVISION,
            CreateScimGroup::class to PROVISION,
            ChangeScimGroup::class to PROVISION,
            DeleteScimGroup::class to PROVISION,
            GetScimUser::class to PROVISION,
            FindScimUsers::class to PROVISION,
            GetScimGroup::class to PROVISION,
            FindScimGroups::class to PROVISION,
        )

    override val roles: Map<Role, Set<Permission>> = mapOf(DIRECTORY to setOf(PROVISION))
}

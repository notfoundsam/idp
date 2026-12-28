package idp.audience.product

import idp.audience.product.application.command.EnsureProductUser
import idp.audience.product.application.command.RemoveProductUser
import idp.audience.product.application.query.GetSigningKeys
import idp.sharedkernel.bus.Message
import idp.sharedkernel.security.Permission
import idp.sharedkernel.security.Role
import idp.sharedkernel.security.SecurityConfig
import kotlin.reflect.KClass

private val OWN_USERS = Permission("product.users")

/**
 * The backend of one of our products, in the tenant its token names. No message names a product: each handler takes the one that proved
 * itself.
 */
object ProductSecurityConfig : SecurityConfig {
    /** Given only to a caller whose token was checked, never to a session. */
    val PRODUCT = Role("PRODUCT")

    override val permissions: Map<KClass<out Message<*>>, Permission?> =
        mapOf(
            EnsureProductUser::class to OWN_USERS,
            RemoveProductUser::class to OWN_USERS,
            GetSigningKeys::class to null,
        )

    override val roles: Map<Role, Set<Permission>> = mapOf(PRODUCT to setOf(OWN_USERS))
}

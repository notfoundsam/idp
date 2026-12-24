package idp.sharedkernel.throttle

import idp.sharedkernel.audit.Actor
import idp.sharedkernel.security.Principal
import idp.sharedkernel.security.SecurityContext
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.web.ClientIp
import idp.sharedkernel.web.DeviceContext
import java.util.Base64
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

private const val HMAC = "HmacSHA256"
private const val WHOLE_TENANT = "*"
private const val DEVICE = "DEVICE"
private val PER_ADDRESS = setOf(ThrottleDimension.IP, ThrottleDimension.DEVICE_OR_IP)

/**
 * The secret is shared by all instances, because they count in one bucket per address. A known device is keyed by the HMAC of its
 * token hash, so neither the token nor its hash appears in a key.
 */
class ThrottleKeys(
    private val secret: ByteArray,
) {
    fun key(
        scope: String,
        dimension: ThrottleDimension?,
    ): String {
        val tenant = TenantContext.current().tenantId
        val principal = SecurityContext.currentOrNull()
        val device = if (dimension == ThrottleDimension.DEVICE_OR_IP) DeviceContext.current() else null
        return when {
            dimension == ThrottleDimension.TENANT -> key(tenant, ThrottleDimension.TENANT.name, scope, WHOLE_TENANT)
            device != null && device.knownToTenant -> key(tenant, DEVICE, scope, device(tenant, checkNotNull(device.tokenHash)))
            dimension !in PER_ADDRESS && principal != null -> key(tenant, ThrottleDimension.USER.name, scope, subject(principal))
            else -> key(tenant, ThrottleDimension.IP.name, scope, address(tenant))
        }
    }

    private fun key(
        tenant: UUID,
        dimension: String,
        scope: String,
        subject: String,
    ) = "throttle:$tenant:$dimension:$scope:$subject"

    private fun subject(principal: Principal): String =
        when (val actor = principal.actor) {
            is Actor.User -> actor.id.toString()
            is Actor.Operator -> actor.name
            Actor.System, Actor.Anonymous -> error("A principal is somebody who proved who they are")
        }

    private fun address(tenant: UUID): String {
        val address = checkNotNull(ClientIp.currentOrNull()) { "No client address in the current scope" }.address
        return mac("$tenant/$address".toByteArray())
    }

    private fun device(
        tenant: UUID,
        tokenHash: ByteArray,
    ): String = mac("$tenant/device/".toByteArray() + tokenHash)

    private fun mac(input: ByteArray): String {
        val mac = Mac.getInstance(HMAC).apply { init(SecretKeySpec(secret, HMAC)) }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(input))
    }
}

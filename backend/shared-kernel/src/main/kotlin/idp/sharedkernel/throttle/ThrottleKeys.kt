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
private val PER_ADDRESS = setOf(ThrottleDimension.IP, ThrottleDimension.DEVICE_OR_IP)

/** What a key counts. Its name is a segment of the key, so a rename starts every bucket anew. */
private enum class KeyKind {
    TENANT,
    USER,
    IP,
    DEVICE,
}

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
            dimension == ThrottleDimension.TENANT -> key(tenant, KeyKind.TENANT, scope, WHOLE_TENANT)
            device != null && device.knownToTenant -> key(tenant, KeyKind.DEVICE, scope, device(tenant, checkNotNull(device.tokenHash)))
            dimension !in PER_ADDRESS && principal != null -> key(tenant, KeyKind.USER, scope, subject(principal))
            else -> key(tenant, KeyKind.IP, scope, address(tenant))
        }
    }

    private fun key(
        tenant: UUID,
        kind: KeyKind,
        scope: String,
        subject: String,
    ) = "throttle:$tenant:${kind.name}:$scope:$subject"

    private fun subject(principal: Principal): String =
        when (val actor = principal.actor) {
            is Actor.User -> actor.id.toString()
            is Actor.Operator -> actor.name
            is Actor.Product -> actor.id.toString()
            is Actor.Directory -> actor.tokenId.toString()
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

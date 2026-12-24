package idp.authentication.application

import idp.authentication.domain.DeviceToken
import idp.authentication.domain.TrustedDevice

private val ATTRIBUTES = "Max-Age=${TrustedDevice.LIFETIME.seconds}; Path=/; Secure; HttpOnly; SameSite=Strict"

/** Marks the browser as a device of its users in this tenant. It lives as long as the trust, which every full login renews. */
object DeviceCookie {
    const val NAME = "__Host-device"

    fun issue(token: String): String = "$NAME=$token; $ATTRIBUTES"

    /** Null for a value we never issued, which then marks no device. */
    fun hash(value: String): ByteArray? = DeviceToken.parse(value)?.hash()
}

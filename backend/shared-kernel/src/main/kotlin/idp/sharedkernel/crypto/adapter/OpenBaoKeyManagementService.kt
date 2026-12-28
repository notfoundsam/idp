package idp.sharedkernel.crypto.adapter

import idp.sharedkernel.crypto.KeyManagementService
import idp.sharedkernel.crypto.KeyNotFoundException
import idp.sharedkernel.crypto.requireKeyAlias
import java.net.URI
import java.util.Base64

/** Old versions keep decrypting, so a rotation needs no rewrap. */
private const val ROTATION = "8760h"

class OpenBaoKeyManagementService(
    address: URI,
    token: String,
) : KeyManagementService {
    private val transit = OpenBaoTransit(address, token)

    override fun createKey(alias: String): String {
        val name = requireKeyAlias(alias)
        transit.call("POST", "keys/$name", TRANSIT_PREFIX + name, mapOf("type" to "aes256-gcm96", "auto_rotate_period" to ROTATION))
        return TRANSIT_PREFIX + name
    }

    override fun wrap(
        kekUri: String,
        plaintext: ByteArray,
    ): ByteArray {
        val name = transitName(kekUri)
        // transit/encrypt creates a missing key, so the material would end up under a key no tenant owns.
        transit.call("GET", "keys/$name", kekUri)
        val encoded = Base64.getEncoder().encodeToString(plaintext)
        val reply = transit.call("POST", "encrypt/$name", kekUri, mapOf("plaintext" to encoded))
        return reply.at("/data/ciphertext").asString().toByteArray()
    }

    override fun unwrap(
        kekUri: String,
        wrapped: ByteArray,
    ): ByteArray {
        val reply = transit.call("POST", "decrypt/${transitName(kekUri)}", kekUri, mapOf("ciphertext" to String(wrapped)))
        return Base64.getDecoder().decode(reply.at("/data/plaintext").asString())
    }

    override fun destroy(kekUri: String) {
        val name = transitName(kekUri)
        try {
            transit.call("POST", "keys/$name/config", kekUri, mapOf("deletion_allowed" to true))
            transit.call("DELETE", "keys/$name", kekUri)
        } catch (_: KeyNotFoundException) {
            return
        }
    }
}

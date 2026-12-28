package idp.sharedkernel.crypto.adapter

import idp.sharedkernel.crypto.P256PublicKey
import idp.sharedkernel.crypto.PlatformSigner
import idp.sharedkernel.crypto.UnsuitableKeyException
import java.net.URI
import java.util.Base64

/** The only version used, so the URI names one key for good, as in AWS KMS. A rotation makes another key. */
private const val VERSION = 1
private const val PEM_HEADER = "-----BEGIN PUBLIC KEY-----"
private const val PEM_FOOTER = "-----END PUBLIC KEY-----"

class OpenBaoPlatformSigner(
    address: URI,
    token: String,
) : PlatformSigner {
    private val transit = OpenBaoTransit(address, token)

    override fun sign(
        keyUri: String,
        message: ByteArray,
    ): ByteArray {
        val body =
            mapOf(
                "input" to Base64.getEncoder().encodeToString(message),
                "key_version" to VERSION,
                "marshaling_algorithm" to "jws",
            )
        val reply = transit.call("POST", "sign/${transitName(keyUri)}/sha2-256", keyUri, body)
        return Base64.getUrlDecoder().decode(reply.at("/data/signature").asString().substringAfterLast(':'))
    }

    override fun publicKey(keyUri: String): P256PublicKey {
        val reply = transit.call("GET", "keys/${transitName(keyUri)}", keyUri)
        val pem = reply.at("/data/keys/$VERSION/public_key").asString("").trim()
        if (!pem.startsWith(PEM_HEADER) || !pem.endsWith(PEM_FOOTER)) throw UnsuitableKeyException(keyUri)
        val spki = Base64.getMimeDecoder().decode(pem.removePrefix(PEM_HEADER).removeSuffix(PEM_FOOTER))
        return P256PublicKey.ofOrNull(spki) ?: throw UnsuitableKeyException(keyUri)
    }
}

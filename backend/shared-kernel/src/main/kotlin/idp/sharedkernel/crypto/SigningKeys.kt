package idp.sharedkernel.crypto

import tools.jackson.databind.json.JsonMapper
import java.util.concurrent.ConcurrentHashMap

/**
 * The keys the IdP proves itself to our products with. The first signs and all are published, so a rotation adds one at the end, waits
 * until the products read it, and then moves it to the front.
 */
class SigningKeys(
    private val uris: List<String>,
    private val signer: PlatformSigner,
) {
    private val json = JsonMapper.builder().build()

    /** A URI names one key for good, so each is asked for once. */
    private val known = ConcurrentHashMap<String, P256PublicKey>()

    init {
        require(uris.isNotEmpty() && uris.none { it.isBlank() }) { "The IdP needs at least one signing key" }
        require(uris.size == uris.toSet().size) { "A signing key is listed twice" }
    }

    fun published(): List<P256PublicKey> = uris.map(::publicKey)

    /** A JWT with exactly [claims], signed with `ES256`. */
    fun token(claims: Map<String, Any>): String {
        val uri = uris.first()
        val header = mapOf("alg" to "ES256", "typ" to "JWT", "kid" to publicKey(uri).kid)
        val content = "${part(header)}.${part(claims)}"
        return "$content.${base64Url(signer.sign(uri, content.toByteArray()))}"
    }

    private fun part(values: Map<String, Any>): String = base64Url(json.writeValueAsBytes(values))

    private fun publicKey(uri: String): P256PublicKey = known[uri] ?: signer.publicKey(uri).also { known[uri] = it }
}

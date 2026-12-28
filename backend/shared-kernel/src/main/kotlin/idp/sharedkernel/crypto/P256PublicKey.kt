package idp.sharedkernel.crypto

import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

private const val COORDINATE_BYTES = 32

private val P256: ECParameterSpec =
    AlgorithmParameters
        .getInstance("EC")
        .apply { init(ECGenParameterSpec("secp256r1")) }
        .getParameterSpec(ECParameterSpec::class.java)

/** What `ES256` verifies with, under the names of a JWK. [kid] is the thumbprint of RFC 7638, so everybody names a key alike. */
class P256PublicKey private constructor(
    key: ECPublicKey,
) {
    val spki: ByteArray = key.encoded
    val x: String = coordinate(key.w.affineX)
    val y: String = coordinate(key.w.affineY)
    val kid: String =
        base64Url(MessageDigest.getInstance("SHA-256").digest("""{"crv":"P-256","kty":"EC","x":"$x","y":"$y"}""".toByteArray()))

    companion object {
        /** Null for anything but the `SubjectPublicKeyInfo` of a key on this curve. */
        fun ofOrNull(spki: ByteArray): P256PublicKey? {
            val key =
                try {
                    KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spki)) as ECPublicKey
                } catch (_: GeneralSecurityException) {
                    return null
                }
            val curve = key.params
            val same = curve.curve == P256.curve && curve.generator == P256.generator && curve.order == P256.order
            return if (same) P256PublicKey(key) else null
        }

        private fun coordinate(value: BigInteger): String = base64Url(value.toFixedBytes(COORDINATE_BYTES))
    }
}

internal fun base64Url(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

/** Exactly [size] bytes: `BigInteger` drops leading zeros and adds one for the sign. */
internal fun BigInteger.toFixedBytes(size: Int): ByteArray {
    val bytes = toByteArray()
    val significant = bytes.dropWhile { it == 0.toByte() }
    require(signum() >= 0 && significant.size <= size) { "The number does not fit into $size bytes" }
    return ByteArray(size - significant.size) + significant
}

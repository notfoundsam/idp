package idp.catalog.domain

import idp.catalog.application.InvalidProduct
import idp.catalog.application.ProductSettings
import java.security.AlgorithmParameters
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.time.Instant
import java.util.Base64
import java.util.UUID

private const val MAX_ENTITY_ID_LENGTH = 1024
private const val COORDINATE_BYTES = 32
private const val PEM_HEADER = "-----BEGIN PUBLIC KEY-----"
private const val PEM_FOOTER = "-----END PUBLIC KEY-----"

/** Two, so a new key joins before the old one goes. */
internal const val MAX_KEYS = 2

private val P256: ECParameterSpec =
    AlgorithmParameters
        .getInstance("EC")
        .apply { init(ECGenParameterSpec("secp256r1")) }
        .getParameterSpec(ECParameterSpec::class.java)

/** A public key the backend of a product signs its tokens with. [kid] is the thumbprint of RFC 7638, so both sides name it alike. */
internal class ProductKey private constructor(
    val kid: String,
    val spki: ByteArray,
) {
    companion object {
        /** From what `openssl pkey -pubout` or `GetPublicKey` of KMS gives, as PEM. */
        fun ofPem(pem: String): ProductKey {
            val body = pem.trim()
            if (!body.startsWith(PEM_HEADER) || !body.endsWith(PEM_FOOTER)) throw notValid()
            val der =
                try {
                    Base64.getMimeDecoder().decode(body.removePrefix(PEM_HEADER).removeSuffix(PEM_FOOTER))
                } catch (_: IllegalArgumentException) {
                    throw notValid()
                }
            return of(der)
        }

        fun of(spki: ByteArray): ProductKey {
            val key =
                try {
                    KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spki)) as ECPublicKey
                } catch (_: GeneralSecurityException) {
                    throw notValid()
                }
            val curve = key.params
            if (curve.curve != P256.curve || curve.generator != P256.generator || curve.order != P256.order) throw notValid()
            return ProductKey(thumbprint(key), key.encoded)
        }

        private fun notValid() = InvalidProduct("A product signs with an ECDSA P-256 key, given as a PEM public key")

        private fun thumbprint(key: ECPublicKey): String {
            val x = coordinate(key.w.affineX.toByteArray())
            val y = coordinate(key.w.affineY.toByteArray())
            val jwk = """{"crv":"P-256","kty":"EC","x":"$x","y":"$y"}"""
            return base64Url(MessageDigest.getInstance("SHA-256").digest(jwk.toByteArray()))
        }

        /** Exactly 32 bytes: `BigInteger` drops leading zeros and adds one for the sign. */
        private fun coordinate(value: ByteArray): String =
            base64Url(
                ByteArray(COORDINATE_BYTES).also { out ->
                    value.takeLast(COORDINATE_BYTES).reversed().forEachIndexed { i, b ->
                        out[
                            COORDINATE_BYTES -
                                1 -
                                i,
                        ] =
                            b
                    }
                },
            )

        private fun base64Url(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }
}

/**
 * One of our products, registered once for every tenant. The entity ID never changes: a tenant's Service Provider is found by it, so
 * another one is another product. [version] counts changes of [settings] alone, so stopping a product or revoking a key leaves a
 * waiting correction standing.
 */
internal class Product(
    val id: UUID,
    val entityId: String,
    val settings: ProductSettings,
    val keys: List<StoredKey>,
    val suspendedAt: Instant?,
    val version: Long,
    val createdAt: Instant,
)

internal class StoredKey(
    val kid: String,
    val spki: ByteArray,
    val addedAt: Instant,
)

internal fun checkedEntityId(raw: String): String {
    if (raw.isEmpty() || raw.length > MAX_ENTITY_ID_LENGTH || raw.any { it.isWhitespace() || it.isISOControl() }) {
        throw InvalidProduct("An entity ID has 1 to $MAX_ENTITY_ID_LENGTH characters and no spaces")
    }
    return raw
}

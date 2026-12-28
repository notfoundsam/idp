package idp.catalog.domain

import idp.catalog.application.InvalidProduct
import idp.catalog.application.ProductSettings
import idp.sharedkernel.crypto.P256PublicKey
import java.time.Instant
import java.util.Base64
import java.util.UUID

private const val MAX_ENTITY_ID_LENGTH = 1024
private const val PEM_HEADER = "-----BEGIN PUBLIC KEY-----"
private const val PEM_FOOTER = "-----END PUBLIC KEY-----"

/** Two, so a new key joins before the old one goes. */
internal const val MAX_KEYS = 2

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

        fun of(spki: ByteArray): ProductKey = P256PublicKey.ofOrNull(spki)?.let { ProductKey(it.kid, it.spki) } ?: throw notValid()

        private fun notValid() = InvalidProduct("A product signs with an ECDSA P-256 key, given as a PEM public key")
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

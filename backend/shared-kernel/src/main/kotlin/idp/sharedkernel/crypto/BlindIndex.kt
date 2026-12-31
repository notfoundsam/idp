package idp.sharedkernel.crypto

import java.text.Normalizer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

private const val HMAC = "HmacSHA256"

class BlindIndex internal constructor(
    private val key: ByteArray,
) {
    /** Compatibility forms fold too, so a look-alike spelling of an address cannot register as a second user. */
    fun email(value: String): ByteArray = hmac(folded(value).toByteArray())

    /** Folds as [email] does. Its prefix holds a character no address has, so the two never collide. */
    fun username(value: String): ByteArray = hmac("username\u0000${folded(value)}".toByteArray())

    /** The ID a directory knows a user by, case and all. Its prefix holds a character no address has, so the two never collide. */
    fun externalId(value: String): ByteArray = hmac("external id\u0000$value".toByteArray())

    private fun folded(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFKC).trim().lowercase()

    private fun hmac(value: ByteArray): ByteArray = Mac.getInstance(HMAC).apply { init(SecretKeySpec(key, HMAC)) }.doFinal(value)
}

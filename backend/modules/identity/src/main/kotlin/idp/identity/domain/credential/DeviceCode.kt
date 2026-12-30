package idp.identity.domain.credential

import java.security.MessageDigest
import java.security.SecureRandom

/** Base32 has no 0, 1, 8 or 9, which read like letters. */
private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
private const val LENGTH = 10
private const val GROUP_LENGTH = 5
private const val SEPARATOR = "-"

/** Typed on a new device next to the login, so 50 random bits are enough for the minutes it lives. */
internal class DeviceCode(
    val value: String,
) {
    fun hash(): ByteArray = MessageDigest.getInstance("SHA-256").digest(normalized().toByteArray())

    private fun normalized(): String = value.replace(SEPARATOR, "").filterNot(Char::isWhitespace).uppercase()

    override fun toString(): String = "DeviceCode(***)"

    companion object {
        fun generate(random: SecureRandom): DeviceCode {
            val symbols = String(CharArray(LENGTH) { ALPHABET[random.nextInt(ALPHABET.length)] })
            return DeviceCode(symbols.chunked(GROUP_LENGTH).joinToString(SEPARATOR))
        }
    }
}

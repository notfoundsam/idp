package idp.federation.adapters.saml

import java.security.SecureRandom

private const val LENGTH = 8
private const val GROUP = 4

/** Without the letters and digits that a person who reads it aloud or types it mixes up. */
private const val ALPHABET = "23456789ABCDEFGHJKMNPQRSTVWXYZ"

/** Names one login that ended without a Response, on the page of the user and in our records, such as `K7QM-3XRD`. It opens nothing. */
internal object LoginReference {
    private val random = SecureRandom()

    fun next(): String =
        CharArray(LENGTH) { ALPHABET[random.nextInt(ALPHABET.length)] }
            .concatToString()
            .chunked(GROUP)
            .joinToString("-")
}

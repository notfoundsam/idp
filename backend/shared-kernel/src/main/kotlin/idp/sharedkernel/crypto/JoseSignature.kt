package idp.sharedkernel.crypto

import java.math.BigInteger

private const val SEQUENCE = 0x30
private const val INTEGER = 0x02
private const val NUMBER_BYTES = 32

/** Two numbers of 33 bytes with their headers and that of the sequence. Every length fits into one byte then. */
private const val MAX_DER_BYTES = 72

/** `r` and `s` side by side, as RFC 7518 wants an `ES256` signature, from the DER that KMS answers. */
internal fun joseSignature(der: ByteArray): ByteArray {
    var at = 0

    fun next(): Int = der.getOrNull(at++)?.toInt()?.and(0xFF) ?: throw IllegalArgumentException("The signature ends early")

    fun number(): ByteArray {
        require(next() == INTEGER) { "Not an ECDSA signature" }
        val size = next()
        require(size > 0 && at + size <= der.size) { "Not an ECDSA signature" }
        return BigInteger(der.copyOfRange(at, at + size)).toFixedBytes(NUMBER_BYTES).also { at += size }
    }
    require(der.size <= MAX_DER_BYTES && next() == SEQUENCE && next() == der.size - 2) { "Not an ECDSA signature" }
    val signature = number() + number()
    require(at == der.size) { "Not an ECDSA signature" }
    return signature
}

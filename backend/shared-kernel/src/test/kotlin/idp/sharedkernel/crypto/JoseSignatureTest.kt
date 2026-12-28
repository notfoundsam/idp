package idp.sharedkernel.crypto

import com.nimbusds.jose.crypto.impl.ECDSA
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.Signature

private val pair = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()

private fun der(message: String): ByteArray =
    Signature.getInstance("SHA256withECDSA").run {
        initSign(pair.private)
        update(message.toByteArray())
        sign()
    }

private fun der(
    r: BigInteger,
    s: BigInteger,
): ByteArray {
    val numbers = listOf(r, s).map(BigInteger::toByteArray).flatMap { listOf<Byte>(0x02, it.size.toByte()) + it.toList() }
    return byteArrayOf(0x30, numbers.size.toByte()) + numbers.toByteArray()
}

class JoseSignatureTest :
    FunSpec({
        test("every signature is what another library makes of it") {
            repeat(1000) { i ->
                val der = der("message $i")

                joseSignature(der) shouldBe ECDSA.transcodeSignatureToConcat(der, 64)
            }
        }

        test("numbers with leading zeros keep their 32 bytes") {
            val short = BigInteger.ONE.shiftLeft(200)
            val high = BigInteger.ONE.shiftLeft(255)

            joseSignature(der(short, high)) shouldBe
                ByteArray(6) + byteArrayOf(1) + ByteArray(25) + byteArrayOf(0x80.toByte()) + ByteArray(31)
            joseSignature(der(BigInteger.ONE, BigInteger.ONE)) shouldBe ByteArray(31) + byteArrayOf(1) + ByteArray(31) + byteArrayOf(1)
        }

        test("anything else is refused") {
            val good = der("message")
            listOf(
                ByteArray(0),
                byteArrayOf(0x30),
                good.copyOf(good.size - 1),
                good + 0,
                good.clone().also { it[0] = 0x31 },
                good.clone().also { it[2] = 0x04 },
                der(BigInteger.ONE.shiftLeft(256), BigInteger.ONE),
                der(BigInteger.valueOf(-1), BigInteger.ONE),
                ByteArray(200) { 0x30 },
            ).forEach { shouldThrow<IllegalArgumentException> { joseSignature(it) } }
        }
    })

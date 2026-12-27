package idp.catalog.domain

import idp.catalog.application.InvalidProduct
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PublicKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.Base64

private fun pem(key: PublicKey) =
    "-----BEGIN PUBLIC KEY-----\n${Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(key.encoded)}\n-----END PUBLIC KEY-----\n"

private fun key(curve: String) =
    KeyPairGenerator
        .getInstance("EC")
        .apply { initialize(ECGenParameterSpec(curve)) }
        .generateKeyPair()
        .public

private fun p256(
    x: String,
    y: String,
): PublicKey {
    fun number(value: String) = BigInteger(1, Base64.getUrlDecoder().decode(value))
    val curve = AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }
    val spec = ECPublicKeySpec(ECPoint(number(x), number(y)), curve.getParameterSpec(ECParameterSpec::class.java))
    return KeyFactory.getInstance("EC").generatePublic(spec)
}

class ProductKeyTest :
    FunSpec({
        test("the kid is the thumbprint of RFC 7638") {
            // The key of RFC 7517, appendix A.1, whose thumbprint was computed with openssl over the canonical JSON.
            val key =
                p256("MKBCTNIcKUSDii11ySs3526iDZ8AiTo7Tu6KPAqv7D4", "4Etl6SRW2YiLUrN5vfvVHuhp7x8PxltmWWlbbM4IFyM")

            ProductKey.ofPem(pem(key)).kid shouldBe "cn-I_WNMClehiVp51i_0VpOENW1upEerA8sEam5hn-s"
        }

        test("a coordinate with a leading zero keeps its 32 bytes") {
            val short =
                generateSequence { key("secp256r1") }.first {
                    (it as ECPublicKey)
                        .w.affineX
                        .bitLength() <= 248
                }
            val x = (short as ECPublicKey).w.affineX
            val y = short.w.affineY

            fun padded(value: BigInteger) =
                Base64.getUrlEncoder().withoutPadding().encodeToString(
                    value
                        .toString(16)
                        .padStart(64, '0')
                        .chunked(2)
                        .map { it.toInt(16).toByte() }
                        .toByteArray(),
                )
            val jwk = """{"crv":"P-256","kty":"EC","x":"${padded(x)}","y":"${padded(y)}"}"""
            val digest =
                java.security.MessageDigest
                    .getInstance("SHA-256")
                    .digest(jwk.toByteArray())

            ProductKey.ofPem(pem(short)).kid shouldBe Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
        }

        test("two keys have two names, and a stored key keeps its own") {
            val first = ProductKey.ofPem(pem(key("secp256r1")))

            ProductKey.of(first.spki).kid shouldBe first.kid
            ProductKey.ofPem(pem(key("secp256r1"))).kid shouldNotBe first.kid
        }

        test("another curve, another algorithm, a private key and garbage are refused") {
            val rsa = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            listOf(
                pem(key("secp384r1")),
                pem(rsa.public),
                "-----BEGIN PRIVATE KEY-----\n${Base64.getEncoder().encodeToString(rsa.private.encoded)}\n-----END PRIVATE KEY-----",
                "-----BEGIN PUBLIC KEY-----\nAAAA\n-----END PUBLIC KEY-----",
                "-----BEGIN PUBLIC KEY-----\n!!!A\n-----END PUBLIC KEY-----",
                Base64.getEncoder().encodeToString(key("secp256r1").encoded),
                "",
            ).forEach { shouldThrow<InvalidProduct> { ProductKey.ofPem(it) } }
        }

        test("an entity ID has 1 to 1024 characters and no spaces") {
            listOf("", " ", "a b", "a\n", "x".repeat(1025)).forEach { shouldThrow<InvalidProduct> { checkedEntityId(it) } }
            checkedEntityId("https://wiki.test/saml") shouldBe "https://wiki.test/saml"
        }
    })

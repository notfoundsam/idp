package idp.sharedkernel.crypto

import com.nimbusds.jose.crypto.ECDSAVerifier
import com.nimbusds.jose.jwk.Curve
import com.nimbusds.jose.jwk.ECKey
import com.nimbusds.jose.util.Base64URL
import com.nimbusds.jwt.SignedJWT
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.funSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe

private val CLAIMS = mapOf("iss" to "https://acme.idp.test", "aud" to "https://wiki.test/scim/v2", "exp" to 1_800_000_000L)

private fun P256PublicKey.asJwk() = ECKey.Builder(Curve.P_256, Base64URL(x), Base64URL(y)).keyID(kid).build()

fun platformSignerContract(
    signer: () -> PlatformSigner,
    newKey: () -> String,
    wrongKey: () -> String,
    unknownKey: () -> String,
    unreachable: () -> PlatformSigner,
) = funSpec {
    test("another library verifies a token with the published key") {
        val keys = SigningKeys(listOf(newKey()), signer())

        repeat(20) {
            val token = SignedJWT.parse(keys.token(CLAIMS))
            val jwk = keys.published().single().asJwk()

            token.verify(ECDSAVerifier(jwk)) shouldBe true
            token.header.toJSONObject() shouldBe mapOf("alg" to "ES256", "typ" to "JWT", "kid" to jwk.computeThumbprint().toString())
            token.payload.toJSONObject() shouldBe CLAIMS
        }
    }

    test("a changed token does not verify") {
        val keys = SigningKeys(listOf(newKey()), signer())
        val (header, _, signature) = keys.token(CLAIMS).split('.')
        val other = keys.token(CLAIMS + ("iss" to "https://globex.idp.test")).split('.')[1]

        SignedJWT.parse("$header.$other.$signature").verify(ECDSAVerifier(keys.published().single().asJwk())) shouldBe false
    }

    test("the first key signs, and all are published in their order") {
        val (old, new) = listOf(newKey(), newKey())
        val before = SigningKeys(listOf(old, new), signer())
        val after = SigningKeys(listOf(new, old), signer())

        val (first, second) = before.published().map { it.kid }

        first shouldNotBe second
        SignedJWT.parse(before.token(CLAIMS)).header.keyID shouldBe first
        after.published().map { it.kid } shouldBe listOf(second, first)
        SignedJWT.parse(after.token(CLAIMS)).header.keyID shouldBe second
    }

    test("a key that is no P-256 is refused before it signs") {
        val keys = SigningKeys(listOf(wrongKey()), signer())

        shouldThrow<UnsuitableKeyException> { keys.published() }
        shouldThrow<UnsuitableKeyException> { keys.token(CLAIMS) }
    }

    test("an unknown key is reported") {
        shouldThrow<KeyNotFoundException> { signer().publicKey(unknownKey()) }
        shouldThrow<KeyNotFoundException> { signer().sign(unknownKey(), ByteArray(1)) }
    }

    test("an unreachable KMS is reported") {
        shouldThrow<KeyManagementUnavailableException> { unreachable().publicKey(unknownKey()) }
        shouldThrow<KeyManagementUnavailableException> { unreachable().sign(unknownKey(), ByteArray(1)) }
    }
}

package idp.sharedkernel.crypto

import idp.sharedkernel.crypto.adapter.KeyManagementSettings
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.security.KeyPairGenerator

private val public =
    KeyPairGenerator
        .getInstance("EC")
        .apply { initialize(256) }
        .generateKeyPair()
        .public

private class CountingSigner(
    var down: Boolean = false,
) : PlatformSigner {
    var asked = 0

    override fun sign(
        keyUri: String,
        message: ByteArray,
    ) = ByteArray(64)

    override fun publicKey(keyUri: String): P256PublicKey {
        asked++
        if (down) throw KeyManagementUnavailableException("down")
        return checkNotNull(P256PublicKey.ofOrNull(public.encoded))
    }
}

class SigningKeysTest :
    FunSpec({
        test("a public key is asked for once") {
            val signer = CountingSigner()
            val keys = SigningKeys(listOf("hcvault://transit/one"), signer)

            repeat(3) {
                keys.published()
                keys.token(emptyMap())
            }

            signer.asked shouldBe 1
        }

        test("a KMS that was away is asked again") {
            val signer = CountingSigner(down = true)
            val keys = SigningKeys(listOf("hcvault://transit/one"), signer)
            shouldThrow<KeyManagementUnavailableException> { keys.published() }

            signer.down = false

            keys.published().size shouldBe 1
        }

        test("no key, a blank one and one listed twice are refused") {
            listOf(emptyList(), listOf(""), listOf("a", "a")).forEach {
                shouldThrow<IllegalArgumentException> { SigningKeys(it, CountingSigner()) }
            }
        }

        test("a key of a KMS without an adapter is refused at the start") {
            val settings = KeyManagementSettings("hcvault", "http://127.0.0.1:1", "token", awsRegion = "", awsKeyPolicy = "")

            settings.signingKeys(listOf("hcvault://transit/one", "hcvault://transit/two"))
            shouldThrow<IllegalArgumentException> { settings.signingKeys(listOf("hcvault://transit/one", "aws-kms://arn")) }
            shouldThrow<IllegalArgumentException> { settings.signingKeys(listOf("one")) }
        }
    })

package idp.sharedkernel.crypto.adapter

import idp.sharedkernel.crypto.KeyManagementUnavailableException
import idp.sharedkernel.crypto.platformSignerContract
import idp.sharedkernel.testing.TestOpenBao
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.net.URI
import java.util.UUID

private fun openBao(token: String = TestOpenBao.TOKEN) = OpenBaoPlatformSigner(TestOpenBao.address, token)

class OpenBaoPlatformSignerTest :
    FunSpec({
        include(
            platformSignerContract(
                signer = ::openBao,
                newKey = { TestOpenBao.signingKey() },
                wrongKey = { TestOpenBao.signingKey("ecdsa-p384") },
                unknownKey = { "hcvault://transit/unknown-${UUID.randomUUID()}" },
                unreachable = { OpenBaoPlatformSigner(URI("http://127.0.0.1:1"), "token") },
            ),
        )

        test("a version added by mistake changes neither the key nor who signs") {
            val key = TestOpenBao.signingKey()
            val before = openBao().publicKey(key).kid

            TestOpenBao.rotate(key)

            openBao().publicKey(key).kid shouldBe before
            openBao().sign(key, ByteArray(1)).size shouldBe 64
        }

        test("who may read the key alone does not sign with it") {
            val key = TestOpenBao.signingKey()
            val name = key.substringAfterLast('/')
            val reader = openBao(TestOpenBao.tokenWithPolicy(name, """path "transit/keys/$name" { capabilities = ["read"] }"""))

            reader.publicKey(key).kid shouldBe openBao().publicKey(key).kid
            shouldThrow<KeyManagementUnavailableException> { reader.sign(key, ByteArray(1)) }
        }

        test("a URI that could escape the transit mount is rejected") {
            shouldThrow<IllegalArgumentException> { openBao().sign("hcvault://transit/../sys/seal", ByteArray(1)) }
            shouldThrow<IllegalArgumentException> { openBao().publicKey("aws-kms://key") }
        }
    })

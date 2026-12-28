package idp.app.product

import com.nimbusds.jose.jwk.JWKSet
import idp.app.admin.signedIn
import idp.app.login.Browser
import idp.app.login.LoginEnvironment
import idp.sharedkernel.crypto.adapter.OpenBaoPlatformSigner
import idp.sharedkernel.testing.TestOpenBao
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain

class SigningKeysApiTest :
    FunSpec({
        val environment = LoginEnvironment()
        val next = TestOpenBao.signingKey()
        val application = environment.start("--idp.kms.signing-key-uris=${environment.signingKey},$next", "--idp.tenants.cache-ttl=0s")
        val signer = OpenBaoPlatformSigner(TestOpenBao.address, TestOpenBao.TOKEN)

        afterSpec { application.close() }

        test("anybody reads the public keys at every tenant, in the order of the settings") {
            val replies = listOf(environment.acme, environment.globex).map { Browser(application, it.host).get(PRODUCT_KEYS) }

            replies.forEach { reply ->
                reply.status shouldBe 200
                reply.headers()["cache-control"].orEmpty().shouldContainExactly("max-age=300, public")
                val keys = JWKSet.parse(reply.body).keys
                keys.map { it.keyID } shouldBe listOf(environment.signingKey, next).map { signer.publicKey(it).kid }
                keys.forEach {
                    it.computeThumbprint().toString() shouldBe it.keyID
                    it.isPrivate shouldBe false
                }
            }
        }

        test("the open path opens nothing beside it") {
            listOf("$PRODUCT_KEYS/", "$PRODUCT_KEYS/x", "$PRODUCT_KEYS/../users", "$PRODUCT_KEYS;a=b/../users").forEach {
                Browser(application).get(it).body shouldNotContain "kid"
            }
            Browser(application).send("PUT", PRODUCT_USERS).status shouldBe 401
            Browser(application).send("POST", PRODUCT_KEYS).status shouldBe 405
        }

        test("a session changes nothing") {
            val (admin, _) = environment.signedIn(application, "keys-admin@acme.test")

            admin.get(PRODUCT_KEYS).status shouldBe 200
        }

        test("a host of no tenant and a suspended tenant answer as to anything") {
            Browser(application, "nobody.idp.test").get(PRODUCT_KEYS).run {
                status shouldBe 404
                body shouldBe ""
            }
            val id = environment.globex.context.tenantId
            environment.sql.update("UPDATE platform.tenants SET status = 'SUSPENDED' WHERE id = ?", id)
            try {
                Browser(application, environment.globex.host).get(PRODUCT_KEYS).status shouldBe 403
            } finally {
                environment.sql.update("UPDATE platform.tenants SET status = 'ACTIVE' WHERE id = ?", id)
            }
        }
    })

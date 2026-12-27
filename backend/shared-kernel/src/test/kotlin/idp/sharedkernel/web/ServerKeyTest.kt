package idp.sharedkernel.web

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.springframework.boot.ssl.DefaultSslBundleRegistry
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.time.Duration
import java.time.Instant

class ServerKeyTest :
    FunSpec({
        fun bundle() = DefaultSslBundleRegistry().also { ServerKey().registerBundles(it) }.getBundle(SERVER_BUNDLE)

        fun certificate() = bundle().stores.keyStore!!.getCertificate(SERVER_BUNDLE) as X509Certificate

        test("every start makes a key of its own") {
            certificate().publicKey shouldNotBe certificate().publicKey
        }

        test("the key is ECDSA P-256 and signs its own certificate, which no task outlives") {
            val certificate = certificate()

            (certificate.publicKey as ECPublicKey).params.order.bitLength() shouldBe 256
            certificate.verify(certificate.publicKey)
            certificate.basicConstraints shouldBe -1
            certificate.notAfter.toInstant() shouldBeGreaterThan Instant.now() + Duration.ofDays(9 * 365)
        }

        test("the server speaks TLS 1.3 and 1.2 and nothing older") {
            bundle().options.enabledProtocols shouldBe arrayOf("TLSv1.3", "TLSv1.2")
        }
    })

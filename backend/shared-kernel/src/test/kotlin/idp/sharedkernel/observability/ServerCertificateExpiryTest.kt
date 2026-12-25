package idp.sharedkernel.observability

import idp.sharedkernel.testing.TestCa
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

class ServerCertificateExpiryTest :
    StringSpec({
        fun gauge(pem: String) =
            SimpleMeterRegistry()
                .also { ServerCertificateExpiry(pem).bindTo(it) }
                .get("idp.tls.certificate.expiry")
                .gauge()

        "the gauge reports the end of the certificate in seconds since the epoch" {
            val (pem, _) = TestCa("Test internal CA").issue("localhost")
            val certificate = CertificateFactory.getInstance("X.509").generateCertificate(pem.byteInputStream()) as X509Certificate

            gauge(pem).value() shouldBe
                certificate.notAfter
                    .toInstant()
                    .epochSecond
                    .toDouble()
            gauge(pem).id.baseUnit shouldBe "seconds"
        }

        "the gauge reports NaN without a certificate" {
            listOf("", "\n").forEach { gauge(it).value().isNaN() shouldBe true }
        }

        "a certificate that cannot be read fails the start rather than leaving the alarm without a value" {
            shouldThrow<CertificateException> {
                ServerCertificateExpiry(
                    "-----BEGIN CERTIFICATE-----\nbroken\n-----END CERTIFICATE-----\n",
                )
            }
        }
    })

package idp.sharedkernel.web

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.springframework.boot.autoconfigure.ssl.SslBundleRegistrar
import org.springframework.boot.ssl.SslBundle
import org.springframework.boot.ssl.SslBundleKey
import org.springframework.boot.ssl.SslBundleRegistry
import org.springframework.boot.ssl.SslOptions
import org.springframework.boot.ssl.SslStoreBundle
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.time.Instant
import java.time.Period
import java.time.ZoneOffset
import java.util.Date

const val SERVER_BUNDLE = "server"

private const val CURVE_BITS = 256
private const val SERIAL_BITS = 128
private const val HOST = "localhost"

/** Longer than any task lives, since only a new task gets a new certificate. */
private val VALIDITY: Period = Period.ofYears(10)
private val PROTOCOLS = arrayOf("TLSv1.3", "TLSv1.2")

/**
 * The TLS key of both ports of a service, made at every start and held in memory alone. Its certificate is self-signed, since the
 * load balancer, the only client, verifies the certificate of no target. See ADR-016.
 */
class ServerKey : SslBundleRegistrar {
    override fun registerBundles(registry: SslBundleRegistry) {
        val stores = SslStoreBundle.of(keyStore(), null, null)
        registry.registerBundle(SERVER_BUNDLE, SslBundle.of(stores, SslBundleKey.NONE, SslOptions.of(null, PROTOCOLS)))
    }

    private fun keyStore(): KeyStore {
        val random = SecureRandom()
        val keys = KeyPairGenerator.getInstance("EC").apply { initialize(CURVE_BITS, random) }.generateKeyPair()
        val name = X500Name("CN=$HOST")
        val now = Instant.now()
        val certificate: X509Certificate =
            JcaX509v3CertificateBuilder(
                name,
                BigInteger(SERIAL_BITS, random),
                Date.from(now),
                Date.from(now.atOffset(ZoneOffset.UTC).plus(VALIDITY).toInstant()),
                name,
                keys.public,
            ).addExtension(Extension.subjectAlternativeName, false, GeneralNames(GeneralName(GeneralName.dNSName, HOST)))
                .build(JcaContentSignerBuilder("SHA256withECDSA").build(keys.private))
                .let { JcaX509CertificateConverter().getCertificate(it) }
        return KeyStore.getInstance("PKCS12").apply {
            load(null)
            setKeyEntry(SERVER_BUNDLE, keys.private, null, arrayOf(certificate))
        }
    }
}

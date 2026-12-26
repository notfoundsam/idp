package idp.sharedkernel.observability

import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.binder.MeterBinder
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

/**
 * The end of the server certificate of this service, in seconds since the epoch, NaN without one. It is read once, since a new
 * certificate reaches a service only with a new task. The first certificate of the PEM is the server's, any others are its chain.
 */
class ServerCertificateExpiry(
    pem: String,
) : MeterBinder {
    private val end: Double =
        if (pem.isBlank()) {
            Double.NaN
        } else {
            val certificate = CertificateFactory.getInstance("X.509").generateCertificate(pem.byteInputStream()) as X509Certificate
            certificate.notAfter
                .toInstant()
                .epochSecond
                .toDouble()
        }

    override fun bindTo(registry: MeterRegistry) {
        Gauge
            .builder("idp.tls.certificate.expiry", this) { it.end }
            .baseUnit("seconds")
            .description("The notAfter of the server certificate of this service, in seconds since the epoch")
            .register(registry)
    }
}

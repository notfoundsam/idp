package idp.catalog.application

import idp.sharedkernel.domain.DomainRuleViolation
import idp.sharedkernel.domain.ServiceUrl
import java.io.ByteArrayInputStream
import java.net.URI
import java.net.URISyntaxException
import java.security.GeneralSecurityException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.security.interfaces.RSAPublicKey
import java.util.Base64

private const val MAX_NAME_LENGTH = 200
private const val MAX_URL_LENGTH = 2048
private const val MAX_CERTIFICATES = 2
private const val MIN_RSA_BITS = 2048

class InvalidProduct(
    message: String,
) : DomainRuleViolation(message)

/** The names of the settings of a Service Provider in `federation`, which `worker` maps one to one. The contexts stay unlinked. */
enum class ReleasedAttribute {
    EMAIL,
    DISPLAY_NAME,
    PHONE,
}

enum class SignedPart {
    ASSERTION,
    RESPONSE,
    BOTH,
}

enum class SignatureAlgorithm {
    RSA_PSS_SHA256,

    /** For a product whose library verifies nothing else. */
    RSA_SHA256,
}

/**
 * How every tenant that holds the product talks SAML to it. The NameID is always persistent, so it is no setting. A certificate is the
 * Base64 of its DER, and all of it is public, so approvers see each value.
 */
data class ProductSettings(
    val name: String,
    val acsUrl: String,
    val signingCertificates: List<String> = emptyList(),
    val authnRequestsSigned: Boolean = false,
    val attributes: Set<ReleasedAttribute> = emptySet(),
    val signedPart: SignedPart = SignedPart.ASSERTION,
    val signatureAlgorithm: SignatureAlgorithm = SignatureAlgorithm.RSA_PSS_SHA256,
    /** Where the product takes the accounts of its users from the IdP. Null for one that does not. */
    val scimUrl: String? = null,
) {
    /**
     * Refuses what no tenant may get, and brings the rest to one form, so equal settings compare equal. [localServices] takes a
     * [scimUrl] of a local network.
     */
    fun checked(localServices: Boolean = false): ProductSettings {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_NAME_LENGTH) {
            throw InvalidProduct("A product needs a name of up to $MAX_NAME_LENGTH characters")
        }
        if (!isAllowedAcsUrl(acsUrl)) throw InvalidProduct("An ACS URL must be an absolute https URL without user info and fragment")
        if (signingCertificates.size >
            MAX_CERTIFICATES
        ) {
            throw InvalidProduct("A product has at most $MAX_CERTIFICATES signing certificates")
        }
        if (authnRequestsSigned && signingCertificates.isEmpty()) throw InvalidProduct("Signed requests need a signing certificate")
        return copy(
            name = trimmed,
            signingCertificates = signingCertificates.map(::checkedCertificate).distinct(),
            scimUrl = scimUrl?.let { checkedScimUrl(it, localServices) },
        )
    }

    /** The browser carries the Response there, so anything but https would hand the assertion to a script or the network. */
    private fun isAllowedAcsUrl(raw: String): Boolean {
        if (raw.length > MAX_URL_LENGTH) return false
        val uri =
            try {
                URI(raw)
            } catch (_: URISyntaxException) {
                return false
            }
        return uri.scheme.equals("https", ignoreCase = true) &&
            !uri.host.isNullOrEmpty() &&
            uri.rawUserInfo == null &&
            uri.rawFragment == null
    }

    private fun checkedScimUrl(
        raw: String,
        local: Boolean,
    ): String =
        ServiceUrl.parse(raw, local)?.value
            ?: throw InvalidProduct("A SCIM URL must be an https URL with a public name, on port 443 and without a query")

    /** PEM, as an operator pastes it, or the Base64 of the DER, as metadata and a stored setting hold it. */
    private fun checkedCertificate(encoded: String): String {
        val trimmed = encoded.trim()
        val certificate =
            try {
                val bytes = if (trimmed.startsWith("-----")) trimmed.toByteArray() else Base64.getMimeDecoder().decode(trimmed)
                CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(bytes))
            } catch (_: GeneralSecurityException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            } as? X509Certificate ?: throw InvalidProduct("A signing certificate is no X.509 certificate")
        val strong =
            when (val key = certificate.publicKey) {
                is RSAPublicKey -> key.modulus.bitLength() >= MIN_RSA_BITS
                is ECPublicKey -> true
                else -> false
            }
        if (!strong) throw InvalidProduct("A signing certificate needs an RSA key of at least $MIN_RSA_BITS bits or an EC key")
        return Base64.getEncoder().encodeToString(certificate.encoded)
    }
}

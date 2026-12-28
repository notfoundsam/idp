package idp.catalog.application

import idp.sharedkernel.testing.TestCa
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.util.Base64
import java.util.Date

private const val ACS = "https://wiki.test/saml/acs"

private fun certificate(
    algorithm: String,
    bits: Int,
    signature: String,
): String {
    val keys = KeyPairGenerator.getInstance(algorithm).apply { initialize(bits) }.generateKeyPair()
    val name = X500Name("CN=wiki")
    val holder =
        JcaX509v3CertificateBuilder(name, BigInteger.ONE, Date(0), Date(Long.MAX_VALUE / 1_000_000), name, keys.public)
            .build(JcaContentSignerBuilder(signature).build(keys.private))
    return Base64.getEncoder().encodeToString(holder.encoded)
}

class ProductSettingsTest :
    FunSpec({
        test("the defaults release nothing and sign with an approved algorithm") {
            ProductSettings(" Wiki ", ACS).checked() shouldBe
                ProductSettings(
                    "Wiki",
                    ACS,
                    signingCertificates = emptyList(),
                    authnRequestsSigned = false,
                    attributes = emptySet(),
                    signedPart = SignedPart.ASSERTION,
                    signatureAlgorithm = SignatureAlgorithm.RSA_PSS_SHA256,
                )
        }

        test("a name of nothing or of more than 200 characters is refused") {
            listOf("", "  ", "x".repeat(201)).forEach { shouldThrow<InvalidProduct> { ProductSettings(it, ACS).checked() } }
            ProductSettings("x".repeat(200), ACS).checked()
        }

        test("only an absolute https URL without user info and fragment takes assertions") {
            listOf(
                "http://wiki.test/acs",
                "javascript:alert(1)",
                "https:///acs",
                "/saml/acs",
                "https://user@wiki.test/acs",
                "https://wiki.test/acs#x",
                "https://wiki.test/a b",
                "https://wiki.test/" + "x".repeat(2048),
                "",
            ).forEach { shouldThrow<InvalidProduct> { ProductSettings("Wiki", it).checked() }.message!! shouldContain "ACS URL" }
        }

        test("a SCIM URL is public https without a slash at the end, and a local one only where the environment is") {
            val wiki = ProductSettings("Wiki", ACS)

            wiki.copy(scimUrl = " https://wiki.test/scim/v2/ ").checked().scimUrl shouldBe "https://wiki.test/scim/v2"
            listOf(
                "",
                "http://wiki.test/scim",
                "https://wiki.test:8443/scim",
                "https://127.0.0.1/scim",
                "https://wiki/scim",
                "https://user@wiki.test/scim",
                "https://wiki.test/scim?tenant=1",
                "https://wiki.test/scim#x",
            ).forEach {
                shouldThrow<InvalidProduct> { wiki.copy(scimUrl = it).checked() }.message!! shouldContain "SCIM URL"
            }
            wiki.copy(scimUrl = "http://scim:8080/scim/v2").checked(localServices = true).scimUrl shouldBe "http://scim:8080/scim/v2"
        }

        test("a certificate comes back as the Base64 of its DER, whatever its line breaks, and once") {
            val plain = certificate("RSA", 2048, "SHA256withRSA")
            val wrapped = plain.chunked(64).joinToString("\r\n")

            ProductSettings("Wiki", ACS, listOf(wrapped, plain), authnRequestsSigned = true).checked().signingCertificates shouldBe
                listOf(plain)
            val ca = TestCa("wiki")
            val elliptic =
                ca.pem
                    .lines()
                    .filterNot { it.startsWith("-") }
                    .joinToString("")
            ProductSettings("Wiki", ACS, listOf(elliptic, "\n${ca.pem}")).checked().signingCertificates shouldBe listOf(elliptic)
        }

        test("a weak, a broken and a third certificate are refused") {
            val weak = certificate("RSA", 1024, "SHA256withRSA")
            shouldThrow<InvalidProduct> { ProductSettings("Wiki", ACS, listOf(weak)).checked() }.message!! shouldContain "2048"
            listOf("", "AAAA", "not base64 !", "-----BEGIN CERTIFICATE-----").forEach {
                shouldThrow<InvalidProduct> { ProductSettings("Wiki", ACS, listOf(it)).checked() }.message!! shouldContain "X.509"
            }
            shouldThrow<InvalidProduct> { ProductSettings("Wiki", ACS, List(3) { "x" }).checked() }.message!! shouldContain "at most 2"
        }

        test("signed requests need a certificate to check them with") {
            shouldThrow<InvalidProduct> { ProductSettings("Wiki", ACS, authnRequestsSigned = true).checked() }
        }
    })

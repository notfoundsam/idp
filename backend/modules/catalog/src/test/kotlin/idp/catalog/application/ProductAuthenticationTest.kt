package idp.catalog.application

import com.github.benmanes.caffeine.cache.Ticker
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.ECDSASigner
import com.nimbusds.jose.crypto.MACSigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.PlainJWT
import com.nimbusds.jwt.SignedJWT
import idp.catalog.TestProduct
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.testing.TestDatabase
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.springframework.jdbc.core.JdbcTemplate
import java.security.KeyPairGenerator
import java.security.interfaces.ECPrivateKey
import java.security.spec.ECGenParameterSpec
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import java.util.Date
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

private const val ACME = "https://acme.idp.test"
private val TTL: Duration = Duration.ofSeconds(30)

class ProductAuthenticationTest :
    FunSpec({
        val database = TestDatabase.migrated()
        val sql = JdbcTemplate(database.owner())
        val now = Instant.parse("2027-01-10T12:00:00Z")
        val clock = Clock.fixed(now, ZoneOffset.UTC)
        val nanos = AtomicLong()
        val authentication =
            ProductAuthentication(PlatformTransaction(database.role("app_runtime")), TTL, clock, Ticker { nanos.get() })

        /** The catalog is cached, so a test that changes it lets the cache run out. */
        fun forget() = nanos.addAndGet(TTL.toNanos() + 1)

        fun addKey(
            product: TestProduct,
            key: TestProduct = product,
        ) {
            sql.update(
                "INSERT INTO platform.catalog_product_keys (kid, product_id, public_key, added_at) VALUES (?, ?, ?, now())",
                key.kid,
                product.id,
                key.keys.public.encoded,
            )
            forget()
        }

        fun registered(): TestProduct {
            val product = TestProduct()
            sql.update(
                """
                INSERT INTO platform.catalog_products (id, name, entity_id, acs_url, signing_certificates, authn_requests_signed,
                    released_attributes, signed_part, signature_algorithm, created_at)
                VALUES (?, ?, ?, 'https://product.test/acs', '{}', false, '{}', 'ASSERTION', 'RSA_PSS_SHA256', now())
                """,
                product.id,
                "Product ${product.id}",
                "https://${product.id}.test/saml",
            )
            addKey(product)
            return product
        }

        val wiki = registered()

        fun TestProduct.accepted(suspended: Boolean = false) = ProductLogin.Accepted(id, suspended)

        fun login(token: String) = authentication.authenticate(token, ACME)

        fun refused(fault: String) = ProductLogin.Refused(fault)

        fun claims(change: JWTClaimsSet.Builder.() -> Unit = {}) =
            JWTClaimsSet
                .Builder()
                .issuer(wiki.id.toString())
                .audience(ACME)
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(60)))
                .apply(change)
                .build()

        test("a token that the product signed for this tenant is accepted") {
            login(wiki.token(ACME, issuedAt = now)) shouldBe wiki.accepted()
            login(wiki.token(ACME, issuedAt = now, lifetime = Duration.ofMinutes(5))) shouldBe wiki.accepted()
        }

        test("either key of a product signs, each named by its own kid") {
            val product = registered()
            val second = TestProduct()
            addKey(product, second)

            login(product.token(ACME, issuedAt = now)) shouldBe product.accepted()
            login(product.token(ACME, issuedAt = now, kid = second.kid, signedBy = second)) shouldBe product.accepted()
            login(product.token(ACME, issuedAt = now, kid = second.kid)) shouldBe refused("signature")
        }

        test("a token for another tenant, for two, for none, and for the same host over http is refused") {
            listOf("https://globex.idp.test", "http://acme.idp.test", "$ACME/", null).forEach {
                login(wiki.token(it, issuedAt = now)) shouldBe refused("audience")
            }
            login(wiki.token(ACME, issuedAt = now) { audience(listOf(ACME, "https://globex.idp.test")) }) shouldBe refused("audience")
        }

        test("the times hold within 30 seconds of skew") {
            login(wiki.token(ACME, issuedAt = now.minusSeconds(89))) shouldBe wiki.accepted()
            login(wiki.token(ACME, issuedAt = now.minusSeconds(90))) shouldBe refused("expired")
            login(wiki.token(ACME, issuedAt = now.plusSeconds(30))) shouldBe wiki.accepted()
            login(wiki.token(ACME, issuedAt = now.plusSeconds(31))) shouldBe refused("not_yet_valid")
            login(wiki.token(ACME, issuedAt = now) { notBeforeTime(Date.from(now.plusSeconds(31))) }) shouldBe refused("not_yet_valid")
        }

        test("a life over five minutes, none, a negative one and a missing time are refused") {
            login(wiki.token(ACME, issuedAt = now, lifetime = Duration.ofSeconds(301))) shouldBe refused("times")
            login(wiki.token(ACME, issuedAt = now, lifetime = Duration.ZERO)) shouldBe refused("times")
            login(wiki.token(ACME, issuedAt = now, lifetime = Duration.ofSeconds(-5))) shouldBe refused("times")
            login(wiki.token(ACME, issuedAt = now, lifetime = null)) shouldBe refused("times")
            login(wiki.token(ACME, issuedAt = null)) shouldBe refused("times")
        }

        test("an unknown issuer, none, and one written another way are refused") {
            listOf(UUID.randomUUID().toString(), "wiki", null, wiki.id.toString().uppercase()).forEach {
                login(wiki.token(ACME, issuer = it, issuedAt = now)) shouldBe refused("unknown_issuer")
            }
        }

        test("a key of another product, an unknown one and a missing kid are refused") {
            val other = registered()

            login(wiki.token(ACME, issuedAt = now, kid = other.kid, signedBy = other)) shouldBe refused("unknown_key")
            login(wiki.token(ACME, issuedAt = now, kid = "unknown")) shouldBe refused("unknown_key")
            login(wiki.token(ACME, issuedAt = now, kid = null)) shouldBe refused("unknown_key")
            login(wiki.token(ACME, issuedAt = now, signedBy = other)) shouldBe refused("signature")
        }

        test("no other algorithm is accepted, whatever the header says") {
            val hmac = SignedJWT(JWSHeader.Builder(JWSAlgorithm.HS256).keyID(wiki.kid).build(), claims())
            hmac.sign(MACSigner(wiki.keys.public.encoded))
            val p384 = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp384r1")) }.generateKeyPair()
            val es384 = SignedJWT(JWSHeader.Builder(JWSAlgorithm.ES384).keyID(wiki.kid).build(), claims())
            es384.sign(ECDSASigner(p384.private as ECPrivateKey))

            login(hmac.serialize()) shouldBe refused("algorithm")
            login(es384.serialize()) shouldBe refused("algorithm")
            login(PlainJWT(claims()).serialize()) shouldBe refused("not_a_token")
        }

        test("a header that names a critical extension is refused") {
            val header =
                JWSHeader
                    .Builder(JWSAlgorithm.ES256)
                    .keyID(wiki.kid)
                    .criticalParams(setOf("tenant"))
                    .customParam("tenant", "acme")
                    .build()
            val jwt = SignedJWT(header, claims())
            jwt.sign(ECDSASigner(wiki.keys.private as ECPrivateKey))

            login(jwt.serialize()) shouldBe refused("signature")
        }

        test("claims changed after signing are refused") {
            val (header, _, signature) = wiki.token(ACME, issuedAt = now, lifetime = Duration.ofSeconds(10)).split('.')
            val changed = Base64.getUrlEncoder().withoutPadding().encodeToString(claims().toString().toByteArray())

            login("$header.$changed.$signature") shouldBe refused("signature")
            login("$header.$changed.") shouldBe refused("not_a_token")
        }

        test("garbage and a token of 100 KB are refused without a look into them") {
            login("") shouldBe refused("no_token")
            listOf("a", "a.b.c", "..", "\u0000", "{}").forEach { login(it) shouldBe refused("not_a_token") }
            login("a".repeat(100 * 1024)) shouldBe refused("too_long")
        }

        test("a revoked key works until the cache runs out") {
            val product = registered()
            val token = product.token(ACME, issuedAt = now)
            login(token) shouldBe product.accepted()

            sql.update("DELETE FROM platform.catalog_product_keys WHERE kid = ?", product.kid)

            nanos.addAndGet(TTL.minusSeconds(1).toNanos())
            login(token) shouldBe product.accepted()
            nanos.addAndGet(Duration.ofSeconds(1).toNanos())
            login(token) shouldBe refused("unknown_key")
        }

        test("a suspended product is told apart from one that proved nothing") {
            val product = registered()
            sql.update("UPDATE platform.catalog_products SET suspended_at = now() WHERE id = ?", product.id)
            forget()

            login(product.token(ACME, issuedAt = now)) shouldBe product.accepted(suspended = true)
        }
    })

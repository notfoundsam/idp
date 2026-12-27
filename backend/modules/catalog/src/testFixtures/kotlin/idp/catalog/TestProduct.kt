package idp.catalog

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.ECDSASigner
import com.nimbusds.jose.jwk.Curve
import com.nimbusds.jose.jwk.ECKey
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.Date
import java.util.UUID

/** The backend of a product: it holds the private key and signs what it calls the IdP with. */
class TestProduct(
    val id: UUID = UUID.randomUUID(),
) {
    val keys: KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    /** The thumbprint of RFC 7638, as Nimbus counts it, so the tests do not trust the one of the catalog. */
    val kid: String =
        ECKey
            .Builder(Curve.P_256, keys.public as ECPublicKey)
            .build()
            .computeThumbprint()
            .toString()

    val publicKey: String =
        "-----BEGIN PUBLIC KEY-----\n${Base64.getEncoder().encodeToString(keys.public.encoded)}\n-----END PUBLIC KEY-----"

    /** A claim given as null is left out. */
    fun token(
        audience: String?,
        issuer: String? = id.toString(),
        issuedAt: Instant? = Instant.now(),
        lifetime: Duration? = Duration.ofMinutes(1),
        kid: String? = this.kid,
        signedBy: TestProduct = this,
        change: JWTClaimsSet.Builder.() -> Unit = {},
    ): String {
        val claims =
            JWTClaimsSet
                .Builder()
                .issuer(issuer)
                .audience(audience)
                .issueTime(issuedAt?.let(Date::from))
                .expirationTime(lifetime?.let { Date.from((issuedAt ?: Instant.now()).plus(it)) })
                .apply(change)
                .build()
        val jwt = SignedJWT(JWSHeader.Builder(JWSAlgorithm.ES256).keyID(kid).build(), claims)
        jwt.sign(ECDSASigner(signedBy.keys.private as ECPrivateKey))
        return jwt.serialize()
    }
}

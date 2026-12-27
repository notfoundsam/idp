package idp.catalog.adapters.crypto

import com.nimbusds.jose.JOSEException
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.crypto.ECDSAVerifier
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import idp.catalog.domain.Product
import java.security.KeyFactory
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import java.text.ParseException
import java.time.Clock
import java.time.Duration
import java.util.UUID

/** Far above a real token, and refused before anything is parsed. */
private const val MAX_TOKEN_LENGTH = 4096
private val MAX_LIFETIME: Duration = Duration.ofMinutes(5)
private val SKEW: Duration = Duration.ofSeconds(30)

/** Why a token was refused, for the log alone: the caller learns only that it was. */
internal enum class TokenFault {
    NO_TOKEN,
    TOO_LONG,
    NOT_A_TOKEN,
    ALGORITHM,
    UNKNOWN_ISSUER,
    UNKNOWN_KEY,
    SIGNATURE,
    AUDIENCE,
    TIMES,
    EXPIRED,
    NOT_YET_VALID,
}

internal class TokenRefused(
    val fault: TokenFault,
) : RuntimeException("Token refused: $fault")

/**
 * Checks the JWT a product signs with its own key: `ES256` alone, by a key the catalog holds for the product it names as `iss`, for
 * exactly one tenant and for at most five minutes. The algorithm of the header is compared, never followed.
 */
internal class ProductTokens(
    private val clock: Clock,
) {
    fun verify(
        token: String,
        audience: String,
        productOf: (UUID) -> Product?,
    ): Product {
        if (token.isEmpty()) refuse(TokenFault.NO_TOKEN)
        if (token.length > MAX_TOKEN_LENGTH) refuse(TokenFault.TOO_LONG)
        val jwt = parsed(token) { SignedJWT.parse(it) }
        if (jwt.header.algorithm != JWSAlgorithm.ES256) refuse(TokenFault.ALGORITHM)
        val claims = parsed(jwt) { it.jwtClaimsSet }
        val product = issuerOf(claims)?.let(productOf) ?: refuse(TokenFault.UNKNOWN_ISSUER)
        val key = product.keys.find { it.kid == jwt.header.keyID } ?: refuse(TokenFault.UNKNOWN_KEY)
        if (!signedWith(jwt, key.spki)) refuse(TokenFault.SIGNATURE)
        if (claims.audience != listOf(audience)) refuse(TokenFault.AUDIENCE)
        checkTimes(claims)
        return product
    }

    private fun issuerOf(claims: JWTClaimsSet): UUID? =
        claims.issuer?.let { issuer ->
            try {
                UUID.fromString(issuer).takeIf { it.toString() == issuer }
            } catch (_: IllegalArgumentException) {
                null
            }
        }

    private fun signedWith(
        jwt: SignedJWT,
        spki: ByteArray,
    ): Boolean =
        try {
            jwt.verify(ECDSAVerifier(KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spki)) as ECPublicKey))
        } catch (_: JOSEException) {
            false
        }

    private fun checkTimes(claims: JWTClaimsSet) {
        val issued = claims.issueTime?.toInstant() ?: refuse(TokenFault.TIMES)
        val expires = claims.expirationTime?.toInstant() ?: refuse(TokenFault.TIMES)
        if (!expires.isAfter(issued) || Duration.between(issued, expires) > MAX_LIFETIME) refuse(TokenFault.TIMES)
        val now = clock.instant()
        if (!expires.plus(SKEW).isAfter(now)) refuse(TokenFault.EXPIRED)
        val from = maxOf(issued, claims.notBeforeTime?.toInstant() ?: issued)
        if (from.minus(SKEW).isAfter(now)) refuse(TokenFault.NOT_YET_VALID)
    }

    private fun <A, B> parsed(
        source: A,
        read: (A) -> B,
    ): B =
        try {
            read(source)
        } catch (_: ParseException) {
            refuse(TokenFault.NOT_A_TOKEN)
        }

    private fun refuse(fault: TokenFault): Nothing = throw TokenRefused(fault)
}

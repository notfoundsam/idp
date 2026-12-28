package idp.audience.product.web

import idp.audience.product.application.query.GetSigningKeys
import idp.sharedkernel.bus.QueryBus
import idp.sharedkernel.crypto.P256PublicKey
import org.springframework.http.CacheControl
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Duration

/** A new key is published this long at least before it signs, see `docs/security/crypto-inventory.md`. */
private val LIFETIME: Duration = Duration.ofMinutes(5)

/** One key as RFC 7517 writes it. */
data class SigningKeyResponse(
    val kid: String,
    val x: String,
    val y: String,
    val kty: String = "EC",
    val crv: String = "P-256",
    val alg: String = "ES256",
    val use: String = "sig",
)

data class SigningKeysResponse(
    val keys: List<SigningKeyResponse>,
)

private fun P256PublicKey.toResponse() = SigningKeyResponse(kid, x, y)

@RestController
@RequestMapping("/api/product/keys")
class SigningKeysController(
    private val queries: QueryBus,
) {
    @GetMapping
    fun keys(): ResponseEntity<SigningKeysResponse> =
        ResponseEntity
            .ok()
            .cacheControl(CacheControl.maxAge(LIFETIME).cachePublic())
            .body(SigningKeysResponse(queries.ask(GetSigningKeys()).map { it.toResponse() }))
}

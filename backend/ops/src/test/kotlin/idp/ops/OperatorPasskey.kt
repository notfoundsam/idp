package idp.ops

import com.webauthn4j.data.AttestationConveyancePreference
import com.webauthn4j.data.AuthenticatorSelectionCriteria
import com.webauthn4j.data.PublicKeyCredentialCreationOptions
import com.webauthn4j.data.PublicKeyCredentialParameters
import com.webauthn4j.data.PublicKeyCredentialRequestOptions
import com.webauthn4j.data.PublicKeyCredentialRpEntity
import com.webauthn4j.data.PublicKeyCredentialType
import com.webauthn4j.data.PublicKeyCredentialUserEntity
import com.webauthn4j.data.ResidentKeyRequirement
import com.webauthn4j.data.UserVerificationRequirement
import com.webauthn4j.data.attestation.statement.COSEAlgorithmIdentifier
import com.webauthn4j.data.client.Origin
import com.webauthn4j.data.client.challenge.DefaultChallenge
import com.webauthn4j.test.authenticator.webauthn.NoneAttestationAuthenticator
import com.webauthn4j.test.authenticator.webauthn.WebAuthnAuthenticatorAdaptor
import com.webauthn4j.test.client.ClientPlatform
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.util.Base64

private fun encoded(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

private fun decoded(value: String): ByteArray = Base64.getUrlDecoder().decode(value)

/**
 * A browser with a platform authenticator, on the origin of `ops`. It answers the options the API hands out with the JSON bodies the
 * operator UI sends. [origin] is where the browser thinks it is, so a test can show a passkey made elsewhere.
 */
class OperatorPasskey(
    origin: String = "https://$OPS_HOST",
) {
    private val client = ClientPlatform(Origin(origin), WebAuthnAuthenticatorAdaptor(NoneAttestationAuthenticator()))
    private val json = JsonMapper()

    /** The same authenticator in a browser that now thinks it is at [origin]. */
    fun movedTo(origin: String) = apply { client.origin = Origin(origin) }

    fun attestation(
        token: String,
        options: JsonNode,
        label: String? = null,
    ): String = json.writeValueAsString(mapOf("token" to token) + registration(options, label))

    /** The body of a passkey added in a live session, which names no token. */
    fun addition(
        options: JsonNode,
        label: String? = null,
    ): String = json.writeValueAsString(registration(options, label))

    private fun registration(
        options: JsonNode,
        label: String?,
    ): Map<String, String?> {
        val user =
            PublicKeyCredentialUserEntity(
                decoded(options.get("userHandle").asString()),
                options.get("name").asString(),
                options.get("displayName").asString(),
            )
        val credential =
            client.create(
                PublicKeyCredentialCreationOptions(
                    PublicKeyCredentialRpEntity(options.get("rpId").asString(), "ops"),
                    user,
                    DefaultChallenge(decoded(options.get("challenge").asString())),
                    options.get("algorithms").values().map {
                        PublicKeyCredentialParameters(PublicKeyCredentialType.PUBLIC_KEY, COSEAlgorithmIdentifier.create(it.asLong()))
                    },
                    null,
                    null,
                    AuthenticatorSelectionCriteria(null, ResidentKeyRequirement.REQUIRED, UserVerificationRequirement.REQUIRED),
                    AttestationConveyancePreference.NONE,
                    null,
                ),
            )
        val response = checkNotNull(credential.response)
        return mapOf(
            "attestationObject" to encoded(checkNotNull(response.attestationObject)),
            "clientDataJson" to encoded(checkNotNull(response.clientDataJSON)),
            "label" to label,
        )
    }

    fun assertion(options: JsonNode): String {
        val challenge = DefaultChallenge(decoded(options.get("challenge").asString()))
        val required = UserVerificationRequirement.REQUIRED
        val credential =
            client.get(
                PublicKeyCredentialRequestOptions(challenge, null, options.get("rpId").asString(), null, required, null),
            )
        val response = checkNotNull(credential.response)
        return json.writeValueAsString(
            mapOf(
                "credentialId" to encoded(checkNotNull(credential.rawId)),
                "userHandle" to response.userHandle?.let(::encoded),
                "authenticatorData" to encoded(checkNotNull(response.authenticatorData)),
                "clientDataJson" to encoded(checkNotNull(response.clientDataJSON)),
                "signature" to encoded(checkNotNull(response.signature)),
            ),
        )
    }
}

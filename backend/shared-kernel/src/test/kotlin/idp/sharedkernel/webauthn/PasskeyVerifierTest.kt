package idp.sharedkernel.webauthn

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
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.security.SecureRandom

private const val HOST = "ops.idp.test"
private const val OTHER_HOST = "acme.idp.test"
private const val CHALLENGE_BYTES = 32
private const val AHEAD_OF_ANY_AUTHENTICATOR = 1_000_000L

private fun https(host: String) = Origin("https://$host")

private fun challenge() = ByteArray(CHALLENGE_BYTES).also(SecureRandom()::nextBytes)

private class Registration(
    val attestationObject: ByteArray,
    val clientDataJson: ByteArray,
)

private class Assertion(
    val credentialId: ByteArray,
    val authenticatorData: ByteArray,
    val clientDataJson: ByteArray,
    val signature: ByteArray,
)

private class Device {
    val authenticator = NoneAttestationAuthenticator()
    private val client = ClientPlatform(https(HOST), WebAuthnAuthenticatorAdaptor(authenticator))

    fun register(
        challenge: ByteArray,
        origin: Origin = https(HOST),
        algorithm: COSEAlgorithmIdentifier = COSEAlgorithmIdentifier.ES256,
    ): Registration {
        client.origin = origin
        val credential =
            client.create(
                PublicKeyCredentialCreationOptions(
                    PublicKeyCredentialRpEntity(HOST, "ops"),
                    PublicKeyCredentialUserEntity(challenge(), "operator", "Operator"),
                    DefaultChallenge(challenge),
                    listOf(PublicKeyCredentialParameters(PublicKeyCredentialType.PUBLIC_KEY, algorithm)),
                    null,
                    null,
                    AuthenticatorSelectionCriteria(null, ResidentKeyRequirement.REQUIRED, UserVerificationRequirement.REQUIRED),
                    AttestationConveyancePreference.NONE,
                    null,
                ),
            )
        val response = credential.response.shouldNotBeNull()
        return Registration(response.attestationObject.shouldNotBeNull(), response.clientDataJSON.shouldNotBeNull())
    }

    fun assert(
        challenge: ByteArray,
        origin: Origin = https(HOST),
    ): Assertion {
        client.origin = origin
        val options =
            PublicKeyCredentialRequestOptions(DefaultChallenge(challenge), null, HOST, null, UserVerificationRequirement.REQUIRED, null)
        val credential = client.get(options)
        val response = credential.response.shouldNotBeNull()
        return Assertion(
            credential.rawId.shouldNotBeNull(),
            response.authenticatorData.shouldNotBeNull(),
            response.clientDataJSON.shouldNotBeNull(),
            response.signature.shouldNotBeNull(),
        )
    }
}

private fun PasskeyVerifier.register(
    device: Device,
    challenge: ByteArray = challenge(),
): VerifiedRegistration = verifyRegistration(device.register(challenge), challenge).shouldNotBeNull()

private fun PasskeyVerifier.verifyRegistration(
    registration: Registration,
    challenge: ByteArray,
    host: String = HOST,
) = verifyRegistration(registration.attestationObject, registration.clientDataJson, challenge, host)

private fun PasskeyVerifier.verify(
    stored: VerifiedRegistration,
    assertion: Assertion,
    challenge: ByteArray,
    signCount: Long = stored.signCount,
    host: String = HOST,
) = verifyAssertion(
    stored.credentialId,
    stored.attestedCredentialData,
    signCount,
    stored.backupEligible,
    stored.backedUp,
    assertion.authenticatorData,
    assertion.clientDataJson,
    assertion.signature,
    challenge,
    host,
)

private fun ByteArray.tampered(): ByteArray = copyOf().also { it[it.lastIndex] = (it.last() + 1).toByte() }

class PasskeyVerifierTest :
    FunSpec({
        val verifier = PasskeyVerifier()

        test("the algorithms are ES256, EdDSA and RS256") {
            verifier.algorithms shouldBe listOf(-7L, -8L, -257L)
        }

        test("the challenge is read from the client data before anything is verified") {
            val challenge = challenge()

            verifier.challengeOf(Device().register(challenge).clientDataJson) shouldBe challenge
        }

        test("client data that is no JSON has no challenge") {
            verifier.challengeOf("not json".toByteArray()).shouldBeNull()
        }

        context("a registration") {
            test("is verified and returns the credential with its counter and backup flags") {
                val device = Device()
                val challenge = challenge()
                val registration = device.register(challenge)

                val verified = verifier.verifyRegistration(registration, challenge).shouldNotBeNull()

                verified.credentialId shouldBe device.assert(challenge()).credentialId
                verified.attestedCredentialData.isNotEmpty() shouldBe true
                verified.signCount shouldBe 1L
                verified.backupEligible shouldBe false
                verified.backedUp shouldBe false
            }

            test("from another origin is refused") {
                val challenge = challenge()

                verifier.verifyRegistration(Device().register(challenge, https(OTHER_HOST)), challenge).shouldBeNull()
            }

            test("for another relying party is refused") {
                val challenge = challenge()

                verifier.verifyRegistration(Device().register(challenge), challenge, OTHER_HOST).shouldBeNull()
            }

            test("with another challenge is refused") {
                verifier.verifyRegistration(Device().register(challenge()), challenge()).shouldBeNull()
            }

            test("with an algorithm outside the list is refused") {
                val challenge = challenge()
                val registration = Device().register(challenge, algorithm = COSEAlgorithmIdentifier.PS256)

                verifier.verifyRegistration(registration, challenge).shouldBeNull()
            }

            test("with a garbled attestation object is refused") {
                val challenge = challenge()
                val registration = Device().register(challenge)

                verifier
                    .verifyRegistration(registration.attestationObject.copyOf(3), registration.clientDataJson, challenge, HOST)
                    .shouldBeNull()
            }
        }

        context("an assertion") {
            test("is verified and returns the new counter") {
                val device = Device()
                val stored = verifier.register(device)
                val challenge = challenge()

                val check = verifier.verify(stored, device.assert(challenge), challenge)

                check.shouldBeInstanceOf<AssertionCheck.Passed>()
                (check.signCount > stored.signCount) shouldBe true
                check.backedUp shouldBe false
            }

            test("from another origin fails") {
                val device = Device()
                val stored = verifier.register(device)
                val challenge = challenge()

                verifier.verify(stored, device.assert(challenge, https(OTHER_HOST)), challenge) shouldBe AssertionCheck.Failed
            }

            test("for another relying party fails") {
                val device = Device()
                val stored = verifier.register(device)
                val challenge = challenge()

                verifier.verify(stored, device.assert(challenge), challenge, host = OTHER_HOST) shouldBe AssertionCheck.Failed
            }

            test("with another challenge fails") {
                val device = Device()
                val stored = verifier.register(device)

                verifier.verify(stored, device.assert(challenge()), challenge()) shouldBe AssertionCheck.Failed
            }

            test("with a bad signature fails") {
                val device = Device()
                val stored = verifier.register(device)
                val challenge = challenge()
                val assertion = device.assert(challenge)
                val forged =
                    Assertion(assertion.credentialId, assertion.authenticatorData, assertion.clientDataJson, assertion.signature.tampered())

                verifier.verify(stored, forged, challenge) shouldBe AssertionCheck.Failed
            }

            test("signed by another passkey fails") {
                val stored = verifier.register(Device())
                val challenge = challenge()

                verifier.verify(stored, Device().apply { verifier.register(this) }.assert(challenge), challenge) shouldBe
                    AssertionCheck.Failed
            }

            test("with a counter behind the stored one is a regression") {
                val device = Device()
                val stored = verifier.register(device)
                val challenge = challenge()

                verifier.verify(stored, device.assert(challenge), challenge, AHEAD_OF_ANY_AUTHENTICATOR) shouldBe
                    AssertionCheck.CounterRegressed
            }

            test("with garbled authenticator data fails") {
                val device = Device()
                val stored = verifier.register(device)
                val challenge = challenge()
                val assertion = device.assert(challenge)
                val garbled =
                    Assertion(assertion.credentialId, assertion.authenticatorData.copyOf(3), assertion.clientDataJson, assertion.signature)

                verifier.verify(stored, garbled, challenge) shouldBe AssertionCheck.Failed
            }
        }
    })

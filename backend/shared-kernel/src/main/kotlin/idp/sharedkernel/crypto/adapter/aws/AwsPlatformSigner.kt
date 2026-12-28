package idp.sharedkernel.crypto.adapter.aws

import idp.sharedkernel.crypto.P256PublicKey
import idp.sharedkernel.crypto.PlatformSigner
import idp.sharedkernel.crypto.UnsuitableKeyException
import idp.sharedkernel.crypto.joseSignature
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider
import software.amazon.awssdk.core.SdkBytes
import software.amazon.awssdk.services.kms.KmsClient
import software.amazon.awssdk.services.kms.model.MessageType
import software.amazon.awssdk.services.kms.model.SigningAlgorithmSpec
import java.net.URI

class AwsPlatformSigner(
    private val kms: KmsClient,
) : PlatformSigner {
    override fun sign(
        keyUri: String,
        message: ByteArray,
    ): ByteArray =
        guarded(keyUri) {
            val signed =
                kms.sign {
                    it
                        .keyId(arnOf(keyUri))
                        .message(SdkBytes.fromByteArray(message))
                        .messageType(MessageType.RAW)
                        .signingAlgorithm(SigningAlgorithmSpec.ECDSA_SHA_256)
                }
            joseSignature(signed.signature().asByteArray())
        }

    override fun publicKey(keyUri: String): P256PublicKey =
        guarded(keyUri) {
            val spki = kms.getPublicKey { it.keyId(arnOf(keyUri)) }.publicKey().asByteArray()
            P256PublicKey.ofOrNull(spki) ?: throw UnsuitableKeyException(keyUri)
        }

    companion object {
        /** Credentials come from the task role. The signature holds no SDK type, so code outside this package can call it. */
        fun create(region: String): AwsPlatformSigner = create(region, endpoint = null, credentials = null)

        /** The AWS SDK stays inside this package, so callers cannot build the client themselves. */
        fun create(
            region: String,
            endpoint: URI?,
            credentials: AwsCredentialsProvider?,
        ): AwsPlatformSigner = AwsPlatformSigner(kmsClient(region, endpoint, credentials))
    }
}

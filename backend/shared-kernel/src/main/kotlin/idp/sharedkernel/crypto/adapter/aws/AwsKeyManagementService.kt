package idp.sharedkernel.crypto.adapter.aws

import idp.sharedkernel.crypto.KeyManagementService
import idp.sharedkernel.crypto.KeyNotFoundException
import idp.sharedkernel.crypto.requireKeyAlias
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider
import software.amazon.awssdk.core.SdkBytes
import software.amazon.awssdk.services.kms.KmsClient
import software.amazon.awssdk.services.kms.model.AlreadyExistsException
import software.amazon.awssdk.services.kms.model.NotFoundException
import java.net.URI

private const val ALIAS_PREFIX = "alias/"
private const val DELETION_WINDOW_DAYS = 7

/** KMS keeps every backing key, so a rotation needs no rewrap. */
private const val ROTATION_DAYS = 365

/** The policy comes with every `CreateKey`: tenant KEKs appear at runtime, so Terraform cannot attach it. */
class AwsKeyManagementService(
    private val kms: KmsClient,
    private val keyPolicy: String,
) : KeyManagementService {
    override fun createKey(alias: String): String =
        guarded(alias) {
            val name = ALIAS_PREFIX + requireKeyAlias(alias)
            AWS_KEY_PREFIX + (findByAlias(name) ?: createWithAlias(name))
        }

    override fun wrap(
        kekUri: String,
        plaintext: ByteArray,
    ): ByteArray =
        guarded(kekUri) {
            kms
                .encrypt { it.keyId(arnOf(kekUri)).plaintext(SdkBytes.fromByteArray(plaintext)) }
                .ciphertextBlob()
                .asByteArray()
        }

    override fun unwrap(
        kekUri: String,
        wrapped: ByteArray,
    ): ByteArray =
        guarded(kekUri) {
            kms
                .decrypt { it.keyId(arnOf(kekUri)).ciphertextBlob(SdkBytes.fromByteArray(wrapped)) }
                .plaintext()
                .asByteArray()
        }

    override fun destroy(kekUri: String) {
        val arn = arnOf(kekUri)
        try {
            guarded(kekUri) {
                kms.listAliases { it.keyId(arn) }.aliases().forEach { alias ->
                    kms.deleteAlias { it.aliasName(alias.aliasName()) }
                }
                kms.scheduleKeyDeletion { it.keyId(arn).pendingWindowInDays(DELETION_WINDOW_DAYS) }
            }
        } catch (_: KeyNotFoundException) {
            return
        }
    }

    private fun findByAlias(name: String): String? =
        try {
            kms.describeKey { it.keyId(name) }.keyMetadata().arn()
        } catch (_: NotFoundException) {
            null
        }

    /** A key becomes multi-Region only at its creation, and without that no other region could ever open a copied backup. */
    private fun createWithAlias(name: String): String {
        val arn = kms.createKey { it.policy(keyPolicy).description(name).multiRegion(true) }.keyMetadata().arn()
        kms.enableKeyRotation { it.keyId(arn).rotationPeriodInDays(ROTATION_DAYS) }
        return try {
            kms.createAlias { it.aliasName(name).targetKeyId(arn) }
            arn
        } catch (_: AlreadyExistsException) {
            kms.scheduleKeyDeletion { it.keyId(arn).pendingWindowInDays(DELETION_WINDOW_DAYS) }
            kms.describeKey { it.keyId(name) }.keyMetadata().arn()
        }
    }

    companion object {
        /** Credentials come from the task role. The signature holds no SDK type, so code outside this package can call it. */
        fun create(
            region: String,
            keyPolicy: String,
        ): AwsKeyManagementService = create(region, keyPolicy, endpoint = null, credentials = null)

        /** The AWS SDK stays inside this package, so callers cannot build the client themselves. */
        fun create(
            region: String,
            keyPolicy: String,
            endpoint: URI?,
            credentials: AwsCredentialsProvider?,
        ): AwsKeyManagementService = AwsKeyManagementService(kmsClient(region, endpoint, credentials), keyPolicy)
    }
}

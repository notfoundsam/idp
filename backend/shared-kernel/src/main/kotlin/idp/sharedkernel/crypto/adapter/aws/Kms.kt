package idp.sharedkernel.crypto.adapter.aws

import idp.sharedkernel.crypto.KeyManagementUnavailableException
import idp.sharedkernel.crypto.KeyNotFoundException
import idp.sharedkernel.crypto.WrongKeyException
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.kms.KmsClient
import software.amazon.awssdk.services.kms.model.IncorrectKeyException
import software.amazon.awssdk.services.kms.model.InvalidCiphertextException
import software.amazon.awssdk.services.kms.model.KmsInvalidStateException
import software.amazon.awssdk.services.kms.model.NotFoundException
import java.net.URI
import java.time.Duration

internal const val AWS_KEY_PREFIX = "aws-kms://"
private val CALL_TIMEOUT: Duration = Duration.ofSeconds(10)
private val ATTEMPT_TIMEOUT: Duration = Duration.ofSeconds(3)

internal fun arnOf(keyUri: String): String {
    require(keyUri.startsWith(AWS_KEY_PREFIX)) { "Not an AWS KMS key: $keyUri" }
    return keyUri.removePrefix(AWS_KEY_PREFIX)
}

/** Without [credentials] those of the task role. */
internal fun kmsClient(
    region: String,
    endpoint: URI?,
    credentials: AwsCredentialsProvider?,
): KmsClient =
    KmsClient
        .builder()
        .region(Region.of(region))
        .overrideConfiguration { it.apiCallTimeout(CALL_TIMEOUT).apiCallAttemptTimeout(ATTEMPT_TIMEOUT) }
        .apply {
            endpoint?.let { endpointOverride(it) }
            credentials?.let { credentialsProvider(it) }
        }.build()

internal inline fun <T> guarded(
    key: String,
    call: () -> T,
): T =
    try {
        call()
    } catch (e: NotFoundException) {
        throw KeyNotFoundException(key, e)
    } catch (e: KmsInvalidStateException) {
        throw KeyNotFoundException(key, e)
    } catch (e: IncorrectKeyException) {
        throw WrongKeyException(key, e)
    } catch (e: InvalidCiphertextException) {
        throw WrongKeyException(key, e)
    } catch (e: SdkException) {
        throw KeyManagementUnavailableException("AWS KMS call failed", e)
    }

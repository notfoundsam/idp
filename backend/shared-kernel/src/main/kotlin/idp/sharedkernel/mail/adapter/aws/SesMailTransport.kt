package idp.sharedkernel.mail.adapter.aws

import idp.sharedkernel.mail.MailTransport
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider
import software.amazon.awssdk.awscore.retry.AwsRetryStrategy
import software.amazon.awssdk.core.SdkBytes
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.sesv2.SesV2Client
import java.net.URI
import java.time.Duration

/** A send holds a tenant transaction. */
private val CALL_TIMEOUT: Duration = Duration.ofSeconds(10)

class SesMailTransport(
    private val ses: SesV2Client,
) : MailTransport {
    override fun send(
        from: String,
        to: List<String>,
        message: ByteArray,
    ) {
        ses.sendEmail { request ->
            request
                .fromEmailAddress(from)
                .destination { it.toAddresses(to) }
                .content { content -> content.raw { it.data(SdkBytes.fromByteArray(message)) } }
        }
    }

    companion object {
        /** Credentials come from the task role. The signature holds no SDK type, so code outside this package can call it. */
        fun create(region: String): SesMailTransport = create(region, endpoint = null, credentials = null)

        /** No retries by the SDK: SES may have taken a message whose answer was lost, and the outbox retries on its own schedule. */
        fun create(
            region: String,
            endpoint: URI?,
            credentials: AwsCredentialsProvider?,
            timeout: Duration = CALL_TIMEOUT,
        ): SesMailTransport {
            val client =
                SesV2Client
                    .builder()
                    .region(Region.of(region))
                    .overrideConfiguration { it.apiCallTimeout(timeout).retryStrategy(AwsRetryStrategy.doNotRetry()) }
                    .apply {
                        endpoint?.let { endpointOverride(it) }
                        credentials?.let { credentialsProvider(it) }
                    }.build()
            return SesMailTransport(client)
        }
    }
}

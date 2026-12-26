package idp.sharedkernel.persistence.adapter.aws

import idp.sharedkernel.persistence.DatabaseTokens
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.rds.RdsUtilities

/** Signs each token here with the credentials of the task role. No call leaves the task, so a login does not depend on another service. */
class RdsTokens(
    private val utilities: RdsUtilities,
) : DatabaseTokens {
    override fun token(
        host: String,
        port: Int,
        user: String,
    ): String = utilities.generateAuthenticationToken { it.hostname(host).port(port).username(user) }

    companion object {
        /** The signature holds no SDK type, so code outside this package can call it. */
        fun create(region: String): RdsTokens = create(region, DefaultCredentialsProvider.builder().build())

        fun create(
            region: String,
            credentials: AwsCredentialsProvider,
        ): RdsTokens =
            RdsTokens(
                RdsUtilities
                    .builder()
                    .region(Region.of(region))
                    .credentialsProvider(credentials)
                    .build(),
            )
    }
}

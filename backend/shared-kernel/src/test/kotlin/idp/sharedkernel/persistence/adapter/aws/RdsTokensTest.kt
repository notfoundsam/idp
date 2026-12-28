package idp.sharedkernel.persistence.adapter.aws

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.ints.shouldBeInRange
import io.kotest.matchers.maps.shouldContainAll
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import java.net.URI
import java.net.URLDecoder

private const val HOST = "idp-test.cluster-abcdefghijkl.eu-central-1.rds.amazonaws.com"
private const val SECRET = "task-role-secret"

class RdsTokensTest :
    StringSpec({
        val tokens = RdsTokens.create("eu-central-1", StaticCredentialsProvider.create(AwsBasicCredentials.create("key", SECRET)))

        "a token names the host, the port and the user, is signed for the region and lives 15 minutes" {
            val token = tokens.token(HOST, 5432, "app_runtime")

            token shouldStartWith "$HOST:5432/?"
            val parameters =
                URI("https://$token")
                    .rawQuery
                    .split("&")
                    .associate { it.substringBefore("=") to URLDecoder.decode(it.substringAfter("="), Charsets.UTF_8) }
            parameters shouldContainAll mapOf("Action" to "connect", "DBUser" to "app_runtime")
            // The SDK reads the clock twice, and a second that ends in between is missing.
            parameters.getValue("X-Amz-Expires").toInt() shouldBeInRange 899..900
            parameters.getValue("X-Amz-Credential").split("/").drop(2) shouldBe listOf("eu-central-1", "rds-db", "aws4_request")
            token shouldNotContain SECRET
        }
    })

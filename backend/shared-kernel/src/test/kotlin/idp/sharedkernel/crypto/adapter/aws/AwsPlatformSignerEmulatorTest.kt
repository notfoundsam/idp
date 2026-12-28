package idp.sharedkernel.crypto.adapter.aws

import idp.sharedkernel.crypto.platformSignerContract
import idp.sharedkernel.testing.TestAwsEmulator
import io.kotest.core.spec.style.FunSpec
import software.amazon.awssdk.regions.Region
import software.amazon.awssdk.services.kms.KmsClient
import software.amazon.awssdk.services.kms.model.KeySpec
import software.amazon.awssdk.services.kms.model.KeyUsageType
import java.net.URI
import java.util.UUID

private const val REGION = "eu-west-1"

private fun aws(endpoint: URI = TestAwsEmulator.endpoint) = AwsPlatformSigner.create(REGION, endpoint, TestAwsEmulator.credentials)

private fun newKey(spec: KeySpec): String =
    KmsClient
        .builder()
        .region(Region.of(REGION))
        .endpointOverride(TestAwsEmulator.endpoint)
        .credentialsProvider(TestAwsEmulator.credentials)
        .build()
        .use { kms ->
            val key = kms.createKey { it.keySpec(spec).keyUsage(KeyUsageType.SIGN_VERIFY).multiRegion(true) }
            "aws-kms://${key.keyMetadata().arn()}"
        }

class AwsPlatformSignerEmulatorTest :
    FunSpec({
        include(
            platformSignerContract(
                signer = ::aws,
                newKey = { newKey(KeySpec.ECC_NIST_P256) },
                wrongKey = { newKey(KeySpec.ECC_NIST_P384) },
                unknownKey = { "aws-kms://arn:aws:kms:$REGION:000000000000:key/${UUID.randomUUID()}" },
                unreachable = { aws(URI("http://127.0.0.1:1")) },
            ),
        )
    })

package idp.sharedkernel.security.adapter.aws

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class AwsCallerIdentityTest :
    FunSpec({
        test("every run of a task role gets the same name, without the session that ECS names after the task") {
            val first = withoutSession("arn:aws:sts::123456789012:assumed-role/idp-production-cli/0123456789abcdef0123456789abcdef")
            val second = withoutSession("arn:aws:sts::123456789012:assumed-role/idp-production-cli/fedcba9876543210fedcba9876543210")

            first shouldBe "arn:aws:sts::123456789012:assumed-role/idp-production-cli"
            second shouldBe first
        }

        test("keeps the partition and the account") {
            withoutSession("arn:aws-cn:sts::210987654321:assumed-role/cli/task") shouldBe "arn:aws-cn:sts::210987654321:assumed-role/cli"
        }

        test("leaves a name without a session as it is") {
            listOf(
                "arn:aws:iam::123456789012:user/alice",
                "arn:aws:iam::123456789012:root",
                "arn:aws:sts::123456789012:federated-user/alice",
                "arn:aws:sts::123456789012:assumed-role/cli",
            ).forEach { withoutSession(it) shouldBe it }
        }
    })

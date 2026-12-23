package idp.operators.application

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.Duration

class ApprovalRulesTest :
    FunSpec({
        test("takes one approval, a cap one above it and no cooldown") {
            ApprovalRules(1, 2, Duration.ZERO).run {
                requiredApprovals shouldBe 1
                maxApprovers shouldBe 2
                grantCooldown shouldBe Duration.ZERO
            }
        }

        test("refuses fewer than one approval") {
            shouldThrow<IllegalArgumentException> { ApprovalRules(0, 5, Duration.ZERO) }.message shouldBe
                "idp.ops.required-approvals must be at least 1, not 0"
        }

        test("refuses a cap below the approvals and one more") {
            shouldThrow<IllegalArgumentException> { ApprovalRules(3, 3, Duration.ZERO) }.message shouldBe
                "idp.ops.max-approvers must be at least idp.ops.required-approvals + 1, 4, not 3"
        }

        test("refuses a negative cooldown") {
            shouldThrow<IllegalArgumentException> { ApprovalRules(1, 2, Duration.ofSeconds(-1)) }.message shouldBe
                "idp.ops.approver-grant-cooldown must not be negative, not PT-1S"
        }
    })

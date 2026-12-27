package idp.operators.domain

import idp.sharedkernel.approval.ChangeStatus
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.time.Instant
import java.util.UUID

private val NOW: Instant = Instant.parse("2026-12-22T10:00:00Z")
private val AUTHOR: UUID = UUID.randomUUID()
private val TARGET: UUID = UUID.randomUUID()
private val FIRST: UUID = UUID.randomUUID()
private val SECOND: UUID = UUID.randomUUID()

private fun removal() = OperatorChange.remove(AUTHOR, TARGET, NOW)

class OperatorChangeTest :
    FunSpec({
        context("an added operator") {
            test("is pending, with a checked display name and a lowercased address") {
                val change = OperatorChange.add(AUTHOR, " Ada Lovelace ", "Ada@Ops.Test", NOW)

                change.kind shouldBe OperatorChangeKind.ADD
                change.status shouldBe ChangeStatus.PENDING
                change.displayName shouldBe "Ada Lovelace"
                change.email shouldBe "ada@ops.test"
                change.targetOperatorId.shouldBeNull()
                change.author shouldBe AUTHOR
                change.version shouldBe 0
            }

            test("is refused with a bad display name or address") {
                shouldThrow<InvalidOperator> { OperatorChange.add(AUTHOR, " ", "ada@ops.test", NOW) }
                shouldThrow<InvalidOperator> { OperatorChange.add(AUTHOR, "Ada", "not an address", NOW) }
            }
        }

        test("a re-enrolment and a removal name their target") {
            OperatorChange.reenrol(AUTHOR, TARGET, NOW).run {
                kind shouldBe OperatorChangeKind.REENROL
                targetOperatorId shouldBe TARGET
                email.shouldBeNull()
            }
            removal().kind shouldBe OperatorChangeKind.REMOVE
            OperatorChange.grantApprover(AUTHOR, TARGET, NOW).targetOperatorId shouldBe TARGET
            OperatorChange.revokeApprover(AUTHOR, TARGET, NOW).kind shouldBe OperatorChangeKind.REVOKE_APPROVER
        }

        context("the approvals a change needs") {
            val approvers = listOf(AUTHOR, TARGET, FIRST, SECOND)

            test("a new approver needs every active approver but its author and its target") {
                OperatorChange.grantApprover(AUTHOR, TARGET, NOW).requiredApprovals(1, approvers) shouldBe 2
                OperatorChange.grantApprover(FIRST, TARGET, NOW).requiredApprovals(1, approvers) shouldBe 2
                OperatorChange.grantApprover(FIRST, UUID.randomUUID(), NOW).requiredApprovals(1, approvers) shouldBe 3
            }

            test("a new approver never needs fewer than the setting") {
                OperatorChange.grantApprover(AUTHOR, TARGET, NOW).requiredApprovals(3, approvers) shouldBe 3
                OperatorChange.grantApprover(AUTHOR, TARGET, NOW).requiredApprovals(2, emptyList()) shouldBe 2
            }

            test("every other change needs the setting alone, however many approvers there are") {
                listOf(
                    removal(),
                    OperatorChange.reenrol(AUTHOR, TARGET, NOW),
                    OperatorChange.revokeApprover(AUTHOR, TARGET, NOW),
                    OperatorChange.add(AUTHOR, "Ada", "ada@ops.test", NOW),
                ).forEach { it.requiredApprovals(1, approvers + List(5) { UUID.randomUUID() }) shouldBe 1 }
            }
        }
    })

package idp.operators.domain

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.time.Instant
import java.util.UUID

private val NOW: Instant = Instant.parse("2026-12-22T10:00:00Z")
private val LATER: Instant = NOW.plusSeconds(60)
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
                change.status shouldBe OperatorChangeStatus.PENDING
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
        }

        context("approving") {
            test("adds approvals until the required number, then applies") {
                val change = removal()

                change.approve(FIRST, 2, NOW) shouldBe ApprovalOutcome.ADDED
                change.status shouldBe OperatorChangeStatus.PENDING
                change.approve(SECOND, 2, LATER) shouldBe ApprovalOutcome.ADDED_AND_APPLIES

                change.status shouldBe OperatorChangeStatus.APPROVED
                change.decidedBy shouldBe SECOND
                change.decidedAt shouldBe LATER
                change.approvals shouldContainExactly listOf(ChangeApproval(FIRST, NOW), ChangeApproval(SECOND, LATER))
            }

            test("is refused to the author and to the target") {
                val change = removal()

                shouldThrow<ForbiddenOperatorChange> { change.approve(AUTHOR, 1, NOW) }.message shouldBe
                    "The author of change ${change.id} cannot approve it"
                shouldThrow<ForbiddenOperatorChange> { change.approve(TARGET, 1, NOW) }.message shouldBe
                    "The target of change ${change.id} cannot approve it"
                change.approvals.size shouldBe 0
            }

            test("refuses a second approval by the same operator while more are needed") {
                val change = removal().apply { approve(FIRST, 2, NOW) }

                shouldThrow<ForbiddenOperatorChange> { change.approve(FIRST, 2, LATER) }
                change.approvals.size shouldBe 1
            }

            test("applies on a repeated approval once the required number was lowered") {
                val change = removal().apply { approve(FIRST, 2, NOW) }

                change.approve(FIRST, 1, LATER) shouldBe ApprovalOutcome.REPEAT_APPLIES

                change.status shouldBe OperatorChangeStatus.APPROVED
                change.approvals.size shouldBe 1
            }

            test("is refused once the change is decided") {
                val change = removal().apply { approve(FIRST, 1, NOW) }

                shouldThrow<ForbiddenOperatorChange> { change.approve(SECOND, 1, LATER) }.message shouldBe
                    "Change ${change.id} is already APPROVED"
            }

            test("needs at least one approval") {
                shouldThrow<IllegalArgumentException> { removal().approve(FIRST, 0, NOW) }
            }
        }

        context("rejecting") {
            test("keeps the trimmed reason") {
                val change = removal()

                change.reject(FIRST, " not this one ", NOW)

                change.status shouldBe OperatorChangeStatus.REJECTED
                change.reason shouldBe "not this one"
                change.decidedBy shouldBe FIRST
            }

            test("is refused to the author and to the target, who could keep its own removal off") {
                shouldThrow<ForbiddenOperatorChange> { removal().reject(AUTHOR, "no", NOW) }
                shouldThrow<ForbiddenOperatorChange> { removal().reject(TARGET, "no", NOW) }
            }

            test("needs a reason of 1 to 500 characters") {
                shouldThrow<InvalidOperatorChange> { removal().reject(FIRST, "  ", NOW) }
                shouldThrow<InvalidOperatorChange> { removal().reject(FIRST, "x".repeat(501), NOW) }
                removal().reject(FIRST, "x".repeat(500), NOW)
            }
        }

        context("cancelling") {
            test("is for the author alone") {
                val change = removal()

                shouldThrow<ForbiddenOperatorChange> { change.cancel(FIRST, NOW) }
                shouldThrow<ForbiddenOperatorChange> { change.cancel(TARGET, NOW) }
                change.cancel(AUTHOR, NOW)

                change.status shouldBe OperatorChangeStatus.CANCELLED
                change.decidedBy shouldBe AUTHOR
            }

            test("is refused once the change is decided") {
                val change = removal().apply { reject(FIRST, "no", NOW) }

                shouldThrow<ForbiddenOperatorChange> { change.cancel(AUTHOR, LATER) }
            }
        }
    })

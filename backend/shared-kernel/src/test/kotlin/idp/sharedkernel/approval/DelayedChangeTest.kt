package idp.sharedkernel.approval

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.time.Duration
import java.time.Instant
import java.util.UUID

private val NOW: Instant = Instant.parse("2026-12-22T10:00:00Z")
private val LATER: Instant = NOW.plusSeconds(60)
private val DELAY: Duration = Duration.ofHours(24)
private val AUTHOR: UUID = UUID.randomUUID()
private val TARGET: UUID = UUID.randomUUID()
private val FIRST: UUID = UUID.randomUUID()
private val SECOND: UUID = UUID.randomUUID()

private val ALL: (ChangeApproval) -> Boolean = { true }

private class Change(
    target: UUID?,
) : DelayedChange(UUID.randomUUID(), AUTHOR, target, NOW, version = 0, ChangeProgress())

private fun removal() = Change(TARGET)

class DelayedChangeTest :
    FunSpec({
        test("a change about no operator is refused to its author alone") {
            val change = Change(target = null)

            shouldThrow<ForbiddenChange> { change.approve(AUTHOR, 1, NOW, DELAY, ALL) }
            change.approve(TARGET, 1, NOW, DELAY, ALL) shouldBe ApprovalOutcome.ADDED_AND_SCHEDULES
            change.veto(TARGET, "no", LATER)

            change.status shouldBe ChangeStatus.VETOED
        }

        context("approving") {
            test("adds approvals until the required number, then schedules the change for the delay later") {
                val change = removal()

                change.approve(FIRST, 2, NOW, DELAY, ALL) shouldBe ApprovalOutcome.ADDED
                change.status shouldBe ChangeStatus.PENDING
                change.effectiveAt.shouldBeNull()
                change.approve(SECOND, 2, LATER, DELAY, ALL) shouldBe ApprovalOutcome.ADDED_AND_SCHEDULES

                change.status shouldBe ChangeStatus.SCHEDULED
                change.decidedBy shouldBe SECOND
                change.decidedAt shouldBe LATER
                change.effectiveAt shouldBe LATER.plus(DELAY)
                change.approvals shouldContainExactly listOf(ChangeApproval(FIRST, NOW), ChangeApproval(SECOND, LATER))
            }

            test("is refused to the author and to the target") {
                val change = removal()

                shouldThrow<ForbiddenChange> { change.approve(AUTHOR, 1, NOW, DELAY, ALL) }.message shouldBe
                    "The author of change ${change.id} cannot approve it"
                shouldThrow<ForbiddenChange> { change.approve(TARGET, 1, NOW, DELAY, ALL) }.message shouldBe
                    "The target of change ${change.id} cannot approve it"
                change.approvals.size shouldBe 0
            }

            test("refuses a second approval by the same operator while more are needed") {
                val change = removal().apply { approve(FIRST, 2, NOW, DELAY, ALL) }

                shouldThrow<ForbiddenChange> { change.approve(FIRST, 2, LATER, DELAY, ALL) }
                change.approvals.size shouldBe 1
            }

            test("schedules on a repeated approval once the required number was lowered") {
                val change = removal().apply { approve(FIRST, 2, NOW, DELAY, ALL) }

                change.approve(FIRST, 1, LATER, DELAY, ALL) shouldBe ApprovalOutcome.REPEAT_SCHEDULES

                change.status shouldBe ChangeStatus.SCHEDULED
                change.approvals.size shouldBe 1
            }

            test("is refused once the change is scheduled") {
                val change = removal().apply { approve(FIRST, 1, NOW, DELAY, ALL) }

                shouldThrow<ForbiddenChange> { change.approve(SECOND, 1, LATER, DELAY, ALL) }.message shouldBe
                    "Change ${change.id} is already SCHEDULED"
            }

            test("counts only approvals that still count, so a void one leaves the change short") {
                val change = removal().apply { approve(FIRST, 2, NOW, DELAY, ALL) }
                val firstLeft: (ChangeApproval) -> Boolean = { it.operatorId != FIRST }

                change.approve(SECOND, 2, LATER, DELAY, firstLeft) shouldBe ApprovalOutcome.ADDED

                change.status shouldBe ChangeStatus.PENDING
                change.counted(firstLeft) shouldBe 1
                change.counted(ALL) shouldBe 2
            }

            test("counts the approver itself even if the caller left it out") {
                val change = removal()

                change.approve(FIRST, 1, NOW, DELAY) { false } shouldBe ApprovalOutcome.ADDED_AND_SCHEDULES
            }

            test("refuses a repeated approval while void ones leave the change short") {
                val change = removal().apply { approve(FIRST, 3, NOW, DELAY, ALL) }.apply { approve(SECOND, 3, NOW, DELAY, ALL) }

                shouldThrow<ForbiddenChange> { change.approve(SECOND, 2, LATER, DELAY) { it.operatorId != FIRST } }
                change.status shouldBe ChangeStatus.PENDING
            }

            test("lets an approver whose approval went void approve again, in place of the old approval") {
                val change = removal().apply { approve(FIRST, 3, NOW, DELAY, ALL) }.apply { approve(SECOND, 3, NOW, DELAY, ALL) }
                val voidBefore: (ChangeApproval) -> Boolean = { it.approvedAt.isAfter(NOW) }

                change.approve(FIRST, 2, LATER, DELAY, voidBefore) shouldBe ApprovalOutcome.ADDED

                change.approvals shouldContainExactly listOf(ChangeApproval(SECOND, NOW), ChangeApproval(FIRST, LATER))
                change.counted(voidBefore) shouldBe 1
                change.status shouldBe ChangeStatus.PENDING
                shouldThrow<ForbiddenChange> { change.approve(FIRST, 2, LATER, DELAY, voidBefore) }
            }

            test("needs at least one approval") {
                shouldThrow<IllegalArgumentException> { removal().approve(FIRST, 0, NOW, DELAY, ALL) }
            }
        }

        context("a scheduled change") {
            fun scheduled() = removal().apply { approve(FIRST, 1, NOW, DELAY, ALL) }

            test("is due only from its effective time on") {
                val change = scheduled()

                shouldThrow<ChangeNotDue> { change.ensureDue(NOW.plus(DELAY).minusNanos(1_000)) }.message shouldBe
                    "Change ${change.id} takes effect at ${NOW.plus(DELAY)}"
                change.ensureDue(NOW.plus(DELAY))
            }

            test("takes effect, keeping who decided it and when") {
                val change = scheduled().apply { applied() }

                change.status shouldBe ChangeStatus.APPROVED
                change.decidedBy shouldBe FIRST
                change.decidedAt shouldBe NOW
                change.failure.shouldBeNull()
            }

            test("fails with the reason it no longer applies") {
                val change = scheduled().apply { fail("the operator is removed") }

                change.status shouldBe ChangeStatus.FAILED
                change.failure shouldBe "the operator is removed"
            }

            test("can be neither rejected nor cancelled, nor applied or failed twice") {
                val change = scheduled()

                shouldThrow<ForbiddenChange> { change.reject(SECOND, "no", LATER) }.message shouldBe
                    "Change ${change.id} is already SCHEDULED"
                shouldThrow<ForbiddenChange> { change.cancel(AUTHOR, LATER) }
                change.applied()
                shouldThrow<ChangeNotScheduled> { change.applied() }.message shouldBe
                    "Change ${change.id} is APPROVED, not scheduled"
                shouldThrow<ChangeNotScheduled> { change.fail("late") }
                shouldThrow<ChangeNotScheduled> { change.ensureDue(LATER) }
            }

            test("a pending change is not scheduled") {
                shouldThrow<ChangeNotScheduled> { removal().ensureDue(LATER) }
                shouldThrow<ChangeNotScheduled> { removal().applied() }
            }
        }

        context("rejecting") {
            test("keeps the trimmed reason") {
                val change = removal()

                change.reject(FIRST, " not this one ", NOW)

                change.status shouldBe ChangeStatus.REJECTED
                change.reason shouldBe "not this one"
                change.decidedBy shouldBe FIRST
            }

            test("is refused to the author and to the target, who could keep its own removal off") {
                shouldThrow<ForbiddenChange> { removal().reject(AUTHOR, "no", NOW) }
                shouldThrow<ForbiddenChange> { removal().reject(TARGET, "no", NOW) }
            }

            test("needs a reason of 1 to 500 characters") {
                shouldThrow<InvalidChange> { removal().reject(FIRST, "  ", NOW) }
                shouldThrow<InvalidChange> { removal().reject(FIRST, "x".repeat(501), NOW) }
                removal().reject(FIRST, "x".repeat(500), NOW)
            }
        }

        context("vetoing") {
            fun scheduled() = removal().apply { approve(FIRST, 1, NOW, DELAY, ALL) }

            test("stops a scheduled change with the trimmed reason, by its author or an approver alike, keeping the decision") {
                listOf(AUTHOR, FIRST, SECOND).forEach { operator ->
                    val change = scheduled()

                    change.veto(operator, " not now ", LATER)

                    change.status shouldBe ChangeStatus.VETOED
                    change.vetoedBy shouldBe operator
                    change.vetoedAt shouldBe LATER
                    change.vetoReason shouldBe "not now"
                    change.decidedBy shouldBe FIRST
                    change.decidedAt shouldBe NOW
                    change.effectiveAt shouldBe NOW.plus(DELAY)
                }
            }

            test("is refused to the target, which could keep its own removal off") {
                val change = scheduled()

                shouldThrow<ForbiddenChange> { change.veto(TARGET, "no", LATER) }.message shouldBe
                    "The target of change ${change.id} cannot veto it"
                change.status shouldBe ChangeStatus.SCHEDULED
            }

            test("is a conflict unless the change is scheduled, and a vetoed change is applied, failed or vetoed no more") {
                val pending = removal()
                shouldThrow<ChangeNotScheduled> { pending.veto(SECOND, "no", LATER) }.message shouldBe
                    "Change ${pending.id} is PENDING, not scheduled"
                shouldThrow<ChangeNotScheduled> { scheduled().apply { applied() }.veto(SECOND, "no", LATER) }
                shouldThrow<ChangeNotScheduled> { scheduled().apply { fail("gone") }.veto(SECOND, "no", LATER) }
                shouldThrow<ChangeNotScheduled> { removal().apply { reject(FIRST, "no", NOW) }.veto(SECOND, "no", LATER) }

                val vetoed = scheduled().apply { veto(SECOND, "no", LATER) }
                shouldThrow<ChangeNotScheduled> { vetoed.veto(AUTHOR, "again", LATER) }
                shouldThrow<ChangeNotScheduled> { vetoed.applied() }
                shouldThrow<ChangeNotScheduled> { vetoed.fail("late") }
                shouldThrow<ChangeNotScheduled> { vetoed.ensureDue(LATER.plus(DELAY)) }
                vetoed.vetoedBy shouldBe SECOND
            }

            test("needs a reason of 1 to 500 characters") {
                shouldThrow<InvalidChange> { scheduled().veto(SECOND, "", LATER) }
                shouldThrow<InvalidChange> { scheduled().veto(SECOND, "  ", LATER) }
                shouldThrow<InvalidChange> { scheduled().veto(SECOND, "x".repeat(501), LATER) }
                scheduled().apply { veto(SECOND, " ${"x".repeat(500)} ", LATER) }.vetoReason shouldBe "x".repeat(500)
            }
        }

        context("cancelling") {
            test("is for the author alone") {
                val change = removal()

                shouldThrow<ForbiddenChange> { change.cancel(FIRST, NOW) }
                shouldThrow<ForbiddenChange> { change.cancel(TARGET, NOW) }
                change.cancel(AUTHOR, NOW)

                change.status shouldBe ChangeStatus.CANCELLED
                change.decidedBy shouldBe AUTHOR
            }

            test("is refused once the change is decided") {
                val change = removal().apply { reject(FIRST, "no", NOW) }

                shouldThrow<ForbiddenChange> { change.cancel(AUTHOR, LATER) }
            }
        }
    })

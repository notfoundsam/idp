package idp.outbound.domain

import idp.identity.application.UserStanding
import idp.outbound.application.ProvisioningProblem
import io.kotest.core.spec.style.FunSpec
import io.kotest.datatest.withData
import io.kotest.matchers.shouldBe
import java.util.UUID

private val USER: UUID = UUID.randomUUID()
private val PRESENT = UserStanding(blocked = false, revision = 3)
private val BLOCKED = UserStanding(blocked = true, revision = 3)

private fun account(
    there: Boolean = true,
    active: Boolean = there,
    revision: Long = 3,
    problem: ProvisioningProblem? = null,
    step: Step? = null,
    userId: UUID = USER,
) = Account(userId, if (there) byteArrayOf(1) else null, active, revision, problem, step)

private class Case(
    val name: String,
    val account: Account?,
    val standing: UserStanding?,
    val access: Boolean,
    val step: Step?,
)

class WorkTest :
    FunSpec({
        context("one user") {
            withData(
                nameFn = Case::name,
                Case("comes", null, PRESENT, access = true, Step.CREATE),
                Case("is as wanted", account(), PRESENT, access = true, null),
                Case("changed", account(revision = 2), PRESENT, access = true, Step.UPDATE),
                Case("comes back", account(active = false), PRESENT, access = true, Step.UPDATE),
                Case("has no access and no account", null, PRESENT, access = false, null),
                Case("loses access", account(), PRESENT, access = false, Step.DEACTIVATE),
                Case("is blocked", account(), BLOCKED, access = true, Step.DEACTIVATE),
                Case("is blocked before there was an account", null, BLOCKED, access = true, null),
                Case("stays out", account(active = false), PRESENT, access = false, null),
                Case("changes while out", account(active = false, revision = 1), BLOCKED, access = true, null),
                Case("is erased", account(), null, access = false, Step.DELETE),
                Case("is erased after they were out", account(active = false), null, access = false, Step.DELETE),
                Case("is erased and never had an account", account(there = false), null, access = false, Step.FORGET),
                Case("is erased and unknown here", null, null, access = false, null),
                Case(
                    "was not created for now",
                    account(there = false, problem = ProvisioningProblem.SERVER_ERROR, step = Step.CREATE),
                    PRESENT,
                    access = true,
                    Step.CREATE,
                ),
                Case(
                    "was refused",
                    account(there = false, problem = ProvisioningProblem.REFUSED, step = Step.CREATE),
                    PRESENT,
                    access = true,
                    null,
                ),
                Case(
                    "was refused and changed since",
                    account(there = false, revision = 2, problem = ProvisioningProblem.REFUSED, step = Step.CREATE),
                    PRESENT,
                    access = true,
                    Step.CREATE,
                ),
                Case(
                    "was refused a change and loses access",
                    account(problem = ProvisioningProblem.REFUSED, step = Step.UPDATE),
                    PRESENT,
                    access = false,
                    Step.DEACTIVATE,
                ),
                Case(
                    "cannot be deactivated",
                    account(problem = ProvisioningProblem.REFUSED, step = Step.DEACTIVATE),
                    PRESENT,
                    access = false,
                    null,
                ),
                Case(
                    "could not be deactivated and has access again",
                    account(problem = ProvisioningProblem.REFUSED, step = Step.DEACTIVATE),
                    PRESENT,
                    access = true,
                    Step.UPDATE,
                ),
                Case(
                    "cannot be deleted",
                    account(active = false, problem = ProvisioningProblem.NOT_DELETED, step = Step.DELETE),
                    null,
                    access = false,
                    null,
                ),
            ) { stepFor(it.account, it.standing, it.access) shouldBe it.step }
        }

        test("whoever has to go goes first, and what failed before waits behind the rest") {
            val (comes, leaves, erased, failed) = List(4) { UUID.randomUUID() }
            val accounts =
                listOf(
                    account(userId = leaves),
                    account(userId = erased),
                    account(userId = failed, problem = ProvisioningProblem.SERVER_ERROR, step = Step.DEACTIVATE),
                )
            val standings = listOf(comes, leaves, failed).associateWith { PRESENT }

            workOf(accounts, standings, access = setOf(comes)).map { it.userId to it.step } shouldBe
                listOf(leaves to Step.DEACTIVATE, erased to Step.DELETE, comes to Step.CREATE, failed to Step.DEACTIVATE)
        }
    })

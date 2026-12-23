package idp.ops

import idp.operators.application.ApproverGrants
import idp.operators.application.ScheduledChangeOutcome
import idp.sharedkernel.testing.OpenApiContract
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.UUID

private const val CHANGES = "/api/operator-changes"
private const val CHANGE = "$CHANGES/{id}"

/** The settings of `worker` that match those this test starts `ops` with. */
private val GRANTS = ApproverGrants(4, Duration.ofDays(30))

/**
 * `ops` with room for 4 approvers, a cooldown of 30 days and one approval. A grant needs every other active approver, so each test
 * starts from no operator and no change, and counts only the approvers it signs in.
 */
class OpsApproverChangesTest :
    FunSpec({
        val contract = OpenApiContract(File("../../contracts/openapi/ops.yaml"))
        val environment = OpsEnvironment()
        val application = environment.start("--OPS_MAX_APPROVERS=4")
        val port = application.environment.getProperty("local.server.port")
        val sql = environment.sql

        afterSpec { application.close() }

        beforeTest {
            environment.clock.offset = Duration.ZERO
            sql.update("DELETE FROM platform.operator_change_approvals")
            sql.update("DELETE FROM platform.operator_changes")
            sql.update(
                """
                UPDATE platform.operators
                SET status = 'REMOVED', invited_until = NULL, approver = false, approver_since = NULL, version = version + 1
                """,
            )
            sql.update("DELETE FROM platform.operator_audit")
        }

        fun OpsResponse.conforms(
            method: String,
            template: String,
        ): OpsResponse {
            contract.statuses(method, template) shouldContain status
            if (status < 300 || body.isNotEmpty()) {
                contract.responseSchema(method, template, status)?.let { contract.shouldMatch(json(), it) }
            }
            return this
        }

        fun approver() = environment.signedIn(port)

        fun operator() = environment.signedIn(port, approver = false)

        fun submit(
            author: OpsClient,
            kind: String,
            operator: UUID,
        ) = author.post(CHANGES, """{"kind":"$kind","operatorId":"$operator"}""").conforms("POST", CHANGES)

        fun idOf(response: OpsResponse): UUID {
            response.status shouldBe 201
            return UUID.fromString(response.json().get("id").asString())
        }

        fun approve(
            approver: OpsClient,
            id: UUID,
        ) = approver.post("$CHANGES/$id/approve").conforms("POST", "$CHANGE/approve")

        fun change(
            client: OpsClient,
            id: UUID,
        ) = client.get("$CHANGES/$id").conforms("GET", CHANGE).json()

        fun isApprover(
            client: OpsClient,
            id: UUID,
        ) = client
            .get("/api/operators")
            .json()
            .get("operators")
            .values()
            .single { it.get("id").asString() == "$id" }
            .get("approver")
            .asBoolean()

        fun actions() = environment.audit().map { it["action"].toString() }

        fun changes() = sql.queryForObject("SELECT count(*) FROM platform.operator_changes", Int::class.java)

        test("a grant waits for every other active approver, says how many it needs and applies on the last approval") {
            val (author, first, second) = List(3) { approver() }
            val target = operator()

            val id = idOf(submit(author, "GRANT_APPROVER", target.operator))
            change(first, id).run {
                get("kind").asString() shouldBe "GRANT_APPROVER"
                get("operatorId").asString() shouldBe "${target.operator}"
                get("requiredApprovals").asInt() shouldBe 2
            }
            author
                .get(CHANGES)
                .conforms("GET", CHANGES)
                .json()
                .get("changes")
                .single()
                .get("requiredApprovals")
                .asInt() shouldBe 2
            approve(first, id).status shouldBe 204
            change(first, id).get("status").asString() shouldBe "PENDING"
            isApprover(author, target.operator) shouldBe false
            approve(second, id).status shouldBe 204
            change(author, id).get("status").asString() shouldBe "SCHEDULED"
            isApprover(author, target.operator) shouldBe false
            environment.applyDue(id, grants = GRANTS) shouldBe ScheduledChangeOutcome.APPLIED

            change(author, id).get("status").asString() shouldBe "APPROVED"
            isApprover(author, target.operator) shouldBe true
            target.get("/api/session").status shouldBe 200
            environment.audit().filter { it["action"] == "operator.approver_granted" }.map { it["actor"] } shouldContainExactly
                listOf("${second.operator}")
        }

        test("a revocation needs one approval, keeps the operator logged in and ends its approvals") {
            val (author, approver, revoked) = List(3) { approver() }
            val waiting = idOf(submit(author, "REMOVE", operator().operator))

            val id = idOf(submit(author, "REVOKE_APPROVER", revoked.operator))
            change(approver, id).get("requiredApprovals").asInt() shouldBe 1
            approve(approver, id).status shouldBe 204
            environment.applyDue(id, grants = GRANTS) shouldBe ScheduledChangeOutcome.APPLIED

            change(author, id).get("status").asString() shouldBe "APPROVED"
            isApprover(author, revoked.operator) shouldBe false
            revoked.get("/api/session").status shouldBe 200
            approve(revoked, waiting).run {
                status shouldBe 403
                json().get("error").asString() shouldBe "approver_required"
            }
            actions() shouldContain "operator.approver_revoked"
        }

        test("a grant past the cap answers 409 with an error of its own and stores nothing") {
            val (author) = List(4) { approver() }
            val target = operator()
            sql.update("DELETE FROM platform.operator_audit")

            submit(author, "GRANT_APPROVER", target.operator).run {
                status shouldBe 409
                json().get("error").asString() shouldBe "approver_cap_reached"
            }

            changes() shouldBe 0
            environment.audit().shouldBeEmpty()
        }

        test("the cap counts invited approvers, so the last approval answers 409 and the grant keeps waiting") {
            val (author, approver) = List(2) { approver() }
            val target = operator()
            val id = idOf(submit(author, "GRANT_APPROVER", target.operator))
            repeat(2) { environment.invite("${UUID.randomUUID()}@$OPERATOR_DOMAIN") }

            approve(approver, id).run {
                status shouldBe 409
                json().get("error").asString() shouldBe "approver_cap_reached"
            }

            change(author, id).run {
                get("status").asString() shouldBe "PENDING"
                get("approvals").isEmpty shouldBe true
            }
            isApprover(author, target.operator) shouldBe false
            actions() shouldNotContain "operator.approver_granted"
        }

        test("a grant that no longer fits the cap by its time fails, and the change says why") {
            val (author, approver) = List(2) { approver() }
            val target = operator()
            val id = idOf(submit(author, "GRANT_APPROVER", target.operator))
            approve(approver, id).status shouldBe 204
            repeat(2) { environment.invite("${UUID.randomUUID()}@$OPERATOR_DOMAIN") }

            environment.applyDue(id, grants = GRANTS) shouldBe ScheduledChangeOutcome.FAILED

            change(author, id).run {
                get("status").asString() shouldBe "FAILED"
                get("failure").asString() shouldBe "4 operators are approvers already, as many as idp.ops.max-approvers allows"
                get("approvals").size() shouldBe 1
            }
            author
                .get("$CHANGES?status=FAILED")
                .conforms("GET", CHANGES)
                .json()
                .get("changes")
                .single()
                .get("id")
                .asString() shouldBe "$id"
            isApprover(author, target.operator) shouldBe false
            actions() shouldContain "operator_change.failed"
        }

        test("a grant within the cooldown answers 409 with the earliest moment, and one at that moment waits") {
            val (author, approver) = List(2) { approver() }
            val (first, second) = List(2) { operator() }
            val granted = idOf(submit(author, "GRANT_APPROVER", first.operator)).also { approve(approver, it) }
            environment.applyDue(granted, grants = GRANTS) shouldBe ScheduledChangeOutcome.APPLIED
            val earliest = Instant.parse(change(author, granted).get("effectiveAt").asString()).plus(Duration.ofDays(30))

            submit(author, "GRANT_APPROVER", second.operator).run {
                status shouldBe 409
                json().get("error").asString() shouldBe "approver_cooldown"
                Instant.parse(json().get("earliest").asString()) shouldBe earliest
            }
            changes() shouldBe 1

            environment.moveTo(earliest)
            author.login().status shouldBe 200
            idOf(submit(author, "GRANT_APPROVER", second.operator))
        }

        test("a second grant waits only once the first is decided") {
            val author = approver()
            val (first, second) = List(2) { operator() }
            val waiting = idOf(submit(author, "GRANT_APPROVER", first.operator))

            submit(author, "GRANT_APPROVER", second.operator).run {
                status shouldBe 409
                body shouldBe ""
            }

            author.post("$CHANGES/$waiting/cancel").status shouldBe 204
            idOf(submit(author, "GRANT_APPROVER", second.operator))
        }

        test("a grant of an approver or an invited operator, a revocation of an operator who is none, or no operator is refused") {
            val author = approver()
            val other = approver()
            val invited = environment.invite("${UUID.randomUUID()}@$OPERATOR_DOMAIN", approver = false)

            submit(author, "GRANT_APPROVER", other.operator).status shouldBe 422
            submit(author, "GRANT_APPROVER", invited.id).status shouldBe 422
            submit(author, "REVOKE_APPROVER", invited.id).status shouldBe 422
            submit(author, "GRANT_APPROVER", UUID.randomUUID()).status shouldBe 404
            author.post(CHANGES, """{"kind":"GRANT_APPROVER"}""").conforms("POST", CHANGES).status shouldBe 422
            author.post(CHANGES, """{"kind":"REVOKE_APPROVER"}""").conforms("POST", CHANGES).status shouldBe 422

            changes() shouldBe 0
        }
    })

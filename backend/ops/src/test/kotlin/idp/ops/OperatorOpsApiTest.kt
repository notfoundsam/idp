package idp.ops

import idp.audience.operator.OperatorSecurityConfig
import idp.audience.operator.application.command.OperatorChangeKind
import idp.audience.operator.application.command.RejectOperatorChange
import idp.audience.operator.application.command.SubmitOperatorChange
import idp.audience.operator.application.command.VetoOperatorChange
import idp.audience.operator.application.query.ListOperators
import idp.audience.operator.application.query.ListPasskeys
import idp.audience.operator.application.query.OperatorChangeResponse
import idp.operators.application.OperatorEvents
import idp.operators.application.ScheduledChangeOutcome
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.bus.CommandBus
import idp.sharedkernel.bus.QueryBus
import idp.sharedkernel.security.AccessDeniedException
import idp.sharedkernel.security.Principal
import idp.sharedkernel.security.Role
import idp.sharedkernel.security.SecurityContext
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldBeIn
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit

private const val WAIT_SECONDS = 30L
private const val PASSKEYS = "/api/me/passkeys"
private const val CHANGES = "/api/operator-changes"
private const val NEWCOMER = "newcomer@platform.example"

class OperatorOpsApiTest :
    FunSpec({
        val environment = OpsEnvironment()
        val application = environment.start()
        val port = application.environment.getProperty("local.server.port")
        val sql = environment.sql
        val commands = application.getBean(CommandBus::class.java)
        val queries = application.getBean(QueryBus::class.java)

        afterSpec { application.close() }

        beforeTest {
            environment.clock.offset = Duration.ZERO
            sql.update("DELETE FROM platform.operator_audit")
        }

        fun signedIn(name: String = "Operator ${UUID.randomUUID()}") = environment.signedIn(port, displayName = name)

        /** Drops the records of the enrolments and logins a test set up with, so only what it does next remains. */
        fun forget() = sql.update("DELETE FROM platform.operator_audit")

        fun idOf(response: OpsResponse): UUID {
            response.status shouldBe 201
            return UUID.fromString(response.json().get("id").asString())
        }

        fun passkeyIds(client: OpsClient) =
            client
                .get(PASSKEYS)
                .json()
                .get("passkeys")
                .values()
                .map { it.get("id").asString() }

        fun operatorJson(
            client: OpsClient,
            id: UUID,
        ) = client
            .get("/api/operators")
            .json()
            .get("operators")
            .values()
            .single { it.get("id").asString() == id.toString() }

        fun changeJson(
            client: OpsClient,
            id: UUID,
        ) = client.get("$CHANGES/$id").json()

        fun add(
            author: OpsClient,
            email: String = "${UUID.randomUUID()}@platform.example",
            displayName: String = email,
        ) = author.post(CHANGES, """{"kind":"ADD","displayName":"$displayName","email":"$email"}""")

        fun target(
            author: OpsClient,
            kind: String,
            operator: UUID,
        ) = author.post(CHANGES, """{"kind":"$kind","operatorId":"$operator"}""")

        fun actions() = environment.audit().map { it["action"].toString() }

        context("session") {
            test("names working hours that never close as open, at the login and after it") {
                val client = OpsClient(port)
                val operator = environment.invite("${UUID.randomUUID()}@$OPERATOR_DOMAIN")
                client.enrol(operator.token).status shouldBe 204

                val login = client.login()

                listOf(login, client.get("/api/session")).forEach { answer ->
                    answer.status shouldBe 200
                    answer.json().get("workingHours").run {
                        get("zone").asString() shouldBe "UTC"
                        get("start").asString() shouldBe "00:00"
                        get("end").asString() shouldBe "24:00"
                        get("days").values().map { it.asString() } shouldBe listOf("MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN")
                        get("openNow").asBoolean() shouldBe true
                        get("nextOpening").isNull shouldBe true
                    }
                }
            }
        }

        context("own passkeys") {
            test("lists the passkeys of the operator of the session alone") {
                val one = signedIn()
                val other = signedIn()
                forget()

                val listed = one.get(PASSKEYS)

                listed.status shouldBe 200
                listed.json().get("passkeys").values().single().run {
                    get("label").isNull shouldBe true
                    get("lastUsedAt").isNull shouldBe false
                    get("backedUp").asBoolean() shouldBe false
                }
                passkeyIds(one) shouldNotBe passkeyIds(other)
                environment.audit().shouldBeEmpty()
            }

            test("a passkey added after a fresh login logs in, and the addition is recorded") {
                val client = signedIn()
                val second = OperatorPasskey()

                val added = idOf(client.addPasskey(second, "Backup key"))

                passkeyIds(client).size shouldBe 2
                passkeyIds(client).last() shouldBe added.toString()
                client
                    .get(PASSKEYS)
                    .json()
                    .get("passkeys")
                    .values()
                    .last()
                    .get("label")
                    .asString() shouldBe "Backup key"
                val elsewhere = OpsClient(port)
                elsewhere.login(second).status shouldBe 200
                elsewhere.operator shouldBe client.operator
                val record = environment.audit().single { it["action"] == "operator.passkey_added" }
                record["actor"] shouldBe client.operator.toString()
                record["details"].toString() shouldContain added.toString()
                record["details"].toString() shouldContain "\"ip\": \"127.0.0.1\""
            }

            test("the options and the addition need a login at most 10 minutes old, which a step-up renews") {
                val client = signedIn()
                environment.clock.offset += Duration.ofMinutes(11)

                val stale = client.post("$PASSKEYS/options")

                stale.status shouldBe 403
                stale.json().get("error").asString() shouldBe "reauthentication_required"
                client.login().status shouldBe 200
                val options = client.post("$PASSKEYS/options")
                options.status shouldBe 200
                environment.clock.offset += Duration.ofMinutes(11)
                client.post(PASSKEYS, OperatorPasskey().addition(options.json())).run {
                    status shouldBe 403
                    json().get("error").asString() shouldBe "reauthentication_required"
                }
                passkeyIds(client).size shouldBe 1
                val refusals = environment.audit().filter { it["action"] == "access.reauthentication_required" }
                refusals.map { it["actor"] } shouldBe List(2) { client.operator.toString() }
                refusals.first()["details"].toString() shouldContain "BeginPasskeyAddition"
                refusals.last()["details"].toString() shouldContain "AddPasskey"
            }

            test("a passkey that answers no challenge of this session, a bad label and a malformed body are refused") {
                val client = signedIn()
                val other = OpsClient(port)
                val foreignOptions = signedIn().post("$PASSKEYS/options").json()

                client.post(PASSKEYS, OperatorPasskey().addition(foreignOptions)).status shouldBe 422
                client.post(PASSKEYS, """{"attestationObject":"!","clientDataJson":"!"}""").status shouldBe 400
                client.post(PASSKEYS, "{}").status shouldBe 400
                client.addPasskey(OperatorPasskey(), "\u0007").status shouldBe 422
                other.post("$PASSKEYS/options").status shouldBe 401
                passkeyIds(client).size shouldBe 1
                actions() shouldNotContain "operator.passkey_added"
            }

            test("removing a passkey ends every other session of the operator and keeps this one under a new id") {
                val client = signedIn()
                val second = OperatorPasskey()
                val added = idOf(client.addPasskey(second))
                val elsewhere = OpsClient(port).also { it.login(second).status shouldBe 200 }
                val sessionBefore = client.cookies.getValue(SESSION_COOKIE)

                client.delete("$PASSKEYS/$added").status shouldBe 204

                client.cookies.getValue(SESSION_COOKIE) shouldNotBe sessionBefore
                passkeyIds(client).size shouldBe 1
                client.get("/api/session").status shouldBe 200
                elsewhere.get("/api/session").status shouldBe 401
                elsewhere.login(second).status shouldBe 422
                val record = environment.audit().single { it["action"] == "operator.passkey_removed" }
                record["actor"] shouldBe client.operator.toString()
                record["details"].toString() shouldContain added.toString()
            }

            test("removing a passkey keeps the time of the login, so it makes no session fresh") {
                val client = signedIn()
                val added = idOf(client.addPasskey(OperatorPasskey()))
                environment.clock.offset += Duration.ofMinutes(11)

                client.delete("$PASSKEYS/$added").status shouldBe 204

                client.post("$PASSKEYS/options").status shouldBe 403
            }

            test("removing a passkey while the sessions of its operator end answers 401, removes nothing and keeps no session") {
                val client = signedIn()
                val added = idOf(client.addPasskey(OperatorPasskey()))
                forget()

                environment.whileSessionsEnd(client.operator) { client.delete("$PASSKEYS/$added") }.status shouldBe 401

                sql.queryForObject(
                    "SELECT count(*) FROM platform.operator_passkeys WHERE operator_id = ?",
                    Int::class.java,
                    client.operator,
                ) shouldBe 2
                client.get("/api/session").status shouldBe 401
                actions() shouldNotContain "operator.passkey_removed"
            }

            test("adding a passkey while the sessions of its operator end answers 401 and stores nothing") {
                val client = signedIn()
                val options = client.post("$PASSKEYS/options")
                options.status shouldBe 200
                forget()

                environment
                    .whileSessionsEnd(client.operator) { client.post(PASSKEYS, OperatorPasskey().addition(options.json())) }
                    .status shouldBe 401

                sql.queryForObject(
                    "SELECT count(*) FROM platform.operator_passkeys WHERE operator_id = ?",
                    Int::class.java,
                    client.operator,
                ) shouldBe 1
                actions() shouldNotContain "operator.passkey_added"
            }

            test("the options of a passkey are not handed out once the session ended while they waited") {
                val client = signedIn()

                environment.whileSessionsEnd(client.operator) { client.post("$PASSKEYS/options") }.status shouldBe 401
            }

            test("the last passkey stays, and a passkey of another operator or none answers 404") {
                val client = signedIn()
                val other = signedIn()
                val own = UUID.fromString(passkeyIds(client).single())

                client.delete("$PASSKEYS/$own").status shouldBe 422
                client.delete("$PASSKEYS/${passkeyIds(other).single()}").status shouldBe 404
                client.delete("$PASSKEYS/${UUID.randomUUID()}").status shouldBe 404
                client.delete("$PASSKEYS/nonsense").status shouldBe 400
                passkeyIds(client) shouldBe listOf(own.toString())
                passkeyIds(other).size shouldBe 1
                actions() shouldNotContain "operator.passkey_removed"
            }
        }

        context("operators") {
            test("lists every operator with its address in full and its status") {
                val client = signedIn("Listed Operator")
                val invited = environment.invite("invited.operator@platform.example", "Invited Operator")
                forget()

                val active = operatorJson(client, client.operator)
                val waiting = operatorJson(client, invited.id)

                active.get("displayName").asString() shouldBe "Listed Operator"
                active.get("status").asString() shouldBe "ACTIVE"
                active.get("addedVia").asString() shouldBe "BREAK_GLASS"
                active.get("email").asString() shouldContain "@platform.example"
                waiting.get("status").asString() shouldBe "INVITED"
                waiting.get("email").asString() shouldBe "invited.operator@platform.example"
                waiting.get("invitedUntil").isNull shouldBe false
                environment.audit().shouldBeEmpty()
            }

            test("says who is an approver and since when") {
                val client = signedIn()
                val bystander = environment.invite("bystander-${UUID.randomUUID()}@$OPERATOR_DOMAIN", approver = false)
                val since =
                    sql.queryForObject(
                        "SELECT approver_since FROM platform.operators WHERE id = ?",
                        Timestamp::class.java,
                        client.operator,
                    )

                operatorJson(client, client.operator).run {
                    get("approver").asBoolean() shouldBe true
                    Instant.parse(get("approverSince").asString()) shouldBe since!!.toInstant()
                }
                operatorJson(client, bystander.id).run {
                    get("approver").asBoolean() shouldBe false
                    get("approverSince").isNull shouldBe true
                }
            }
        }

        context("operator changes") {
            test("an ADD waits, and the approval of another operator invites the operator and asks worker to mail the link") {
                val author = signedIn("Ada Author")
                val approver = signedIn("Abe Approver")
                forget()

                val id = idOf(add(author, NEWCOMER, "New Comer"))

                changeJson(approver, id).run {
                    get("kind").asString() shouldBe "ADD"
                    get("status").asString() shouldBe "PENDING"
                    get("author").asString() shouldBe author.operator.toString()
                    get("authorName").asString() shouldBe "Ada Author"
                    get("email").asString() shouldBe NEWCOMER
                    get("displayName").asString() shouldBe "New Comer"
                    get("operatorId").isNull shouldBe true
                    get("requiredApprovals").asInt() shouldBe 1
                }
                approver.post("$CHANGES/$id/approve").status shouldBe 204
                changeJson(author, id).run {
                    get("status").asString() shouldBe "SCHEDULED"
                    Instant.parse(get("effectiveAt").asString()) shouldBe Instant.parse(get("decidedAt").asString()).plus(CHANGE_DELAY)
                    get("failure").isNull shouldBe true
                }
                author
                    .get("/api/operators")
                    .json()
                    .get("operators")
                    .values()
                    .none { it.get("email").asString() == NEWCOMER } shouldBe true
                environment.applyDue(id) shouldBe ScheduledChangeOutcome.APPLIED

                val change = changeJson(author, id)
                change.get("status").asString() shouldBe "APPROVED"
                change.get("decidedByName").asString() shouldBe "Abe Approver"
                change
                    .get("approvals")
                    .single()
                    .get("operatorName")
                    .asString() shouldBe "Abe Approver"
                val added =
                    author
                        .get("/api/operators")
                        .json()
                        .get("operators")
                        .values()
                        .single { it.get("email").asString() == NEWCOMER }
                added.get("status").asString() shouldBe "INVITED"
                added.get("addedVia").asString() shouldBe "REQUEST"
                val operator = UUID.fromString(added.get("id").asString())
                environment.events(operator) shouldBe listOf(OperatorEvents.ENROLMENT_REQUESTED)
                environment.audit().map { it["action"] to it["actor"] }.shouldContainExactlyInAnyOrder(
                    "operator_change.submitted" to author.operator.toString(),
                    "operator_change.approved" to approver.operator.toString(),
                    "operator_change.scheduled" to approver.operator.toString(),
                    "operator.added" to approver.operator.toString(),
                    "operator_change.applied" to approver.operator.toString(),
                )
                val (byWorker, byOps) = environment.audit().partition { it["action"] in setOf("operator.added", "operator_change.applied") }
                byOps.forEach { it["details"].toString() shouldContain "\"ip\": \"127.0.0.1\"" }
                byWorker.forEach { it["details"].toString() shouldContain "\"applied_by\": \"worker\"" }
            }

            test("an approved REENROL ends the sessions of its operator, who enrols again") {
                val author = signedIn()
                val approver = signedIn()
                val name = "Target ${UUID.randomUUID()}"
                val target = signedIn(name)

                val id = idOf(target(author, "REENROL", target.operator))
                approver.post("$CHANGES/$id/approve").status shouldBe 204
                target.get("/api/session").status shouldBe 200
                environment.applyDue(id) shouldBe ScheduledChangeOutcome.APPLIED

                target.get("/api/session").status shouldBe 401
                operatorJson(author, target.operator).get("status").asString() shouldBe "INVITED"
                changeJson(author, id).get("operatorName").asString() shouldBe name
                actions() shouldContain "operator.reenrolled"
            }

            test("an approved REMOVE ends the sessions of its operator for good, whose name then says so") {
                val author = signedIn()
                val approver = signedIn()
                val name = "Target ${UUID.randomUUID()}"
                val target = signedIn(name)

                val id = idOf(target(author, "REMOVE", target.operator))
                approver.post("$CHANGES/$id/approve").status shouldBe 204
                environment.applyDue(id) shouldBe ScheduledChangeOutcome.APPLIED

                target.get("/api/session").status shouldBe 401
                target.login().status shouldBe 422
                operatorJson(author, target.operator).get("status").asString() shouldBe "REMOVED"
                changeJson(author, id).get("operatorName").asString() shouldBe "$name (removed)"
                actions() shouldContain "operator.removed"
            }

            test("final approvals that re-enrol each other's approver both schedule, and the second to apply fails on a void approval") {
                val author = signedIn()
                val ada = signedIn()
                val bob = signedIn()
                val reenrolAda = idOf(target(author, "REENROL", ada.operator))
                val reenrolBob = idOf(target(author, "REENROL", bob.operator))

                ada.post("$CHANGES/$reenrolBob/approve").status shouldBe 204
                bob.post("$CHANGES/$reenrolAda/approve").status shouldBe 204
                environment.applyDue(reenrolBob) shouldBe ScheduledChangeOutcome.APPLIED
                environment.applyDue(reenrolAda) shouldBe ScheduledChangeOutcome.FAILED

                changeJson(author, reenrolAda).run {
                    get("status").asString() shouldBe "FAILED"
                    get("failure").asString() shouldBe "Change $reenrolAda holds 0 of the 1 approvals it needs"
                    get("approvals").size() shouldBe 1
                }
                ada.get("/api/session").status shouldBe 200
                bob.get("/api/session").status shouldBe 401
                actions() shouldContain "operator_change.failed"
            }

            test("neither the author nor the target approves or rejects") {
                val author = signedIn()
                val target = signedIn()
                forget()
                val id = idOf(target(author, "REMOVE", target.operator))

                author.post("$CHANGES/$id/approve").status shouldBe 422
                author.post("$CHANGES/$id/reject", """{"reason":"own"}""").status shouldBe 422
                target.post("$CHANGES/$id/approve").status shouldBe 422
                target.post("$CHANGES/$id/reject", """{"reason":"keep me"}""").status shouldBe 422

                changeJson(author, id).get("status").asString() shouldBe "PENDING"
                actions() shouldContainExactly listOf("operator_change.submitted")
            }

            test("an operator who is no approver submits and rejects, but its approval answers 403 and is recorded") {
                val author = signedIn()
                val bystander = environment.signedIn(port, approver = false)
                val id = idOf(target(author, "REMOVE", signedIn().operator))
                forget()

                val refused = bystander.post("$CHANGES/$id/approve")

                refused.status shouldBe 403
                refused.json().get("error").asString() shouldBe "approver_required"
                changeJson(author, id).run {
                    get("status").asString() shouldBe "PENDING"
                    get("approvals").isEmpty shouldBe true
                }
                environment.audit().map { it["action"] to it["actor"] } shouldContainExactly
                    listOf("access.approver_required" to bystander.operator.toString())
                environment.audit().single()["details"].toString() shouldContain "\"target\": \"operator_change:$id\""
                idOf(add(bystander)).also { bystander.post("$CHANGES/$it/cancel").status shouldBe 204 }
                bystander.post("$CHANGES/$id/reject", """{"reason":"not needed"}""").status shouldBe 204
            }

            test("only the author cancels, and a decided change refuses every decision") {
                val author = signedIn()
                val other = signedIn()
                forget()
                val id = idOf(add(author))

                other.post("$CHANGES/$id/cancel").status shouldBe 422
                author.post("$CHANGES/$id/cancel").status shouldBe 204

                author.post("$CHANGES/$id/cancel").status shouldBe 422
                other.post("$CHANGES/$id/approve").status shouldBe 422
                other.post("$CHANGES/$id/reject", """{"reason":"late"}""").status shouldBe 422
                changeJson(author, id).get("status").asString() shouldBe "CANCELLED"
                actions() shouldContainExactly listOf("operator_change.submitted", "operator_change.cancelled")
            }

            test("a rejection needs a reason, which the change keeps and the journal does not") {
                val author = signedIn()
                val approver = signedIn()
                forget()
                val id = idOf(add(author))

                approver.post("$CHANGES/$id/reject", "{}").status shouldBe 400
                approver.post("$CHANGES/$id/reject", """{"reason":" "}""").status shouldBe 422
                approver.post("$CHANGES/$id/reject", """{"reason":"not on the team"}""").status shouldBe 204

                changeJson(author, id).run {
                    get("status").asString() shouldBe "REJECTED"
                    get("reason").asString() shouldBe "not on the team"
                }
                actions() shouldContainExactly listOf("operator_change.submitted", "operator_change.rejected")
                environment.audit().toString() shouldNotContain "not on the team"
            }

            test("any operator but the target vetoes a scheduled change, which then never applies and frees its target") {
                val author = signedIn()
                val approver = signedIn()
                val bystanderName = "Bystander ${UUID.randomUUID()}"
                val bystander = environment.signedIn(port, displayName = bystanderName, approver = false)
                val target = signedIn()
                val id = idOf(target(author, "REMOVE", target.operator))
                approver.post("$CHANGES/$id/approve").status shouldBe 204
                val version = sql.queryForObject("SELECT version FROM platform.operator_changes WHERE id = ?", Long::class.java, id)!!
                forget()

                target.post("$CHANGES/$id/veto", """{"reason":"keep me"}""").status shouldBe 422
                bystander.post("$CHANGES/$id/veto", "{}").status shouldBe 400
                bystander.post("$CHANGES/$id/veto", """{"reason":" "}""").status shouldBe 422
                bystander.post("$CHANGES/$id/veto", """{"reason":"${"x".repeat(501)}"}""").status shouldBe 422
                changeJson(author, id).get("status").asString() shouldBe "SCHEDULED"
                bystander.post("$CHANGES/$id/veto", """{"reason":"not without a talk"}""").status shouldBe 204

                changeJson(author, id).run {
                    get("status").asString() shouldBe "VETOED"
                    get("vetoedBy").asString() shouldBe bystander.operator.toString()
                    get("vetoedByName").asString() shouldBe bystanderName
                    get("vetoedAt").isNull shouldBe false
                    get("vetoReason").asString() shouldBe "not without a talk"
                    get("decidedBy").asString() shouldBe approver.operator.toString()
                }
                environment.deliverDue(id, version) shouldBe ScheduledChangeOutcome.SKIPPED
                target.get("/api/session").status shouldBe 200
                operatorJson(author, target.operator).get("status").asString() shouldBe "ACTIVE"
                environment.audit().map { it["action"] to it["actor"] } shouldContainExactly
                    listOf("operator_change.vetoed" to bystander.operator.toString())
                environment.audit().toString() shouldNotContain "not without a talk"
                author.post("$CHANGES/$id/veto", """{"reason":"again"}""").status shouldBe 409
                approver.post("$CHANGES/$id/approve").status shouldBe 422
                approver.post("$CHANGES/$id/reject", """{"reason":"late"}""").status shouldBe 422
                idOf(target(author, "REMOVE", target.operator))
            }

            test("a veto of a pending change, of an applied one or of an unknown one is refused") {
                val author = signedIn()
                val approver = signedIn()
                val pending = idOf(add(author))
                val applied = idOf(add(author))
                approver.post("$CHANGES/$applied/approve").status shouldBe 204
                environment.applyDue(applied) shouldBe ScheduledChangeOutcome.APPLIED
                forget()

                approver.post("$CHANGES/$pending/veto", """{"reason":"no"}""").status shouldBe 409
                approver.post("$CHANGES/$applied/veto", """{"reason":"too late"}""").status shouldBe 409
                approver.post("$CHANGES/${UUID.randomUUID()}/veto", """{"reason":"no"}""").status shouldBe 404

                changeJson(author, pending).get("status").asString() shouldBe "PENDING"
                changeJson(author, applied).get("status").asString() shouldBe "APPROVED"
                environment.audit().shouldBeEmpty()
            }

            test("a removed operator vetoes nothing: its session ended") {
                val author = signedIn()
                val approver = signedIn()
                val removed = signedIn()
                val id = idOf(add(author))
                approver.post("$CHANGES/$id/approve").status shouldBe 204
                environment.removeDirectly(removed.operator)

                removed.post("$CHANGES/$id/veto", """{"reason":"no"}""").status shouldBe 401

                changeJson(author, id).get("status").asString() shouldBe "SCHEDULED"
                actions() shouldNotContain "operator_change.vetoed"
            }

            test("a veto and the apply at the same moment: one of the two wins, never both") {
                repeat(3) {
                    val author = signedIn()
                    val approver = signedIn()
                    val target = signedIn()
                    val id = idOf(target(author, "REMOVE", target.operator))
                    approver.post("$CHANGES/$id/approve").status shouldBe 204
                    val version = sql.queryForObject("SELECT version FROM platform.operator_changes WHERE id = ?", Long::class.java, id)!!
                    environment.clock.offset += Duration.ofSeconds(2)
                    val start = CyclicBarrier(2)

                    val veto =
                        CompletableFuture.supplyAsync {
                            start.await(WAIT_SECONDS, TimeUnit.SECONDS)
                            author.post("$CHANGES/$id/veto", """{"reason":"not now"}""").status
                        }
                    val apply =
                        CompletableFuture.supplyAsync {
                            start.await(WAIT_SECONDS, TimeUnit.SECONDS)
                            environment.deliverDue(id, version)
                        }
                    val outcome =
                        veto.get(WAIT_SECONDS, TimeUnit.SECONDS) to
                            apply.get(WAIT_SECONDS, TimeUnit.SECONDS)

                    outcome shouldBeIn listOf(204 to ScheduledChangeOutcome.SKIPPED, 409 to ScheduledChangeOutcome.APPLIED)
                    val status = changeJson(author, id).get("status").asString()
                    val removed = operatorJson(author, target.operator).get("status").asString() == "REMOVED"
                    (status to removed) shouldBe if (outcome.first == 204) ("VETOED" to false) else ("APPROVED" to true)
                }
            }

            test("a second change of the same operator, or of a name held, answers 409") {
                val author = signedIn()
                val target = signedIn("Held Name")
                val email = "${UUID.randomUUID()}@platform.example"
                idOf(target(author, "REENROL", target.operator))
                idOf(add(author, email, "Pending Name"))

                target(author, "REMOVE", target.operator).status shouldBe 409
                add(author, email, "Another Name").status shouldBe 409
                add(author, displayName = "Pending Name").status shouldBe 409
                add(author, displayName = "Held Name").status shouldBe 409
            }

            test("a change that lacks the fields of its kind or names nobody is refused") {
                val author = signedIn()
                val removed = signedIn()
                environment.removeDirectly(removed.operator)
                forget()

                author.post(CHANGES, """{"kind":"ADD","displayName":"No Address"}""").status shouldBe 422
                author.post(CHANGES, """{"kind":"REMOVE"}""").status shouldBe 422
                author.post(CHANGES, """{"kind":"PROMOTE","operatorId":"${author.operator}"}""").status shouldBe 400
                author.post(CHANGES, """{"kind":"REMOVE","operatorId":"nonsense"}""").status shouldBe 400
                author.post(CHANGES, "{}").status shouldBe 400
                add(author, "not an address").status shouldBe 422
                target(author, "REMOVE", UUID.randomUUID()).status shouldBe 404
                target(author, "REENROL", removed.operator).status shouldBe 422
                environment.audit().shouldBeEmpty()
            }

            test("an ADD outside the corporate domains answers 422 with an error of its own and stores nothing") {
                val author = signedIn()
                forget()

                listOf("ida@other.example", "ida@sub.platform.example", "ida@notplatform.example").forEach { email ->
                    add(author, email).run {
                        status shouldBe 422
                        json().get("error").asString() shouldBe "operator_email_domain"
                    }
                }

                add(author, "not an address").body shouldBe ""
                sql.queryForObject(
                    "SELECT count(*) FROM platform.operator_changes WHERE submitted_by = ?",
                    Int::class.java,
                    "${author.operator}",
                ) shouldBe
                    0
                environment.audit().shouldBeEmpty()
            }

            test("an ADD whose domain the approving task no longer allows answers 422 and keeps waiting") {
                val author = signedIn()
                val approver = signedIn()
                val id = idOf(add(author, "ida-${UUID.randomUUID()}@platform.example"))
                environment.start("--OPS_OPERATOR_EMAIL_DOMAINS=corp.example").use { narrowed ->
                    val elsewhere = OpsClient(narrowed.environment.getProperty("local.server.port"))
                    elsewhere.login(approver.passkey).status shouldBe 200

                    elsewhere.post("$CHANGES/$id/approve").run {
                        status shouldBe 422
                        json().get("error").asString() shouldBe "operator_email_domain"
                    }
                }

                changeJson(author, id).run {
                    get("status").asString() shouldBe "PENDING"
                    get("approvals").isEmpty shouldBe true
                }
                actions() shouldNotContain "operator.added"
            }

            test("lists the newest first, of one status or of all, and an unknown status answers 422") {
                val author = signedIn()
                val waiting = idOf(add(author))
                val cancelled = idOf(add(author)).also { author.post("$CHANGES/$it/cancel") }
                val newest = idOf(add(author))
                val now = Instant.now()
                listOf(waiting, cancelled, newest).forEachIndexed { order, id ->
                    sql.update(
                        "UPDATE platform.operator_changes SET created_at = ? WHERE id = ?",
                        Timestamp.from(now.plusSeconds(3600L + order)),
                        id,
                    )
                }

                fun listed(query: String = "") =
                    author
                        .get("$CHANGES$query")
                        .json()
                        .get("changes")
                        .values()
                        .map { UUID.fromString(it.get("id").asString()) }

                listed().take(3) shouldBe listOf(newest, cancelled, waiting)
                listed("?status=PENDING").take(2) shouldBe listOf(newest, waiting)
                listed("?status=CANCELLED") shouldNotContain waiting
                author.get("$CHANGES?status=WAITING").status shouldBe 422
            }

            test("an approval that finds the version moved answers 409 and changes nothing") {
                val author = signedIn()
                val approver = signedIn()
                val id = idOf(add(author))
                sql.update(
                    """
                    CREATE FUNCTION platform.skip_change_update() RETURNS trigger LANGUAGE plpgsql AS
                    $$ BEGIN RETURN NULL; END $$
                    """,
                )
                sql.update(
                    "CREATE TRIGGER skip_change_update BEFORE UPDATE ON platform.operator_changes " +
                        "FOR EACH ROW EXECUTE FUNCTION platform.skip_change_update()",
                )

                try {
                    approver.post("$CHANGES/$id/approve").status shouldBe 409
                } finally {
                    sql.update("DROP FUNCTION platform.skip_change_update CASCADE")
                }

                changeJson(author, id).run {
                    get("status").asString() shouldBe "PENDING"
                    get("approvals").isEmpty shouldBe true
                }
                approver.post("$CHANGES/$id/approve").status shouldBe 204
            }

            test("a change whose name was taken before its last approval answers 409 and keeps waiting") {
                val author = signedIn()
                val approver = signedIn()
                val email = "${UUID.randomUUID()}@platform.example"
                val id = idOf(add(author, email))
                environment.invite(email, "Taken Meanwhile")

                approver.post("$CHANGES/$id/approve").status shouldBe 409

                changeJson(author, id).get("status").asString() shouldBe "PENDING"
                actions() shouldNotContain "operator.added"
            }

            test("an unknown change answers 404, a malformed id 400") {
                val client = signedIn()
                val unknown = UUID.randomUUID()

                client.get("$CHANGES/$unknown").status shouldBe 404
                client.get("$CHANGES/nonsense").status shouldBe 400
                client.post("$CHANGES/$unknown/approve").status shouldBe 404
                client.post("$CHANGES/$unknown/reject", """{"reason":"no"}""").status shouldBe 404
                client.post("$CHANGES/$unknown/cancel").status shouldBe 404
            }
        }

        context("roles") {
            val cli = Principal(Actor.Operator("cli"), OperatorSecurityConfig.OPERATOR_CLI)

            test("the role of the CLI reads the operators, and a change it submits never passes Security") {
                val client = signedIn()
                forget()
                val removal = SubmitOperatorChange(OperatorChangeKind.REMOVE, operatorId = client.operator)

                SecurityContext.with(cli) { queries.ask(ListOperators()) }.map { it.id } shouldContain client.operator
                shouldThrow<AccessDeniedException> { SecurityContext.with(cli) { commands.dispatch(removal) } }.authenticated shouldBe true
                shouldThrow<AccessDeniedException> { SecurityContext.with(cli) { queries.ask(ListPasskeys()) } }

                actions() shouldBe listOf("access.denied", "access.denied")
                sql.queryForObject(
                    "SELECT count(*) FROM platform.operator_changes WHERE target_operator_id = ?",
                    Int::class.java,
                    client.operator,
                ) shouldBe 0
            }

            test("a role without the permission is refused, and the refusal recorded") {
                shouldThrow<AccessDeniedException> {
                    SecurityContext.with(Principal(Actor.Operator("support"), Role("Support"))) { queries.ask(ListOperators()) }
                }

                environment.audit().map { it["action"] to it["actor"] } shouldBe listOf("access.denied" to "support")
            }

            test("without a session every operator path answers 401, and each refusal is recorded") {
                val anonymous = OpsClient(port)
                val unknown = UUID.randomUUID()

                val answers =
                    listOf(
                        anonymous.get(PASSKEYS),
                        anonymous.post("$PASSKEYS/options"),
                        anonymous.post(PASSKEYS, """{"attestationObject":"AA","clientDataJson":"AA"}"""),
                        anonymous.delete("$PASSKEYS/$unknown"),
                        anonymous.get("/api/operators"),
                        anonymous.get(CHANGES),
                        anonymous.post(CHANGES, """{"kind":"REMOVE","operatorId":"$unknown"}"""),
                        anonymous.get("$CHANGES/$unknown"),
                        anonymous.post("$CHANGES/$unknown/approve"),
                        anonymous.post("$CHANGES/$unknown/reject", """{"reason":"no"}"""),
                        anonymous.post("$CHANGES/$unknown/cancel"),
                        anonymous.post("$CHANGES/$unknown/veto", """{"reason":"no"}"""),
                    )

                answers.map { it.status } shouldBe List(12) { 401 }
                environment.audit().map { it["actor"] } shouldBe List(12) { "anonymous" }
            }

            test("neither a rejection, a veto nor a change read back prints the reason") {
                val now = Instant.now()
                val rejected =
                    OperatorChangeResponse(
                        UUID.randomUUID(),
                        "ADD",
                        "REJECTED",
                        UUID.randomUUID(),
                        null,
                        null,
                        null,
                        "New Comer",
                        NEWCOMER,
                        emptyList(),
                        1,
                        UUID.randomUUID(),
                        null,
                        now,
                        "secret reason",
                        now,
                        now,
                        null,
                        UUID.randomUUID(),
                        null,
                        now,
                        "secret veto",
                    )

                RejectOperatorChange(UUID.randomUUID(), "secret reason").toString() shouldNotContain "secret reason"
                VetoOperatorChange(UUID.randomUUID(), "secret veto").toString() shouldNotContain "secret veto"
                rejected.toString() shouldNotContain "secret reason"
                rejected.toString() shouldNotContain "secret veto"
            }
        }
    })

package idp.worker.seed

import idp.worker.WorkerEnvironment
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

private const val ADA = "ada@ops.test"
private const val GRACE = "grace@ops.test"
private const val ENROLMENT_REQUESTED = "operator.enrolment_requested"

class LocalOperatorsCommandTest :
    FunSpec({
        val environment = WorkerEnvironment()
        val jdbc = environment.jdbc
        val local = "--spring.profiles.active=local"

        class Run(
            val code: Int,
            val out: String,
            val err: String,
        )

        fun run(vararg arguments: String): Run {
            val out = ByteArrayOutputStream()
            val err = ByteArrayOutputStream()
            val code = runLocalOperators(*environment.arguments, *arguments, out = PrintStream(out), err = PrintStream(err))
            return Run(code, out.toString().trim(), err.toString().trim())
        }

        fun operatorOf(email: String): UUID? =
            jdbc
                .queryForList(
                    "SELECT id FROM platform.operators WHERE email = ? AND status <> 'REMOVED'",
                    UUID::class.java,
                    email,
                ).singleOrNull()

        fun column(
            operator: UUID,
            name: String,
        ): Any? = jdbc.queryForObject("SELECT $name FROM platform.operators WHERE id = ?", Any::class.java, operator)

        fun events(operator: UUID): Int =
            jdbc.queryForObject(
                "SELECT count(*) FROM platform.outbox WHERE aggregate_id = ? AND event_type = ? AND tenant_id IS NULL",
                Int::class.java,
                operator,
                ENROLMENT_REQUESTED,
            )!!

        fun count(
            table: String,
            operator: UUID,
        ): Int = jdbc.queryForObject("SELECT count(*) FROM platform.$table WHERE operator_id = ?", Int::class.java, operator)!!

        /** As if the operator had enrolled and logged in: active, with a passkey and a link still on record. */
        fun activate(operator: UUID) {
            jdbc.update(
                "UPDATE platform.operators SET status = 'ACTIVE', invited_until = NULL, sessions_valid_after = ? WHERE id = ?",
                Timestamp.from(Instant.now().minusSeconds(3600)),
                operator,
            )
            jdbc.update(
                """
                INSERT INTO platform.operator_passkeys (id, operator_id, credential_id, attested_data, sign_count, backup_eligible, backed_up)
                VALUES (gen_random_uuid(), ?, ?, ?, 0, false, false)
                """,
                operator,
                randomBytes(),
                randomBytes(),
            )
            jdbc.update(
                "INSERT INTO platform.operator_enrolments (token_hash, operator_id, expires_at) VALUES (?, ?, ?)",
                randomBytes(),
                operator,
                Timestamp.from(Instant.now().plusSeconds(3600)),
            )
        }

        listOf(emptyList(), listOf("prod"), listOf("staging"), listOf("local", "prod"), listOf("local", "staging")).forEach { profiles ->
            val name = profiles.ifEmpty { listOf("default") }.joinToString(",")
            test("refuses to run in the profile $name and adds nobody") {
                val settings = profiles.takeIf { it.isNotEmpty() }?.let { listOf("--spring.profiles.active=${it.joinToString(",")}") }
                val run = run(*settings.orEmpty().toTypedArray(), "refused-$name@ops.test")

                run.code shouldBe 2
                run.err shouldBe "refused: local-operators runs only in the local profile"
                operatorOf("refused-$name@ops.test") shouldBe null
            }
        }

        test("without an address prints its usage and starts nothing") {
            val run = run(local)

            run.code shouldBe 1
            run.err shouldBe "usage: local-operators <email>..."
        }

        test("invites each new address as an approver named by it, and asks worker to mail the link") {
            val run = run(local, ADA, GRACE)

            run.code shouldBe 0
            val ada = operatorOf(ADA).shouldNotBeNull()
            val grace = operatorOf(GRACE).shouldNotBeNull()
            run.out.lines() shouldContainExactly listOf("invited $ADA $ada", "invited $GRACE $grace")
            run.err shouldBe ""
            listOf(ada, grace).forEach {
                column(it, "status") shouldBe "INVITED"
                column(it, "approver") shouldBe true
                column(it, "approver_since") shouldNotBe null
                column(it, "added_by") shouldBe "local-seed"
                column(it, "added_via") shouldBe "BREAK_GLASS"
                events(it) shouldBe 1
            }
            column(ada, "display_name") shouldBe ADA
            jdbc.queryForList(
                "SELECT actor || ' ' || action FROM platform.operator_audit WHERE details ->> 'target' = ?",
                String::class.java,
                "operator:$ada",
            ) shouldContainExactly listOf("local-seed operator.break_glass_added", "local-seed operator.break_glass_approver_granted")
        }

        test("puts an operator it knows back to invited: passkeys, links and sessions go, and a new link is mailed") {
            run(local, "reset@ops.test").code shouldBe 0
            val operator = operatorOf("reset@ops.test").shouldNotBeNull()
            activate(operator)
            val sessionsBefore = column(operator, "sessions_valid_after")

            val run = run(local, "RESET@ops.test")

            run.code shouldBe 0
            run.out shouldBe "invited RESET@ops.test $operator"
            operatorOf("reset@ops.test") shouldBe operator
            column(operator, "status") shouldBe "INVITED"
            column(operator, "invited_until") shouldNotBe null
            column(operator, "sessions_valid_after") shouldNotBe sessionsBefore
            count("operator_passkeys", operator) shouldBe 0
            count("operator_enrolments", operator) shouldBe 0
            events(operator) shouldBe 2
            column(operator, "approver") shouldBe true
        }

        test("keeps an approver an approver and makes one of an operator it knows that is none") {
            run(local, "keeps@ops.test", "becomes@ops.test").code shouldBe 0
            val keeps = operatorOf("keeps@ops.test").shouldNotBeNull()
            val becomes = operatorOf("becomes@ops.test").shouldNotBeNull()
            val since = column(keeps, "approver_since")
            jdbc.update("UPDATE platform.operators SET approver = false, approver_since = NULL WHERE id = ?", becomes)

            run(local, "keeps@ops.test", "becomes@ops.test").code shouldBe 0

            column(keeps, "approver_since") shouldBe since
            column(becomes, "approver") shouldBe true
            column(becomes, "approver_since") shouldNotBe null
        }

        test("is repeatable on an operator still invited") {
            run(local, "again@ops.test").code shouldBe 0
            val operator = operatorOf("again@ops.test").shouldNotBeNull()

            run(local, "again@ops.test").code shouldBe 0
            run(local, "again@ops.test").code shouldBe 0

            operatorOf("again@ops.test") shouldBe operator
            column(operator, "status") shouldBe "INVITED"
            events(operator) shouldBe 3
        }

        test("adds a new operator for the address of a removed one") {
            run(local, "back@ops.test").code shouldBe 0
            val removed = operatorOf("back@ops.test").shouldNotBeNull()
            jdbc.update(
                "UPDATE platform.operators SET status = 'REMOVED', invited_until = NULL, approver = false, approver_since = NULL " +
                    "WHERE id = ?",
                removed,
            )

            run(local, "back@ops.test").code shouldBe 0

            val added = operatorOf("back@ops.test").shouldNotBeNull()
            added shouldNotBe removed
            column(removed, "status") shouldBe "REMOVED"
        }

        test("reports an address it may not invite by the rule it breaks, and still invites the others") {
            val run = run(local, "not-an-address", "fine@ops.test")

            run.code shouldBe 1
            run.err shouldBe "refused not-an-address: InvalidOperator"
            run.out shouldContain "invited fine@ops.test"
            jdbc.queryForList("SELECT id FROM platform.operators WHERE display_name = 'not-an-address'").shouldBeEmpty()
        }

        test("refuses an address outside the domains of the local operators") {
            val run = run(local, "ada@platform.example")

            run.code shouldBe 1
            run.err shouldBe "refused ada@platform.example: OperatorEmailDomainRefused"
            operatorOf("ada@platform.example") shouldBe null
        }
    })

private fun randomBytes() = UUID.randomUUID().toString().toByteArray()

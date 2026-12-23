package idp.sharedkernel.migration

import idp.sharedkernel.testing.TestDatabase
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.postgresql.util.PSQLException
import java.util.UUID

class OperatorTablesMigrationTest :
    FunSpec({
        fun literal(value: Any?): String = value?.let { "'$it'" } ?: "NULL"

        class Tables {
            val database = TestDatabase.migrated()
            val owner = database.owner()
            val ops = database.role("ops_runtime")
            val worker = database.role("worker_runtime")
            val app = database.role("app_runtime")

            fun operator(
                email: String = "ada@ops.test",
                name: String = "Ada",
                status: String = "INVITED",
                invitedUntil: String? = "now() + interval '72 hours'",
                addedVia: String = "BREAK_GLASS",
                id: UUID = UUID.randomUUID(),
            ): String =
                """
                INSERT INTO platform.operators (id, display_name, email, status, invited_until, added_by, added_via)
                VALUES ('$id', '$name', '$email', '$status', ${invitedUntil ?: "NULL"}, 'arn:aws:sts::1:assumed-role/cli', '$addedVia')
                """

            fun added(
                email: String = "ada@ops.test",
                name: String = "Ada",
                status: String = "ACTIVE",
            ): UUID = UUID.randomUUID().also { owner.update(operator(email, name, status, id = it)) }

            fun passkey(
                operator: UUID,
                credential: String = "\\x0a",
            ): String =
                """
                INSERT INTO platform.operator_passkeys (id, operator_id, credential_id, attested_data, sign_count, backup_eligible,
                    backed_up)
                VALUES (gen_random_uuid(), '$operator', '$credential', '\x01', 0, false, false)
                """

            fun enrolment(
                operator: UUID,
                hash: String = "\\x0b",
            ): String =
                """
                INSERT INTO platform.operator_enrolments (token_hash, operator_id, expires_at)
                VALUES ('$hash', '$operator', now() + interval '72 hours')
                """

            fun add(
                email: String? = "grace@ops.test",
                name: String? = "Grace",
                status: String = "PENDING",
                target: UUID? = null,
            ): String =
                """
                INSERT INTO platform.operator_changes (id, kind, target_operator_id, display_name, email, status, submitted_by)
                VALUES (gen_random_uuid(), 'ADD', ${literal(target)}, ${literal(name)}, ${literal(email)}, '$status',
                    '${UUID.randomUUID()}')
                """

            fun change(
                kind: String,
                target: UUID?,
                status: String = "PENDING",
            ): String =
                """
                INSERT INTO platform.operator_changes (id, kind, target_operator_id, status, submitted_by)
                VALUES (gen_random_uuid(), '$kind', ${literal(target)}, '$status', '${UUID.randomUUID()}')
                """

            fun changeId(): String = owner.query("SELECT id FROM platform.operator_changes LIMIT 1")
        }

        fun denied(block: () -> Unit) {
            shouldThrow<PSQLException>(block).message shouldContain "permission denied"
        }

        fun violates(
            constraint: String,
            block: () -> Unit,
        ) {
            shouldThrow<PSQLException>(block).message shouldContain constraint
        }

        context("ops_runtime") {
            test("adds an operator and changes its state, but never who it is or how it came") {
                Tables().run {
                    val id = UUID.randomUUID()
                    ops.update(operator(id = id))

                    ops.update(
                        """
                        UPDATE platform.operators
                        SET status = 'ACTIVE', invited_until = NULL, sessions_valid_after = now(), version = version + 1
                        WHERE id = '$id'
                        """,
                    )

                    ops.query("SELECT status || ' ' || version FROM platform.operators") shouldBe "ACTIVE 1"
                    listOf(
                        "email = 'mallory@evil.test'",
                        "display_name = 'Mallory'",
                        "added_by = 'mallory'",
                        "added_via = 'REQUEST'",
                        "created_at = now()",
                    ).forEach { change -> denied { ops.update("UPDATE platform.operators SET $change WHERE id = '$id'") } }
                    denied { ops.update("DELETE FROM platform.operators") }
                }
            }

            test("gives and takes the approver flag with its time, and the two go together") {
                Tables().run {
                    val id = added()

                    ops.update(
                        "UPDATE platform.operators SET approver = true, approver_since = now(), version = version + 1 WHERE id = '$id'",
                    )
                    ops.query("SELECT approver FROM platform.operators WHERE id = '$id'") shouldBe "t"
                    ops.update("UPDATE platform.operators SET approver = false, approver_since = NULL WHERE id = '$id'")

                    ops.query("SELECT approver FROM platform.operators WHERE id = '$id'") shouldBe "f"
                    violates("operators_approver_since") { ops.update("UPDATE platform.operators SET approver = true WHERE id = '$id'") }
                    violates("operators_approver_since") {
                        ops.update("UPDATE platform.operators SET approver_since = now() WHERE id = '$id'")
                    }
                }
            }

            test("stores, counts and deletes passkeys") {
                Tables().run {
                    val id = added()
                    ops.update(passkey(id))

                    ops.update(
                        "UPDATE platform.operator_passkeys SET sign_count = 3, backed_up = true, label = 'key', last_used_at = now()",
                    )

                    ops.query("SELECT sign_count FROM platform.operator_passkeys") shouldBe "3"
                    listOf("credential_id = '\\x0c'", "attested_data = '\\x0c'", "operator_id = gen_random_uuid()").forEach { change ->
                        denied { ops.update("UPDATE platform.operator_passkeys SET $change") }
                    }
                    ops.update("DELETE FROM platform.operator_passkeys WHERE operator_id = '$id'")
                    owner.query("SELECT count(*) FROM platform.operator_passkeys") shouldBe "0"
                }
            }

            test("finds and spends an enrolment, but never issues one") {
                Tables().run {
                    val id = added(status = "INVITED")
                    owner.update(enrolment(id))

                    ops.query("SELECT operator_id FROM platform.operator_enrolments WHERE token_hash = '\\x0b'") shouldBe "$id"
                    denied { ops.update(enrolment(id, hash = "\\x0c")) }
                    denied { ops.update("UPDATE platform.operator_enrolments SET expires_at = now() + interval '1 year'") }
                    ops.update("DELETE FROM platform.operator_enrolments WHERE operator_id = '$id'")
                    owner.query("SELECT count(*) FROM platform.operator_enrolments") shouldBe "0"
                }
            }

            test("submits and decides a change, but never changes what it asks for") {
                Tables().run {
                    ops.update(add())
                    val id = changeId()
                    ops.update("INSERT INTO platform.operator_change_approvals (change_id, approved_by) VALUES ('$id', 'bob')")

                    ops.update(
                        """
                        UPDATE platform.operator_changes
                        SET status = 'REJECTED', decided_by = 'carol', decided_at = now(), reason = 'unknown', version = version + 1
                        WHERE id = '$id' AND version = 0
                        """,
                    )

                    ops.query("SELECT status || ' ' || version FROM platform.operator_changes") shouldBe "REJECTED 1"
                    ops.query("SELECT approved_by FROM platform.operator_change_approvals") shouldBe "bob"
                    ops.update("UPDATE platform.operator_change_approvals SET approved_at = now() + interval '1 minute'")
                    ops.query("SELECT count(*) FROM platform.operator_change_approvals WHERE approved_at > now()") shouldBe "1"
                    listOf(
                        "kind = 'REMOVE'",
                        "target_operator_id = gen_random_uuid()",
                        "display_name = 'Mallory'",
                        "email = 'mallory@evil.test'",
                        "submitted_by = 'mallory'",
                        "created_at = now()",
                    ).forEach { change -> denied { ops.update("UPDATE platform.operator_changes SET $change WHERE id = '$id'") } }
                    denied { ops.update("DELETE FROM platform.operator_changes") }
                    denied { ops.update("UPDATE platform.operator_change_approvals SET approved_by = 'mallory'") }
                    denied { ops.update("DELETE FROM platform.operator_change_approvals") }
                }
            }
        }

        context("worker_runtime") {
            test("reads operators and issues an enrolment, but changes no operator") {
                Tables().run {
                    val id = added(status = "INVITED")

                    worker.query("SELECT email FROM platform.operators WHERE id = '$id'") shouldBe "ada@ops.test"
                    worker.update(enrolment(id))
                    worker.update("DELETE FROM platform.operator_enrolments")

                    owner.query("SELECT count(*) FROM platform.operator_enrolments") shouldBe "0"
                    denied { worker.update(operator(email = "grace@ops.test", name = "Grace")) }
                    denied { worker.update("UPDATE platform.operators SET status = 'ACTIVE'") }
                    denied { worker.update("UPDATE platform.operators SET approver = true, approver_since = now()") }
                    denied { worker.query("SELECT count(*) FROM platform.operator_passkeys") }
                    denied { worker.update(passkey(id)) }
                }
            }

            test("reads no change or approval and writes neither") {
                Tables().run {
                    owner.update(add())
                    val id = changeId()

                    denied { worker.query("SELECT count(*) FROM platform.operator_changes") }
                    denied { worker.query("SELECT count(*) FROM platform.operator_change_approvals") }
                    denied { worker.update(add(email = "linus@ops.test", name = "Linus")) }
                    denied {
                        worker.update("INSERT INTO platform.operator_change_approvals (change_id, approved_by) VALUES ('$id', 'bob')")
                    }
                }
            }
        }

        test("app_runtime reaches none of the tables") {
            Tables().run {
                listOf("operators", "operator_passkeys", "operator_enrolments", "operator_changes", "operator_change_approvals")
                    .forEach { table -> denied { app.query("SELECT count(*) FROM platform.$table") } }
                denied { app.update(operator()) }
            }
        }

        context("operators") {
            test("an email or a display name names one operator, whatever its case") {
                Tables().run {
                    added()

                    violates("operators_email") { owner.update(operator(email = "ADA@ops.test", name = "Grace")) }
                    violates("operators_display_name") { owner.update(operator(email = "grace@ops.test", name = "ADA")) }
                }
            }

            test("a removed operator frees its email and its name") {
                Tables().run {
                    val removed = added()
                    owner.update("UPDATE platform.operators SET status = 'REMOVED' WHERE id = '$removed'")

                    ops.update(operator())

                    owner.query("SELECT count(*) FROM platform.operators WHERE email = 'ada@ops.test'") shouldBe "2"
                }
            }

            test("a removed operator cannot come back while another holds its email") {
                Tables().run {
                    val removed = added()
                    owner.update("UPDATE platform.operators SET status = 'REMOVED' WHERE id = '$removed'")
                    added()

                    violates("operators_email") {
                        owner.update("UPDATE platform.operators SET status = 'ACTIVE' WHERE id = '$removed'")
                    }
                }
            }

            test("an unknown status or way of adding is refused") {
                Tables().run {
                    violates("operators_status_check") { owner.update(operator(status = "SUSPENDED")) }
                    violates("operators_added_via_check") { owner.update(operator(addedVia = "SEED")) }
                }
            }

            test("an operator is no approver by default, and a removed one is never one") {
                Tables().run {
                    val id = added()

                    owner.query("SELECT approver::text || coalesce(approver_since::text, '-') FROM platform.operators") shouldBe "false-"
                    owner.update("UPDATE platform.operators SET approver = true, approver_since = now() WHERE id = '$id'")
                    violates("operators_removed_approver") {
                        owner.update("UPDATE platform.operators SET status = 'REMOVED' WHERE id = '$id'")
                    }
                    owner.update(
                        "UPDATE platform.operators SET status = 'REMOVED', approver = false, approver_since = NULL WHERE id = '$id'",
                    )
                }
            }

            test("an invited operator has an invitation that ends") {
                Tables().run {
                    violates("operators_invited_until") { owner.update(operator(invitedUntil = null)) }
                    owner.update(operator(status = "ACTIVE", invitedUntil = null))
                }
            }

            test("a passkey belongs to an operator, and a credential to one passkey") {
                Tables().run {
                    val id = added()
                    owner.update(passkey(id))

                    violates("operator_passkeys_credential_id_key") { owner.update(passkey(id)) }
                    violates("operator_passkeys_operator_id_fkey") { owner.update(passkey(UUID.randomUUID(), "\\x0c")) }
                    violates("operator_enrolments_operator_id_fkey") { owner.update(enrolment(UUID.randomUUID())) }
                }
            }
        }

        context("operator changes") {
            test("an addition needs a name and an address and no target, another kind needs its target") {
                Tables().run {
                    val target = added()

                    violates("operator_changes_add_fields") { owner.update(add(email = null)) }
                    violates("operator_changes_add_fields") { owner.update(add(name = null)) }
                    violates("operator_changes_add_fields") { owner.update(add(target = target)) }
                    listOf("REENROL", "REMOVE").forEach { kind ->
                        violates("operator_changes_target") { owner.update(change(kind, null)) }
                    }
                    violates("operator_changes_target_operator_id_fkey") { owner.update(change("REMOVE", UUID.randomUUID())) }
                }
            }

            test("an unknown kind or status is refused") {
                Tables().run {
                    val target = added()

                    violates("operator_changes_kind_check") { owner.update(change("PROMOTE", target)) }
                    violates("operator_changes_status_check") { owner.update(change("REMOVE", target, status = "APPLIED")) }
                }
            }

            test("a rejection needs its reason") {
                Tables().run {
                    violates("operator_changes_rejected_reason") { owner.update(add(status = "REJECTED")) }
                    owner.update(add())
                    violates("operator_changes_rejected_reason") {
                        owner.update("UPDATE platform.operator_changes SET status = 'REJECTED'")
                    }
                    owner.update("UPDATE platform.operator_changes SET status = 'REJECTED', reason = 'duplicate'")
                }
            }

            test("one operator has one pending change, and one address or name one pending addition") {
                Tables().run {
                    val target = added()

                    owner.update(change("REENROL", target))
                    violates("operator_changes_pending_target") { owner.update(change("REMOVE", target)) }
                    owner.update(add())
                    violates("operator_changes_pending_email") { owner.update(add(name = "Linus")) }
                    violates("operator_changes_pending_display_name") { owner.update(add(email = "GRACE.H@ops.test", name = "GRACE")) }
                }
            }

            test("a decided change blocks nothing") {
                Tables().run {
                    val target = added()

                    owner.update(change("REMOVE", target, status = "CANCELLED"))
                    owner.update(change("REMOVE", target))
                    owner.update(add(status = "APPROVED"))
                    owner.update(add())

                    owner.query("SELECT count(*) FROM platform.operator_changes") shouldBe "4"
                }
            }

            test("an operator approves a change once") {
                Tables().run {
                    owner.update(add())
                    val id = changeId()
                    val approve = "INSERT INTO platform.operator_change_approvals (change_id, approved_by) VALUES ('$id', 'bob')"

                    owner.update(approve)
                    violates("operator_change_approvals_pkey") { owner.update(approve) }
                    violates("operator_change_approvals_change_id_fkey") {
                        owner.update(
                            "INSERT INTO platform.operator_change_approvals (change_id, approved_by) VALUES (gen_random_uuid(), 'bob')",
                        )
                    }
                }
            }
        }
    })

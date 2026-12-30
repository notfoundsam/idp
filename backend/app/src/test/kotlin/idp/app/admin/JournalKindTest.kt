package idp.app.admin

import idp.audience.admin.application.query.JournalKind
import idp.sharedkernel.testing.OpenApiContract
import idp.sharedkernel.testing.asMap
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import java.io.File

private val ACTION = Regex(""""([a-z_]+\.[a-z_]+)"""")

private const val SEALED_FIELD = "_ciphertext"

/** What writes to the journal of a tenant. `tenancy`, `operators` and `catalog` write to the operator journal alone. */
private val WRITERS =
    listOf("shared-kernel", "app", "worker", "audience/account", "audience/admin", "audience/login", "audience/product", "audience/scim") +
        listOf("audit", "authentication", "federation", "identity", "outbound").map { "modules/$it" }

/** Strings of the same shape in the same files that no record carries: events and a refusal of `ops`. */
private val NO_ACTIONS =
    setOf(
        "user.invited",
        "user.changed",
        "group.members_changed",
        "access.approver_required",
        "directory_token.expiring",
        "user_import.batch_due",
        "user_import.check_due",
    )

class JournalKindTest :
    FunSpec({
        val known = JournalKind.entries.flatMap { it.actions }

        test("an action has one kind") {
            known
                .groupingBy { it }
                .eachCount()
                .filterValues { it > 1 }
                .keys
                .shouldBeEmpty()
        }

        test("the contract lists the same kinds and actions") {
            val contract = OpenApiContract(File("../../contracts/openapi/admin.yaml"))

            contract.schema("JournalKind").asMap()["enum"] shouldBe JournalKind.entries.map { it.name }
            contract.schema("AuditAction").asMap()["enum"] shouldBe known
        }

        test("every action the code writes has a kind") {
            val written =
                WRITERS
                    .flatMap { module ->
                        File("../$module/src/main/kotlin").walk().filter {
                            it.extension == "kt" &&
                                it.name != "JournalKind.kt"
                        }
                    }.map { it.readText() }
                    .filter { "AuditRecord(" in it || "object IdentityEvents" in it || "object AuthenticationEvents" in it }
                    .flatMap { source -> ACTION.findAll(source).map { it.groupValues[1] } }
                    .filterNot { it.endsWith(SEALED_FIELD) }
                    .toSet()

            written.shouldNotBeEmpty()
            (written - known.toSet() - NO_ACTIONS).shouldBeEmpty()
        }
    })

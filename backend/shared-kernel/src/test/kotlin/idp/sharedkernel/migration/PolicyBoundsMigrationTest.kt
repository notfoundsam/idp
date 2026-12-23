package idp.sharedkernel.migration

import idp.sharedkernel.testing.TestDatabase
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.sql.SQLException

class PolicyBoundsMigrationTest :
    FunSpec({
        val database = TestDatabase.migrated()
        val owner = database.owner()

        fun newTenantSchema() = TenantSchema(database.tenantSchema()).name

        fun policy(schema: String) =
            owner.query(
                """SELECT session_idle_seconds || '/' || session_absolute_seconds || '/' || version FROM "$schema".tenant_policies""",
            )

        test("a new tenant starts with the default policy inside the bounds") {
            policy(newTenantSchema()) shouldBe "1800/43200/0"
        }

        test("the database refuses a policy outside the bounds") {
            val schema = newTenantSchema()

            listOf(
                "session_idle_seconds = 299",
                "session_idle_seconds = 3601, session_absolute_seconds = 7200",
                "session_absolute_seconds = 86401",
                "session_absolute_seconds = 1000",
            ).forEach { change ->
                val failure = shouldThrow<SQLException> { owner.update("""UPDATE "$schema".tenant_policies SET $change""") }
                failure.message shouldContain "_in_bounds"
            }
            policy(schema) shouldBe "1800/43200/0"
        }
    })

package idp.sharedkernel.migration

import idp.sharedkernel.testing.TestDatabase
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import org.springframework.jdbc.core.JdbcTemplate

private fun JdbcTemplate.tables(schema: String): List<String> =
    queryForList("SELECT tablename FROM pg_tables WHERE schemaname = ?", String::class.java, schema).filterNotNull()

private fun JdbcTemplate.tablesWithoutPrimaryKey(schema: String): List<String> =
    queryForList(
        """
        SELECT c.relname
        FROM pg_class c
        JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = ? AND c.relkind IN ('r', 'p')
            AND NOT EXISTS (SELECT 1 FROM pg_index i WHERE i.indrelid = c.oid AND i.indisprimary)
        """,
        String::class.java,
        schema,
    ).filterNotNull()

/**
 * A Blue/Green upgrade to a new major version of Postgres replicates logically, which refuses every UPDATE and DELETE of a
 * table without a primary key, see infra/terraform/README.md.
 */
class PrimaryKeysTest :
    FunSpec({
        test("every table of the platform schema has a primary key") {
            val sql = JdbcTemplate(TestDatabase.migrated().superuser())

            sql.tables("platform") shouldContain "tenants"
            sql.tablesWithoutPrimaryKey("platform").shouldBeEmpty()
        }

        test("every table of a tenant schema has a primary key") {
            val database = TestDatabase.migrated()
            val schema = TenantSchema(database.tenantSchema()).name
            val sql = JdbcTemplate(database.superuser())

            sql.tables(schema) shouldContain "users"
            sql.tablesWithoutPrimaryKey(schema).shouldBeEmpty()
        }

        test("a table without a primary key is found, a unique column or not") {
            val database = TestDatabase.migrated()
            val schema = TenantSchema(database.tenantSchema()).name
            val sql = JdbcTemplate(database.superuser())

            sql.execute("CREATE TABLE platform.keyless (id integer NOT NULL UNIQUE)")
            sql.execute("""CREATE TABLE "$schema".keyless (id integer)""")

            sql.tablesWithoutPrimaryKey("platform") shouldContainExactly listOf("keyless")
            sql.tablesWithoutPrimaryKey(schema) shouldContainExactly listOf("keyless")
        }
    })

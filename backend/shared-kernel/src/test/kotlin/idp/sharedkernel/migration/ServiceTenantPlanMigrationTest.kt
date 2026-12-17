package idp.sharedkernel.migration

import idp.sharedkernel.testing.TestDatabase
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.flywaydb.core.Flyway
import java.util.UUID

private const val BEFORE_BACKFILL = "7"

class ServiceTenantPlanMigrationTest :
    FunSpec({
        val owner = TestDatabase.create().owner()

        fun platform(target: String? = null) =
            Flyway
                .configure(javaClass.classLoader)
                .dataSource(owner)
                .locations("classpath:db/platform")
                .defaultSchema("platform")
                .schemas("platform")
                .apply { target?.let(::target) }
                .load()

        platform(BEFORE_BACKFILL).migrate()

        fun applied(subdomain: String): UUID {
            val id = UUID.randomUUID()
            owner.update("INSERT INTO platform.tenants (id, name, status) VALUES ('$id', '$subdomain', 'ACTIVE')")
            owner.update(
                """
                INSERT INTO platform.tenant_applications (id, company_name, requested_subdomain, status, tenant_id)
                VALUES ('${UUID.randomUUID()}', '$subdomain', '$subdomain', 'APPROVED', '$id')
                """,
            )
            return id
        }

        val service = applied("ops-sso")
        val customer = applied("acme")
        platform().migrate()

        fun plan(id: UUID) = owner.query("SELECT plan FROM platform.tenants WHERE id = '$id'")

        test("the service tenant bootstrapped before plans gets the hub") {
            plan(service) shouldBe "HUB"
        }

        test("a customer tenant starts on the free plan") {
            plan(customer) shouldBe "FREE"
        }
    })

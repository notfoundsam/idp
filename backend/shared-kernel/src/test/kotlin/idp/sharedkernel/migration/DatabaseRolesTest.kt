package idp.sharedkernel.migration

import idp.sharedkernel.testing.TestDatabase
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.nondeterministic.eventuallyConfig
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.postgresql.util.PSQLException
import org.postgresql.util.PSQLState
import java.util.UUID
import java.util.concurrent.CompletableFuture
import javax.sql.DataSource
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class DatabaseRolesTest :
    FunSpec({
        class Fixture {
            val database = TestDatabase.create()
            val owner = database.owner()
            val tenantId: UUID = UUID.randomUUID()
            val tenant: TenantSchema

            init {
                TenantMigrationRunner(owner).migrateAll()
                owner.update("INSERT INTO platform.tenants (id, name, status) VALUES ('$tenantId', 'tenant', 'PROVISIONING')")
                tenant = TenantSchemaFactory(owner).create(tenantId)
                TenantMigrationRunner(owner).migrateTenant(tenantId)
                owner.update("""CREATE TABLE "${tenant.name}".fixture (id int)""")
            }
        }

        fun denied(block: () -> Unit) {
            shouldThrow<PSQLException>(block).message shouldContain "permission denied"
        }

        fun DataSource.asRole(
            role: String,
            sql: String,
        ) {
            connection.use {
                it.createStatement().use { statement ->
                    statement.execute("""SET ROLE "$role"""")
                    statement.execute(sql)
                }
            }
        }

        context("timeouts of the runtime roles") {
            val timeouts =
                mapOf(
                    "app_runtime" to listOf("statement_timeout=5s", "idle_in_transaction_session_timeout=10s"),
                    "ops_runtime" to listOf("statement_timeout=10s", "idle_in_transaction_session_timeout=30s"),
                    "worker_runtime" to listOf("statement_timeout=60s", "idle_in_transaction_session_timeout=60s"),
                )

            test("each runtime role carries its own, idp_owner and provisioner none") {
                val owner = TestDatabase.migrated().owner()

                fun settings(role: String) =
                    owner.query("SELECT coalesce(array_to_string(rolconfig, ','), '') FROM pg_roles WHERE rolname = '$role'")

                timeouts.forEach { (role, expected) -> settings(role).split(",") shouldContainExactlyInAnyOrder expected }
                listOf("idp_owner", "provisioner").forEach { settings(it) shouldBe "" }
            }

            test("the sessions of each run with them") {
                val database = TestDatabase.migrated()

                timeouts.forEach { (role, expected) ->
                    val pool = database.role(role)
                    expected.map { it.split("=") }.forEach { (setting, value) ->
                        pool.query("SELECT current_setting('$setting')::interval = '$value'::interval") shouldBe "t"
                    }
                }
            }

            // Only the shortest timeout is waited for: the longest is a minute, and Postgres enforces them all alike.
            test("a statement past its timeout is cancelled under app_runtime") {
                val pool = TestDatabase.migrated().role("app_runtime")

                shouldThrow<PSQLException> { pool.query("SELECT pg_sleep(30)") }.sqlState shouldBe PSQLState.QUERY_CANCELED.state
            }

            test("an idle transaction past its timeout ends the session of app_runtime") {
                val database = TestDatabase.migrated()
                val superuser = database.superuser()

                database.role("app_runtime").connection.use { connection ->
                    connection.autoCommit = false
                    val statement = connection.createStatement()
                    val pid =
                        statement.executeQuery("SELECT pg_backend_pid()").use {
                            it.next()
                            it.getInt(1)
                        }
                    val sessions = "SELECT count(*) FROM pg_stat_activity WHERE pid = $pid"
                    superuser.query(sessions) shouldBe "1"

                    eventually(
                        eventuallyConfig {
                            duration = 60.seconds
                            interval = 500.milliseconds
                        },
                    ) { superuser.query(sessions) shouldBe "0" }

                    shouldThrow<PSQLException> { statement.execute("SELECT 1") }
                }
            }
        }

        test("app_runtime sees no tenant schema without SET ROLE") {
            Fixture().run {
                denied { database.role("app_runtime").query("""SELECT count(*) FROM "${tenant.name}".fixture""") }
            }
        }

        test("worker_runtime sees no tenant schema without SET ROLE") {
            Fixture().run {
                denied { database.role("worker_runtime").query("""SELECT count(*) FROM "${tenant.name}".fixture""") }
            }
        }

        test("app_runtime and worker_runtime enter a tenant through SET ROLE") {
            Fixture().run {
                listOf("app_runtime", "worker_runtime").forEach {
                    database.role(it).asRole(tenant.name, """INSERT INTO "${tenant.name}".fixture VALUES (1)""")
                }
                owner.query("""SELECT count(*) FROM "${tenant.name}".fixture""") shouldBe "2"
            }
        }

        test("ops_runtime cannot enter a tenant") {
            Fixture().run {
                denied { database.role("ops_runtime").asRole(tenant.name, "SELECT 1") }
            }
        }

        test("idp_owner can enter a tenant") {
            Fixture().run {
                owner.asRole(tenant.name, """SELECT count(*) FROM "${tenant.name}".fixture""")
            }
        }

        test("a tenant role cannot alter or drop tables of its schema") {
            Fixture().run {
                val app = database.role("app_runtime")
                shouldThrow<PSQLException> {
                    app.asRole(tenant.name, """ALTER TABLE "${tenant.name}".fixture ADD COLUMN extra int""")
                }.message shouldContain "must be owner"
                shouldThrow<PSQLException> {
                    app.asRole(tenant.name, """DROP TABLE "${tenant.name}".fixture""")
                }.message shouldContain "must be owner"
            }
        }

        test("a tenant role gets exactly DML on a new table") {
            Fixture().run {
                owner.query(
                    """
                    SELECT string_agg(privilege_type, ',' ORDER BY privilege_type)
                    FROM information_schema.role_table_grants
                    WHERE grantee = '${tenant.name}' AND table_schema = '${tenant.name}' AND table_name = 'fixture'
                    """,
                ) shouldBe "DELETE,INSERT,SELECT,UPDATE"
            }
        }

        test("a tenant role cannot create tables or touch the migration history") {
            Fixture().run {
                val app = database.role("app_runtime")
                denied { app.asRole(tenant.name, """CREATE TABLE "${tenant.name}".extra (id int)""") }
                denied { app.asRole(tenant.name, """SELECT * FROM "${tenant.name}".flyway_schema_history""") }
            }
        }

        test("a tenant role cannot reach another tenant") {
            Fixture().run {
                val other = UUID.randomUUID()
                val otherSchema = TenantSchemaFactory(owner).create(other)
                TenantMigrationRunner(owner).migrateTenant(other)
                owner.update("""CREATE TABLE "${otherSchema.name}".fixture (id int)""")
                denied {
                    database.role("app_runtime").asRole(tenant.name, """SELECT * FROM "${otherSchema.name}".fixture""")
                }
            }
        }

        test("a tenant role only inserts into the outbox") {
            Fixture().run {
                val app = database.role("app_runtime")
                val event =
                    """
                    INSERT INTO platform.outbox (id, tenant_id, aggregate_type, aggregate_id, aggregate_version, event_type, correlation_id)
                    VALUES (gen_random_uuid(), '$tenantId', 'tenant', '$tenantId', 1, 'created', gen_random_uuid())
                    """
                app.asRole(tenant.name, event)
                denied { app.asRole(tenant.name, "SELECT * FROM platform.outbox") }
                denied { app.asRole(tenant.name, "SELECT * FROM platform.tenants") }
            }
        }

        test("a tenant role reaches no table of operators or of the catalog") {
            Fixture().run {
                listOf(
                    "operators",
                    "operator_passkeys",
                    "operator_enrolments",
                    "operator_changes",
                    "operator_change_approvals",
                    "tenant_products",
                    "catalog_products",
                    "catalog_product_keys",
                    "catalog_changes",
                    "catalog_change_approvals",
                ).forEach { table -> denied { database.role("app_runtime").asRole(tenant.name, "SELECT * FROM platform.$table") } }
            }
        }

        test("app_runtime reads tenants but not applications") {
            Fixture().run {
                val app = database.role("app_runtime")
                app.query("SELECT count(*) FROM platform.tenants") shouldBe "1"
                app.query("SELECT count(*) FROM platform.tenant_domains") shouldBe "0"
                denied { app.query("SELECT count(*) FROM platform.tenant_requests") }
                denied { app.query("SELECT count(*) FROM platform.operator_audit") }
                denied { app.query("SELECT count(*) FROM platform.scheduled_locks") }
                denied { app.update("UPDATE platform.tenants SET name = 'x'") }
                denied { app.update("CREATE TABLE platform.extra (id int)") }
            }
        }

        context("plans, grants and overrides") {
            val tables = listOf("tenant_feature_grants", "tenant_limit_overrides")

            fun Fixture.write(table: String) =
                when (table) {
                    "tenant_feature_grants" ->
                        "INSERT INTO platform.tenant_feature_grants (tenant_id, feature) VALUES ('$tenantId', 'GROUPS')"
                    else ->
                        "INSERT INTO platform.tenant_limit_overrides (tenant_id, limit_name, value) VALUES ('$tenantId', 'MAX_USERS', 5)"
                }

            listOf("app_runtime", "worker_runtime").forEach { role ->
                test("$role reads them and the plan, and changes none") {
                    Fixture().run {
                        val runtime = database.role(role)
                        runtime.query("SELECT plan FROM platform.tenants") shouldBe "FREE"
                        tables.forEach { table ->
                            runtime.query("SELECT count(*) FROM platform.$table") shouldBe "0"
                            denied { runtime.update(write(table)) }
                            denied { runtime.update("DELETE FROM platform.$table") }
                        }
                    }
                }
            }

            test("ops_runtime reads and writes them and changes the plan") {
                Fixture().run {
                    val ops = database.role("ops_runtime")
                    ops.update("UPDATE platform.tenants SET plan = 'HUB' WHERE id = '$tenantId'")
                    tables.forEach { table ->
                        ops.update(write(table))
                        ops.update("UPDATE platform.$table SET created_at = now()")
                        ops.query("SELECT count(*) FROM platform.$table") shouldBe "1"
                        ops.update("DELETE FROM platform.$table")
                    }
                    owner.query("SELECT plan FROM platform.tenants") shouldBe "HUB"
                }
            }

            test("a tenant role sees none of them") {
                Fixture().run {
                    tables.forEach { table ->
                        denied { database.role("app_runtime").asRole(tenant.name, "SELECT * FROM platform.$table") }
                    }
                }
            }

            test("a new tenant is on FREE, and an override cannot be negative") {
                Fixture().run {
                    owner.query("SELECT plan FROM platform.tenants WHERE id = '$tenantId'") shouldBe "FREE"
                    shouldThrow<PSQLException> {
                        owner.update(
                            "INSERT INTO platform.tenant_limit_overrides (tenant_id, limit_name, value) VALUES ('$tenantId', 'MAX_USERS', -1)",
                        )
                    }.message shouldContain "check constraint"
                }
            }
        }

        context("tenant requests and approvals") {
            class Requests {
                val database = TestDatabase.migrated()
                val owner = database.owner()
                val ops = database.role("ops_runtime")
                val worker = database.role("worker_runtime")
                val tenantId: UUID = UUID.randomUUID()

                init {
                    owner.update("INSERT INTO platform.tenants (id, name, status) VALUES ('$tenantId', 'tenant', 'ACTIVE')")
                }

                fun create(
                    subdomain: String? = "acme",
                    status: String = "PENDING",
                ): String =
                    """
                    INSERT INTO platform.tenant_requests (id, kind, status, author, company_name, subdomain, plan, grants, overrides,
                        contact_ciphertext, contact_domain)
                    VALUES (gen_random_uuid(), 'CREATE', '$status', 'alice@ops.test', 'Acme', ${subdomain?.let { "'$it'" }}, 'FREE',
                        '{CUSTOM_SUBDOMAIN}', '{"MAX_USERS": 5}', '\x01', 'acme.com')
                    """

                fun entitlements(): String =
                    """
                    INSERT INTO platform.tenant_requests (id, kind, status, author, tenant_id, plan, grants, overrides, from_plan,
                        from_grants, from_overrides)
                    VALUES (gen_random_uuid(), 'ENTITLEMENTS', 'PENDING', 'alice@ops.test', '$tenantId', 'HUB', '{}', '{}', 'FREE',
                        '{}', '{}')
                    """

                fun reinvite(): String =
                    """
                    INSERT INTO platform.tenant_requests (id, kind, status, author, tenant_id, contact_ciphertext, contact_domain)
                    VALUES (gen_random_uuid(), 'REINVITE', 'PENDING', 'alice@ops.test', '$tenantId', '\x01', 'acme.com')
                    """

                fun request(): String = owner.query("SELECT id FROM platform.tenant_requests LIMIT 1")
            }

            fun violates(
                constraint: String,
                block: () -> Unit,
            ) {
                shouldThrow<PSQLException>(block).message shouldContain constraint
            }

            test("ops_runtime stores a request and its approvals but cannot read the contact back") {
                Requests().run {
                    ops.update(create())
                    val id = request()
                    ops.update("INSERT INTO platform.tenant_request_approvals (request_id, operator) VALUES ('$id', 'bob@ops.test')")

                    ops.query("SELECT contact_domain FROM platform.tenant_requests WHERE id = '$id'") shouldBe "acme.com"
                    ops.query("SELECT via_cli FROM platform.tenant_requests WHERE id = '$id'") shouldBe "f"
                    ops.query("SELECT operator FROM platform.tenant_request_approvals") shouldBe "bob@ops.test"
                    ops.update("UPDATE platform.tenant_request_approvals SET approved_at = now() + interval '1 minute'")
                    ops.query("SELECT count(*) FROM platform.tenant_request_approvals WHERE approved_at > now()") shouldBe "1"
                    denied { ops.update("UPDATE platform.tenant_request_approvals SET operator = 'mallory'") }
                    denied { ops.query("SELECT contact_ciphertext FROM platform.tenant_requests") }
                    denied { ops.query("SELECT * FROM platform.tenant_requests") }
                }
            }

            test("ops_runtime decides a request but cannot change what it asks for") {
                Requests().run {
                    ops.update(create())
                    val id = request()

                    ops.update(
                        """
                        UPDATE platform.tenant_requests
                        SET status = 'APPROVED', decided_by = 'bob@ops.test', decided_at = now(), reason = 'ok',
                            tenant_id = '$tenantId', version = version + 1
                        WHERE id = '$id' AND version = 0
                        """,
                    )

                    owner.query("SELECT status || ' ' || version FROM platform.tenant_requests") shouldBe "APPROVED 1"
                    listOf(
                        "kind = 'REINVITE'",
                        "author = 'mallory'",
                        "via_cli = true",
                        "company_name = 'x'",
                        "customer_ref = 'x'",
                        "subdomain = 'x'",
                        "plan = 'HUB'",
                        "grants = '{}'",
                        "overrides = '{}'",
                        "from_plan = 'HUB'",
                        "from_grants = '{}'",
                        "from_overrides = '{}'",
                        "created_at = now()",
                    ).forEach { change -> denied { ops.update("UPDATE platform.tenant_requests SET $change WHERE id = '$id'") } }
                    denied { ops.update("DELETE FROM platform.tenant_requests") }
                    denied { ops.update("UPDATE platform.tenant_request_approvals SET operator = 'x'") }
                    denied { ops.update("DELETE FROM platform.tenant_request_approvals") }
                }
            }

            test("ops_runtime erases the contact of a request it closes, and still cannot read it") {
                Requests().run {
                    ops.update(create())
                    val id = request()

                    ops.update("UPDATE platform.tenant_requests SET contact_ciphertext = NULL, contact_domain = NULL WHERE id = '$id'")

                    owner.query("SELECT count(*) FROM platform.tenant_requests WHERE contact_ciphertext IS NULL") shouldBe "1"
                    denied { ops.query("SELECT contact_ciphertext FROM platform.tenant_requests") }
                }
            }

            test("no role changes a contact after the submit, it only erases it") {
                Requests().run {
                    owner.update(reinvite())
                    val id = request()

                    listOf(ops, worker, owner).forEach { role ->
                        listOf("contact_ciphertext = '\\x02'", "contact_domain = 'evil.example'").forEach { change ->
                            shouldThrow<PSQLException> {
                                role.update("UPDATE platform.tenant_requests SET $change WHERE id = '$id'")
                            }.message shouldContain "can only be erased"
                        }
                    }
                    owner.update("UPDATE platform.tenant_requests SET contact_domain = 'acme.com', status = 'CANCELLED' WHERE id = '$id'")
                    owner.query("SELECT status FROM platform.tenant_requests") shouldBe "CANCELLED"
                }
            }

            test("worker_runtime reads the contact and erases it, but cannot decide a request") {
                Requests().run {
                    owner.update(reinvite())
                    val id = request()

                    worker.query("SELECT encode(contact_ciphertext, 'hex') FROM platform.tenant_requests WHERE id = '$id'") shouldBe "01"
                    worker.update(
                        "UPDATE platform.tenant_requests SET contact_ciphertext = NULL, contact_domain = NULL WHERE id = '$id'",
                    )

                    owner.query("SELECT count(*) FROM platform.tenant_requests WHERE contact_domain IS NULL") shouldBe "1"
                    listOf(
                        "decided_by = 'mallory'",
                        "decided_at = now()",
                        "reason = 'x'",
                        "tenant_id = NULL",
                        "author = 'mallory'",
                        "kind = 'CREATE'",
                        "effective_at = now()",
                        "vetoed_by = 'mallory'",
                        "vetoed_at = now()",
                        "veto_reason = 'x'",
                    ).forEach { change -> denied { worker.update("UPDATE platform.tenant_requests SET $change WHERE id = '$id'") } }
                    denied { worker.update(reinvite()) }
                    denied { worker.update("DELETE FROM platform.tenant_requests") }
                    denied { worker.update("INSERT INTO platform.tenant_request_approvals (request_id, operator) VALUES ('$id', 'x')") }
                    denied { worker.update("UPDATE platform.tenant_request_approvals SET approved_at = now()") }
                    denied { worker.update("DELETE FROM platform.tenant_request_approvals") }
                }
            }

            test("worker_runtime reads a scheduled request with its approvals, and writes only its outcome") {
                Requests().run {
                    owner.update(reinvite())
                    val id = request()
                    owner.update(
                        """
                        UPDATE platform.tenant_requests
                        SET status = 'SCHEDULED', decided_by = 'bob', decided_at = now(), effective_at = now(), version = 1
                        WHERE id = '$id'
                        """,
                    )
                    owner.update("INSERT INTO platform.tenant_request_approvals (request_id, operator) VALUES ('$id', 'bob')")

                    worker.query("SELECT status || ' ' || decided_by || ' ' || version FROM platform.tenant_requests") shouldBe
                        "SCHEDULED bob 1"
                    worker.query("SELECT count(*) FROM platform.tenant_requests WHERE effective_at IS NOT NULL") shouldBe "1"
                    worker.query("SELECT count(*) FROM platform.tenant_requests WHERE vetoed_by IS NULL AND failure IS NULL") shouldBe "1"
                    worker.query("SELECT operator FROM platform.tenant_request_approvals WHERE request_id = '$id'") shouldBe "bob"
                    worker.query("SELECT id FROM platform.tenant_requests WHERE id = '$id' FOR UPDATE") shouldBe id
                    worker.update(
                        """
                        UPDATE platform.tenant_requests SET status = 'FAILED', failure = 'gone', version = version + 1
                        WHERE id = '$id' AND version = 1
                        """,
                    )

                    owner.query("SELECT status || ' ' || failure || ' ' || version FROM platform.tenant_requests") shouldBe "FAILED gone 2"
                }
            }

            test("ops_runtime schedules and vetoes a request, but never writes why it failed") {
                Requests().run {
                    owner.update(reinvite())
                    val id = request()

                    ops.update(
                        "UPDATE platform.tenant_requests SET status = 'SCHEDULED', decided_by = 'bob', effective_at = now() WHERE id = '$id'",
                    )
                    ops.update(
                        """
                        UPDATE platform.tenant_requests SET status = 'VETOED', vetoed_by = 'carol', vetoed_at = now(), veto_reason = 'no'
                        WHERE id = '$id'
                        """,
                    )

                    ops.query("SELECT status || ' ' || vetoed_by || ' ' || veto_reason FROM platform.tenant_requests") shouldBe
                        "VETOED carol no"
                    ops.query("SELECT count(*) FROM platform.tenant_requests WHERE effective_at IS NOT NULL AND failure IS NULL") shouldBe
                        "1"
                    denied { ops.update("UPDATE platform.tenant_requests SET failure = 'x' WHERE id = '$id'") }
                }
            }

            test("only a re-invite waits for its time, and each delayed status keeps what it needs") {
                Requests().run {
                    owner.update(reinvite())
                    owner.update(entitlements())
                    val reinvite = owner.query("SELECT id FROM platform.tenant_requests WHERE kind = 'REINVITE'")
                    val other = owner.query("SELECT id FROM platform.tenant_requests WHERE kind = 'ENTITLEMENTS'")

                    fun set(
                        id: String,
                        change: String,
                    ) = owner.update("UPDATE platform.tenant_requests SET $change WHERE id = '$id'")

                    violates("tenant_requests_scheduled_effective_at") { set(reinvite, "status = 'SCHEDULED'") }
                    violates("tenant_requests_vetoed_reason") { set(reinvite, "status = 'VETOED', vetoed_by = 'x', vetoed_at = now()") }
                    violates("tenant_requests_failed_failure") { set(reinvite, "status = 'FAILED'") }
                    listOf(
                        "status = 'SCHEDULED', effective_at = now()",
                        "status = 'VETOED', vetoed_by = 'x', vetoed_at = now(), veto_reason = 'x'",
                        "status = 'FAILED', failure = 'x'",
                    ).forEach { change ->
                        violates("tenant_requests_delayed_kind") { set(other, change) }
                        set(reinvite, change)
                    }
                    violates("tenant_requests_status_check") { set(reinvite, "status = 'DUE'") }
                }
            }

            test("app_runtime reads neither table") {
                Requests().run {
                    val app = database.role("app_runtime")
                    denied { app.query("SELECT count(*) FROM platform.tenant_requests") }
                    denied { app.query("SELECT count(*) FROM platform.tenant_request_approvals") }
                    denied { app.update(reinvite()) }
                }
            }

            test("a creation needs its subdomain, and another kind needs its tenant") {
                Requests().run {
                    violates("tenant_requests_create_fields") { owner.update(create(subdomain = null)) }
                    violates("tenant_requests_tenant") { owner.update(reinvite().replace("'$tenantId'", "NULL")) }
                    violates("tenant_requests_entitlements_fields") {
                        owner.update(entitlements().replace("'FREE'", "NULL"))
                    }
                }
            }

            test("a rejection needs its reason") {
                Requests().run {
                    violates("tenant_requests_rejected_reason") { owner.update(create(status = "REJECTED")) }
                    owner.update(create())
                    violates("tenant_requests_rejected_reason") {
                        owner.update("UPDATE platform.tenant_requests SET status = 'REJECTED'")
                    }
                    owner.update("UPDATE platform.tenant_requests SET status = 'REJECTED', reason = 'duplicate'")
                }
            }

            test("an approver is stored in lower case and approves once") {
                Requests().run {
                    owner.update(create())
                    val id = request()
                    val approve = { operator: String ->
                        "INSERT INTO platform.tenant_request_approvals (request_id, operator) VALUES ('$id', '$operator')"
                    }

                    violates("tenant_request_approvals_operator_check") { owner.update(approve("Bob@ops.test")) }
                    owner.update(approve("bob@ops.test"))
                    violates("tenant_request_approvals_pkey") { owner.update(approve("bob@ops.test")) }
                }
            }

            test("one tenant has one pending entitlement change, and one subdomain one pending creation") {
                Requests().run {
                    owner.update(entitlements())
                    violates("tenant_requests_pending_entitlements") { owner.update(entitlements()) }
                    owner.update(create())
                    violates("tenant_requests_pending_subdomain") { owner.update(create()) }
                }
            }

            test("a decided request blocks nothing, and re-invites of one tenant wait side by side") {
                Requests().run {
                    owner.update(create(status = "CANCELLED"))
                    owner.update(create())
                    owner.update(reinvite())
                    owner.update(reinvite())

                    owner.query("SELECT count(*) FROM platform.tenant_requests") shouldBe "4"
                }
            }
        }

        test("ops_runtime stays inside platform") {
            Fixture().run {
                val ops = database.role("ops_runtime")
                ops.query("SELECT count(*) FROM platform.tenant_domains") shouldBe "0"
                ops.update("INSERT INTO platform.operator_audit (actor, action) VALUES ('operator', 'approved')")
                denied { ops.update("DELETE FROM platform.operator_audit") }
                denied { ops.query("SELECT count(*) FROM platform.outbox") }
                denied { ops.query("SELECT count(*) FROM platform.scheduled_locks") }
                denied { ops.query("""SELECT count(*) FROM "${tenant.name}".fixture""") }
            }
        }

        test("runtime roles cannot use the public schema") {
            Fixture().run {
                denied { database.role("app_runtime").update("CREATE TABLE public.x (id int)") }
                denied { database.role("worker_runtime").query("SELECT count(*) FROM public.x") }
            }
        }

        test("provisioner creates a tenant as idp_owner") {
            Fixture().run {
                val id = UUID.randomUUID()
                val provisioner = database.role("provisioner", options = "-c role=idp_owner")

                val created = TenantSchemaFactory(provisioner).create(id)
                TenantMigrationRunner(provisioner).migrateTenant(id)

                owner.exists(created.name, "flyway_schema_history") shouldBe true
            }
        }

        test("provisioner without SET ROLE has no owner rights") {
            Fixture().run {
                denied { database.role("provisioner").update("""CREATE TABLE "${tenant.name}".x (id int)""") }
            }
        }

        test("creating a tenant twice changes nothing") {
            Fixture().run {
                TenantSchemaFactory(owner).create(tenantId).id shouldBe tenantId
                owner.query("""SELECT count(*) FROM "${tenant.name}".fixture""") shouldBe "0"
            }
        }

        context("dropping a tenant") {
            fun Fixture.roleExists() = owner.query("SELECT count(*) FROM pg_roles WHERE rolname = '${tenant.name}'") == "1"

            test("provisioner drops the schema and the role as idp_owner") {
                Fixture().run {
                    val schemas = TenantSchemaFactory(database.role("provisioner", options = "-c role=idp_owner"))

                    schemas.drop(tenantId)

                    schemas.exists(tenantId) shouldBe false
                    roleExists() shouldBe false
                }
            }

            test("a runtime role can no longer enter it") {
                Fixture().run {
                    TenantSchemaFactory(owner).drop(tenantId)

                    shouldThrow<PSQLException> {
                        database.role("app_runtime").asRole(tenant.name, "SELECT 1")
                    }.message shouldContain "does not exist"
                }
            }

            test("dropping twice is harmless") {
                Fixture().run {
                    TenantSchemaFactory(owner).drop(tenantId)
                    TenantSchemaFactory(owner).drop(tenantId)

                    TenantSchemaFactory(owner).exists(tenantId) shouldBe false
                }
            }

            test("finishes a drop that stopped after the schema") {
                Fixture().run {
                    owner.update("""DROP SCHEMA "${tenant.name}" CASCADE""")

                    TenantSchemaFactory(owner).drop(tenantId)

                    roleExists() shouldBe false
                }
            }

            test("leaves the other tenants alone") {
                Fixture().run {
                    val other = UUID.randomUUID()
                    TenantSchemaFactory(owner).create(other)

                    TenantSchemaFactory(owner).drop(tenantId)

                    TenantSchemaFactory(owner).exists(other) shouldBe true
                }
            }

            test("waits for a running migrator") {
                Fixture().run {
                    val dropped = CompletableFuture<Unit>()
                    SchemaLock(owner).exclusive {
                        Thread.ofVirtual().start { dropped.complete(TenantSchemaFactory(owner).drop(tenantId)) }
                        Thread.sleep(300)
                        dropped.isDone shouldBe false
                    }

                    dropped.get()
                    TenantSchemaFactory(owner).exists(tenantId) shouldBe false
                }
            }
        }
    })

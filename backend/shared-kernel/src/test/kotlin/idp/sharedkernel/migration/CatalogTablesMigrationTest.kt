package idp.sharedkernel.migration

import idp.sharedkernel.testing.TestDatabase
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.postgresql.util.PSQLException
import java.util.UUID

private const val WIKI = """{"name": "Wiki", "acsUrl": "https://wiki.test/acs"}"""

class CatalogTablesMigrationTest :
    FunSpec({
        class Tables {
            val database = TestDatabase.migrated()
            val owner = database.owner()
            val ops = database.role("ops_runtime")
            val worker = database.role("worker_runtime")
            val app = database.role("app_runtime")

            fun product(
                name: String = "Wiki",
                entityId: String = "https://wiki.test",
                id: UUID = UUID.randomUUID(),
            ) = """
                INSERT INTO platform.catalog_products (id, name, entity_id, acs_url, signing_certificates, authn_requests_signed,
                    released_attributes, signed_part, signature_algorithm, created_at)
                VALUES ('$id', '$name', '$entityId', 'https://wiki.test/acs', '{}', false, '{}', 'ASSERTION', 'RSA_PSS_SHA256', now())
                """

            fun key(
                product: UUID,
                kid: String = "first",
            ) =
                "INSERT INTO platform.catalog_product_keys (kid, product_id, public_key, added_at) VALUES ('$kid', '$product', '\\x01', now())"

            fun change(
                kind: String = "REGISTER",
                product: UUID? = null,
                entityId: String? = "https://wiki.test",
                wanted: String? = WIKI,
                seen: String? = null,
                key: String? = null,
                resume: Boolean = false,
                status: String = "PENDING",
                id: UUID = UUID.randomUUID(),
            ): String {
                fun literal(value: Any?) = value?.let { "'$it'" } ?: "NULL"
                return """
                    INSERT INTO platform.catalog_changes (id, kind, product_id, entity_id, seen, seen_version, wanted, public_key, resume,
                        status, submitted_by, effective_at)
                    VALUES ('$id', '$kind', ${literal(
                    product,
                )}, ${literal(entityId)}, ${literal(seen)}, ${if (seen == null) "NULL" else "0"},
                        ${literal(wanted)}, ${literal(key)}, $resume, '$status', 'alice', now())
                    """
            }

            fun stored(): UUID = UUID.randomUUID().also { owner.update(product(id = it)) }
        }

        fun denied(block: () -> Unit) {
            shouldThrow<PSQLException>(block).message!! shouldContain "permission denied"
        }

        fun violates(
            constraint: String,
            block: () -> Unit,
        ) {
            shouldThrow<PSQLException>(block).message!! shouldContain constraint
        }

        context("ops_runtime") {
            test("stops a product and takes a key away, and writes neither") {
                Tables().run {
                    val id = stored()
                    owner.update(key(id))

                    ops.update("UPDATE platform.catalog_products SET suspended_at = now()")
                    ops.update("DELETE FROM platform.catalog_product_keys")

                    owner.query("SELECT count(*) FROM platform.catalog_product_keys") shouldBe "0"
                    listOf(
                        "name = 'x'",
                        "acs_url = 'https://evil.test'",
                        "scim_url = 'https://evil.test'",
                        "signing_certificates = '{x}'",
                        "version = 1",
                    ).forEach { change ->
                        denied { ops.update("UPDATE platform.catalog_products SET $change") }
                    }
                    denied { ops.update(product("Other", "https://other.test")) }
                    denied { ops.update(key(id, "second")) }
                    denied { ops.update("DELETE FROM platform.catalog_products") }
                }
            }

            test("submits and decides a change, and rewrites none") {
                Tables().run {
                    val id = UUID.randomUUID()
                    ops.update(change(id = id))
                    ops.update("INSERT INTO platform.catalog_change_approvals (change_id, approved_by) VALUES ('$id', 'bob')")
                    ops.update("UPDATE platform.catalog_changes SET status = 'SCHEDULED', effective_at = now(), version = 1")
                    ops.update("UPDATE platform.catalog_change_approvals SET approved_at = now()")

                    listOf(
                        "wanted = '{}'",
                        "seen = '{}'",
                        "entity_id = 'x'",
                        "public_key = '\\x02'",
                        "resume = true",
                        "submitted_by = 'eve'",
                    ).forEach { change -> denied { ops.update("UPDATE platform.catalog_changes SET $change") } }
                    denied { ops.update("UPDATE platform.catalog_changes SET failure = 'x'") }
                    denied { ops.update("UPDATE platform.catalog_change_approvals SET approved_by = 'eve'") }
                    listOf("catalog_changes", "catalog_change_approvals").forEach { denied { ops.update("DELETE FROM platform.$it") } }
                }
            }
        }

        test("worker_runtime applies a change and decides none") {
            Tables().run {
                val id = UUID.randomUUID()
                owner.update(change(id = id))
                val product = UUID.randomUUID()

                worker.update(product(id = product))
                worker.update(key(product))
                worker.update(
                    "UPDATE platform.catalog_products SET acs_url = 'https://wiki.test/v2', scim_url = 'x', suspended_at = NULL, " +
                        "outage_told_at = now(), version = 1",
                )
                worker.update("UPDATE platform.catalog_changes SET status = 'FAILED', failure = 'stale', version = 1")

                denied { worker.update("UPDATE platform.catalog_products SET entity_id = 'x'") }
                denied { worker.update("DELETE FROM platform.catalog_products") }
                denied { worker.update("DELETE FROM platform.catalog_product_keys") }
                denied { worker.update(change(entityId = "https://other.test")) }
                denied { worker.update("INSERT INTO platform.catalog_change_approvals (change_id, approved_by) VALUES ('$id', 'eve')") }
                listOf("wanted = '{}'", "decided_by = 'eve'", "effective_at = now()", "veto_reason = 'x'").forEach { change ->
                    denied { worker.update("UPDATE platform.catalog_changes SET $change") }
                }
            }
        }

        test("app_runtime reads products and keys, and no change") {
            Tables().run {
                owner.update(key(stored()))

                app.query("SELECT entity_id FROM platform.catalog_products") shouldBe "https://wiki.test"
                app.query("SELECT kid FROM platform.catalog_product_keys") shouldBe "first"
                listOf("catalog_changes", "catalog_change_approvals").forEach { denied { app.query("SELECT count(*) FROM platform.$it") } }
                denied { app.update("UPDATE platform.catalog_products SET suspended_at = NULL") }
                denied { app.update("DELETE FROM platform.catalog_product_keys") }
            }
        }

        test("ops_runtime gives a product to a tenant, worker_runtime tells its state alone, and app_runtime reads") {
            Tables().run {
                val product = stored()
                val tenant = UUID.randomUUID()
                owner.update("INSERT INTO platform.tenants (id, name, status) VALUES ('$tenant', 'acme', 'ACTIVE')")
                val give = "INSERT INTO platform.tenant_products (tenant_id, product_id) VALUES ('$tenant', '$product')"

                ops.update(give)
                worker.update("UPDATE platform.tenant_products SET state = 'READY'")
                app.query("SELECT state FROM platform.tenant_products") shouldBe "READY"

                denied { ops.update("UPDATE platform.tenant_products SET state = 'READY'") }
                denied { worker.update(give) }
                denied { worker.update("DELETE FROM platform.tenant_products") }
                denied { worker.update("UPDATE platform.tenant_products SET product_id = '$product'") }
                denied { app.update(give) }
                violates("tenant_products_pkey") { owner.update(give) }
                ops.update("DELETE FROM platform.tenant_products")
                violates("tenant_products_product_id_fkey") { ops.update(give.replace("$product", "${UUID.randomUUID()}")) }
            }
        }

        test("names, entity IDs and keys are held once") {
            Tables().run {
                val id = stored()
                owner.update(key(id))

                violates("catalog_products_name") { owner.update(product("WIKI", "https://other.test")) }
                violates("catalog_products_entity_id_key") { owner.update(product("Other")) }
                violates("catalog_product_keys_pkey") { owner.update(key(id)) }
            }
        }

        test("a change names what its kind needs") {
            Tables().run {
                val id = stored()
                violates("catalog_changes_register_fields") { owner.update(change(entityId = null)) }
                violates("catalog_changes_register_fields") { owner.update(change(wanted = null)) }
                violates("catalog_changes_register_fields") { owner.update(change(product = id)) }
                violates("catalog_changes_product") { owner.update(change("ADD_KEY", key = "\\x01")) }
                violates("catalog_changes_key") { owner.update(change("ADD_KEY", id)) }
                violates("catalog_changes_update_fields") { owner.update(change("UPDATE", id)) }
                violates("catalog_changes_resume") { owner.update(change(resume = true)) }
                owner.update(change("UPDATE", id, seen = WIKI, resume = true))
            }
        }

        test("one change of a kind waits per product, and one registration per name and entity ID") {
            Tables().run {
                val id = stored()
                owner.update(change("ADD_KEY", id, key = "\\x01"))
                violates("catalog_changes_waiting") { owner.update(change("ADD_KEY", id, key = "\\x02", status = "SCHEDULED")) }
                owner.update(change("UPDATE", id, seen = WIKI))

                owner.update(change(entityId = "https://new.test"))
                violates("catalog_changes_waiting_name") { owner.update(change(entityId = "https://other.test")) }
                violates("catalog_changes_waiting_entity_id") {
                    owner.update(change(entityId = "https://new.test", wanted = """{"name": "New"}"""))
                }
                owner.update("UPDATE platform.catalog_changes SET status = 'CANCELLED'")
                owner.update(change(entityId = "https://new.test"))
            }
        }
    })

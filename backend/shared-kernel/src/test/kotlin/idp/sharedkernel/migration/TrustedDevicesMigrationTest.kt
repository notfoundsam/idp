package idp.sharedkernel.migration

import idp.sharedkernel.testing.TestDatabase
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.postgresql.util.PSQLException
import java.util.UUID

class TrustedDevicesMigrationTest :
    FunSpec({
        val database = TestDatabase.migrated()
        val owner = database.owner()

        fun newTenantSchema() = TenantSchema(database.tenantSchema()).name

        fun user(schema: String): UUID =
            UUID.randomUUID().also {
                owner.update(
                    """
                    INSERT INTO "$schema".users (id, email_index, email_ciphertext, role, status)
                    VALUES ('$it', '\x${it.toString().replace("-", "")}', '\x01', 'USER', 'ACTIVE')
                    """,
                )
            }

        fun device(
            schema: String,
            user: UUID,
            token: String = "\\x0a",
        ) = owner.update(
            """
            INSERT INTO "$schema".trusted_devices (id, token_hash, user_id, created_at, last_login_at, expires_at)
            VALUES (gen_random_uuid(), '$token', '$user', now(), now(), now() + interval '90 days')
            """,
        )

        fun count(schema: String) = owner.query("""SELECT count(*) FROM "$schema".trusted_devices""")

        test("a row starts with no failures on either counter") {
            val schema = newTenantSchema()
            val ada = user(schema)

            device(schema, ada)

            owner.query(
                """
                SELECT password_failed_attempts || '/' || totp_failed_attempts || '/' ||
                    (password_next_attempt_at IS NULL) || '/' || (totp_next_attempt_at IS NULL)
                FROM "$schema".trusted_devices
                """,
            ) shouldBe "0/0/true/true"
        }

        test("one token holds a row for each user, and one only") {
            val schema = newTenantSchema()
            val ada = user(schema)
            device(schema, ada)
            device(schema, user(schema))

            shouldThrow<PSQLException> { device(schema, ada) }.message shouldContain "trusted_devices_token_hash_user_id_key"
            count(schema) shouldBe "2"
        }

        test("a row needs a user of its tenant, and goes with that user") {
            val schema = newTenantSchema()
            val ada = user(schema)
            device(schema, ada)

            shouldThrow<PSQLException> { device(schema, UUID.randomUUID()) }.message shouldContain "trusted_devices_user_id_fkey"
            owner.update("""DELETE FROM "$schema".users WHERE id = '$ada'""")
            count(schema) shouldBe "0"
        }

        test("the devices of a user and the expired ones are found by index") {
            val schema = newTenantSchema()

            owner.query(
                """
                SELECT string_agg(indexname, ',' ORDER BY indexname) FROM pg_indexes
                WHERE schemaname = '$schema' AND tablename = 'trusted_devices' AND indexname LIKE 'trusted_devices\_%'
                    AND indexname NOT LIKE '%\_key' AND indexname NOT LIKE '%\_pkey'
                """,
            ) shouldBe "trusted_devices_expires,trusted_devices_user"
        }
    })

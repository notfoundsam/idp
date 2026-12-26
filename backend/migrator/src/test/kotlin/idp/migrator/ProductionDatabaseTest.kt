package idp.migrator

import idp.sharedkernel.testing.TestCa
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import org.postgresql.util.PSQLException
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.Network
import org.testcontainers.containers.startupcheck.OneShotStartupCheckStrategy
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.images.builder.ImageFromDockerfile
import org.testcontainers.images.builder.Transferable
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.time.Duration
import java.util.Properties
import kotlin.io.path.listDirectoryEntries

private const val PORT = 5432
private const val TOKEN = "token"
private val RUNTIME_ROLES = listOf("app_runtime", "worker_runtime", "ops_runtime")

// What RDS hands over: a master user with CREATEROLE and CREATEDB that owns the database, is no superuser and may grant rds_iam.
private const val MASTER_USER =
    """
    CREATE ROLE rds_iam;
    CREATE ROLE master LOGIN CREATEROLE CREATEDB PASSWORD 'master';
    GRANT rds_iam TO master WITH ADMIN OPTION, INHERIT FALSE, SET FALSE;
    CREATE ROLE outsider LOGIN PASSWORD 'outsider';
    CREATE DATABASE idp OWNER master;
    """

// rds.force_ssl: every connection over the network needs TLS.
private const val PASSWORDS =
    """
    local all all trust
    hostssl all all all scram-sha-256
    host all all all reject
    """

// RDS lets the members of rds_iam in with a token alone. This Postgres cannot check one, so it takes anything from them.
private const val IAM =
    """
    local all all trust
    hostssl all +rds_iam all trust
    hostssl all all all scram-sha-256
    host all all all reject
    """

/**
 * The database of `infra/terraform` on a Postgres that behaves like RDS: the image of `infra/db-bootstrap` with a read-only root as in
 * ECS, and the JDBC settings the services get, with `sslmode=verify-full` on every connection.
 */
class ProductionDatabaseTest :
    StringSpec({
        val infra = Path.of(System.getProperty("idp.infra.dir"))
        val network = Network.newNetwork()
        val rdsCa = TestCa("Test RDS Root CA")
        val otherCa = TestCa("Test other CA")

        val postgres: GenericContainer<*> =
            rdsCa.issue("postgres", "localhost").let { (certificate, key) ->
                GenericContainer(System.getProperty("idp.postgres.image"))
                    .withNetwork(network)
                    .withNetworkAliases("postgres")
                    .withExposedPorts(PORT)
                    .withEnv("POSTGRES_PASSWORD", "postgres")
                    .withCopyToContainer(Transferable.of(certificate), "/tls/server.crt")
                    .withCopyToContainer(Transferable.of(key), "/tls/server.key")
                    .withCopyToContainer(Transferable.of(PASSWORDS.trimIndent()), "/tls/pg_hba.conf")
                    .withCopyToContainer(Transferable.of(MASTER_USER.trimIndent()), "/docker-entrypoint-initdb.d/master.sql")
                    // Postgres reads its key only when the key belongs to it, and a copied file belongs to root.
                    .withCommand(
                        "sh",
                        "-c",
                        "install -o postgres -m 0600 /tls/server.key /tmp/server.key && exec docker-entrypoint.sh postgres " +
                            "-c fsync=off -c ssl=on -c ssl_min_protocol_version=TLSv1.2 -c ssl_cert_file=/tls/server.crt " +
                            "-c ssl_key_file=/tmp/server.key -c hba_file=/tls/pg_hba.conf",
                    ).waitingFor(Wait.forLogMessage(".*database system is ready to accept connections.*\\s", 2))
            }
        val bootstrapImage = ImageFromDockerfile().withFileFromPath(".", infra.resolve("db-bootstrap"))

        fun bootstrap(
            password: String,
            ca: String = rdsCa.pem,
        ) = GenericContainer(bootstrapImage)
            .withNetwork(network)
            .withEnv(
                mapOf("PGHOST" to "postgres", "PGDATABASE" to "idp", "PGUSER" to "master", "PGPASSWORD" to password, "DB_TLS_CA" to ca),
            ).withCommand("/usr/local/lib/idp/bootstrap-owner.sh")
            .withCreateContainerCmdModifier { it.hostConfig?.withReadonlyRootfs(true) }
            .withStartupCheckStrategy(OneShotStartupCheckStrategy().withTimeout(Duration.ofMinutes(1)))
            .use { it.start() }

        fun superuser(sql: String): String =
            postgres.execInContainer("psql", "-U", "postgres", "-d", "idp", "-v", "ON_ERROR_STOP=1", "-tAc", sql).run {
                check(exitCode == 0) { stderr }
                stdout.trim()
            }

        fun connect(
            user: String,
            password: String = TOKEN,
            ca: String = rdsCa.pem,
            host: String = "localhost",
            sslmode: String = "verify-full",
            options: String? = null,
        ): Connection =
            DriverManager.getConnection(
                "jdbc:postgresql://$host:${postgres.getMappedPort(PORT)}/idp?prepareThreshold=0",
                Properties().apply {
                    this["user"] = user
                    this["password"] = password
                    this["sslmode"] = sslmode
                    this["sslfactory"] = "org.postgresql.ssl.SingleCertValidatingFactory"
                    this["sslfactoryarg"] = ca
                    this["connectTimeout"] = "5"
                    this["socketTimeout"] = "5"
                    options?.let { this["options"] = it }
                },
            )

        fun Connection.single(sql: String): String =
            use {
                it.createStatement().use { statement ->
                    statement.executeQuery(sql).use { rows ->
                        rows.next()
                        rows.getString(1)
                    }
                }
            }

        // The URL form infra/terraform hands every service: the one certificate it trusts comes from a variable.
        fun migrator(
            ca: String,
            vararg settings: Pair<String, String>,
        ): Int =
            ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar",
                System.getProperty("idp.migrator.jar"),
            ).apply {
                environment() +=
                    mapOf(
                        "DB_URL" to
                            "jdbc:postgresql://localhost:${postgres.getMappedPort(PORT)}/idp?sslmode=verify-full" +
                            "&sslfactory=org.postgresql.ssl.SingleCertValidatingFactory&sslfactoryarg=env:DB_TLS_CA",
                        "DB_TLS_CA" to ca,
                        "DB_USERNAME" to "idp_owner",
                        "DB_PASSWORD" to TOKEN,
                    ) + settings
                redirectErrorStream(true)
                redirectOutput(ProcessBuilder.Redirect.DISCARD)
            }.start()
                .waitFor()

        beforeSpec {
            postgres.start()
            shouldThrowAny { bootstrap("master", ca = otherCa.pem) }
            superuser("SELECT count(*) FROM pg_roles WHERE rolname = 'idp_owner'") shouldBe "0"
            bootstrap("master")
            postgres.copyFileToContainer(Transferable.of(IAM.trimIndent()), "/tls/pg_hba.conf")
            superuser("SELECT pg_reload_conf()")
            check(migrator(rdsCa.pem) == 0) { "migrator failed on the bootstrapped database" }
        }

        afterSpec {
            postgres.stop()
            network.close()
        }

        "the bootstrap hands the database to idp_owner, and migrator migrates as it over verify-full" {
            superuser(
                "SELECT pg_get_userbyid(datdba) || ' ' || pg_has_role('master', 'idp_owner', 'SET') FROM pg_database WHERE datname = 'idp'",
            ) shouldBe "idp_owner false"
            connect("idp_owner")
                .single("SELECT count(*) FROM platform.flyway_schema_history WHERE success AND version IS NOT NULL")
                .toInt() shouldBe Path.of("../db/src/main/resources/db/platform").listDirectoryEntries("V*.sql").size

            migrator(rdsCa.pem) shouldBe 0
        }

        "every role of the services logs in through IAM over TLS, and none has a password" {
            (RUNTIME_ROLES + "idp_owner" + "provisioner").forEach { role ->
                connect(role).single("SELECT current_user || ' ' || ssl FROM pg_stat_ssl WHERE pid = pg_backend_pid()") shouldBe
                    "$role true"
                superuser("SELECT rolpassword IS NULL FROM pg_authid WHERE rolname = '$role'") shouldBe "t"
            }
        }

        "a role outside rds_iam gets in with its password alone" {
            shouldThrow<PSQLException> { connect("outsider").close() }
            connect("outsider", "outsider").single("SELECT current_user") shouldBe "outsider"
        }

        "the runtime roles cannot hand the login through IAM on" {
            RUNTIME_ROLES.forEach { role ->
                shouldThrow<PSQLException> { connect(role).use { it.createStatement().execute("GRANT rds_iam TO outsider") } }
            }
        }

        "the provisioner acts as idp_owner" {
            connect("provisioner", options = "-c role=idp_owner").single("SELECT current_user") shouldBe "idp_owner"
        }

        // Its own membership in rds_iam is this test's way to let it grant the role. RDS counts the one below as well.
        "the master user is a member of idp_owner after the bootstrap, so RDS takes only tokens from it, and a repeat changes nothing" {
            superuser("SELECT pg_has_role('master', 'idp_owner', 'MEMBER')") shouldBe "t"
            val members = "SELECT string_agg(concat(roleid, '>', member, admin_option), ' ' ORDER BY oid) FROM pg_auth_members"
            val before = superuser(members)

            bootstrap(TOKEN)

            superuser(members) shouldBe before
            connect("provisioner").single("SELECT current_user") shouldBe "provisioner"
        }

        "a client without TLS is refused" {
            shouldThrow<PSQLException> { connect("app_runtime", sslmode = "disable").close() }
        }

        "clients refuse a server under another name or with a certificate from another CA" {
            shouldThrow<PSQLException> { connect("app_runtime", host = "127.0.0.1").close() }
            shouldThrow<PSQLException> { connect("app_runtime", ca = otherCa.pem).close() }
            migrator(otherCa.pem, "SPRING_DATASOURCE_HIKARI_CONNECTIONTIMEOUT" to "250") shouldBe 1
        }
    })

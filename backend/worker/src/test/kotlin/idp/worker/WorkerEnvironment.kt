package idp.worker

import idp.audit.application.OperatorAuditService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.crypto.FieldCipher
import idp.sharedkernel.crypto.adapter.OpenBaoKeyManagementService
import idp.sharedkernel.migration.TenantSchema
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.testing.TestDatabase
import idp.sharedkernel.testing.TestDatabaseTokens
import idp.sharedkernel.testing.TestOpenBao
import idp.sharedkernel.testing.deployed
import idp.tenancy.application.TenancyService
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.matchers.shouldBe
import org.springframework.boot.SpringApplication
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.jdbc.core.JdbcTemplate
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

const val BASE_DOMAIN = "idp.test"
const val SECURITY_ADDRESS = "security@ops.test"

/** A migrated database of its own and everything `worker` needs to start on it. */
class WorkerEnvironment {
    val database = TestDatabase.migrated()
    val owner = database.owner()
    val jdbc = JdbcTemplate(owner)
    val kms = OpenBaoKeyManagementService(TestOpenBao.address, TestOpenBao.TOKEN)
    val platformKekUri = kms.createKey("platform-${UUID.randomUUID()}")
    val signingKey = TestOpenBao.signingKey()
    val erasureJournal: Path = Files.createTempDirectory("erasures").resolve("journal")

    init {
        database.role("worker_runtime")
        database.role("provisioner")
    }

    val arguments =
        arrayOf(
            "--server.port=0",
            "--DB_URL=${database.runtimeUrl}",
            "--DB_USERNAME=worker_runtime",
            "--DB_PASSWORD=worker_runtime",
            "--PROVISIONER_DB_URL=${database.url}?options=-c%20role%3Didp_owner",
            "--PROVISIONER_DB_USERNAME=provisioner",
            "--PROVISIONER_DB_PASSWORD=provisioner",
            "--TENANTS_BASE_DOMAIN=$BASE_DOMAIN",
            "--MAIL_FROM=no-reply@$BASE_DOMAIN",
            "--KMS_NEW_KEYS=hcvault",
            "--SIGNING_KEY_URIS=$signingKey",
            "--PLATFORM_KEK_URI=$platformKekUri",
            "--OPENBAO_ADDRESS=${TestOpenBao.address}",
            "--OPENBAO_TOKEN=${TestOpenBao.TOKEN}",
            "--ERASURE_JOURNAL_FILE=$erasureJournal",
            "--OPS_OPERATOR_EMAIL_DOMAINS=ops.test",
            "--OPS_REQUIRED_APPROVALS=1",
            "--OPS_MAX_APPROVERS=5",
            "--OPS_APPROVER_GRANT_COOLDOWN=P30D",
            "--OPS_CHANGE_DELAY=PT24H",
            "--OPS_SECURITY_ALERT_EMAIL=$SECURITY_ADDRESS",
            "--OPS_WORKING_HOURS_ZONE=Europe/Berlin",
            "--idp.outbox.poll-interval=PT0.05S",
        )

    /** `worker` on [arguments] under a deployed profile, with the logins to the database it has in AWS. */
    fun runDeployed(
        profile: String,
        vararg extra: String,
    ): ConfigurableApplicationContext =
        SpringApplication(WorkerApplication::class.java, TestDatabaseTokens::class.java).run(
            *arguments,
            *database.deployed(),
            "--idp.provisioner.url=${database.verifiedUrl}&options=-c%20role%3Didp_owner",
            "--idp.provisioner.password=",
            "--EGRESS_PROXY=http://egress-proxy.idp.internal:4750",
            "--spring.profiles.active=$profile",
            *extra,
        )

    /**
     * The service as `ops` builds it: it writes its own audit and publishes to the outbox. A re-invite it schedules is due after
     * [changeDelay], at once by default, so a running `worker` applies it as soon as it polls.
     */
    fun operatorService(changeDelay: Duration = Duration.ZERO): TenancyService {
        val platform = PlatformTransaction(database.role("ops_runtime"))
        return TenancyService(
            platform,
            OperatorAuditService(platform),
            OutboxPublisher(),
            FieldCipher.platform(kms, platformKekUri),
            BASE_DOMAIN,
            changeDelay = changeDelay,
        )
    }

    /**
     * An active approver of `ops` since an hour ago, by the clock of the test, written straight into its table, so no enrolment mail
     * leaves for it. Its approvals count when `worker` applies a request.
     */
    fun approver(): Actor.Operator {
        val id = UUID.randomUUID()
        val since = Timestamp.from(Instant.now().minus(Duration.ofHours(1)))
        jdbc.update(
            """
            INSERT INTO platform.operators (id, display_name, email, status, sessions_valid_after, added_by, added_via, approver,
                approver_since)
            VALUES (?, ?, ?, 'ACTIVE', ?, 'test', 'BREAK_GLASS', true, ?)
            """,
            id,
            "Approver $id",
            "$id@ops.test",
            since,
            since,
        )
        return Actor.Operator(id.toString())
    }

    /**
     * No event waits or runs, those planned for much later aside. A mail leaves before the transaction of its event commits, so a test
     * uses the link in it only after this.
     */
    suspend fun settled() {
        eventually(30.seconds) {
            jdbc.queryForObject(
                "SELECT count(*) FROM platform.outbox WHERE status = 'PENDING' AND available_at < ?",
                Int::class.java,
                Timestamp.from(Instant.now().plus(Duration.ofHours(1))),
            ) shouldBe 0
        }
    }

    /** A device of [user] written directly, live for 90 days unless [expiresAt] says otherwise, by the clock of the test. */
    fun trustDevice(
        tenant: TenantContext,
        user: UUID,
        expiresAt: Instant = Instant.now().plus(Duration.ofDays(90)),
    ) {
        val now = Timestamp.from(Instant.now())
        jdbc.update(
            """
            INSERT INTO "${TenantSchema(tenant.tenantId).name}".trusted_devices
                (id, token_hash, user_id, created_at, last_login_at, expires_at)
            VALUES (?, ?, ?, ?, ?, ?)
            """.trimIndent(),
            UUID.randomUUID(),
            UUID.randomUUID().toString().toByteArray(),
            user,
            now,
            now,
            Timestamp.from(expiresAt),
        )
    }

    fun devices(tenant: TenantContext): Int =
        jdbc.queryForObject("SELECT count(*) FROM \"${TenantSchema(tenant.tenantId).name}\".trusted_devices", Int::class.java)!!
}

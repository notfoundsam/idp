package idp.authentication.application

import idp.authentication.adapters.persistence.TrustedDevices
import idp.authentication.domain.DeviceToken
import idp.authentication.domain.TrustedDevice
import idp.identity.application.IdentityService
import idp.identity.application.PasskeyService
import idp.identity.application.TotpService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.crypto.adapter.OpenBaoKeyManagementService
import idp.sharedkernel.migration.TenantSchema
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.tenant.TenantTransaction
import idp.sharedkernel.testing.TestDatabase
import idp.sharedkernel.testing.TestOpenBao
import idp.sharedkernel.testing.awaitLockWaits
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldMatch
import org.springframework.jdbc.core.JdbcTemplate
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private val LIFETIME: Duration = Duration.ofDays(90)
private val INVITER = Actor.User(UUID.randomUUID())
private const val WAIT_SECONDS = 10L

/** Moves only when told, in whole microseconds, so the instants it gives come back from Postgres unchanged. */
private class SteppedClock : Clock() {
    @Volatile
    var now: Instant = Instant.now().truncatedTo(ChronoUnit.MICROS)

    override fun instant(): Instant = now

    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId): Clock = this

    fun advance(duration: Duration) {
        now = now.plus(duration)
    }
}

private object NoAudit : AuditLog {
    override fun recordChange(record: AuditRecord) = Unit

    override fun recordDenial(record: AuditRecord) = Unit
}

private class DevicesFixture {
    val clock = SteppedClock()
    val database = TestDatabase.migrated()
    val sql = JdbcTemplate(database.owner())
    val kms = OpenBaoKeyManagementService(TestOpenBao.address, TestOpenBao.TOKEN)
    val runtime = database.pooled("app_runtime")
    val transaction = TenantTransaction(runtime)
    val keys = KeyHierarchy(kms, transaction, PlatformTransaction(runtime), Duration.ofMinutes(1))
    val identity = IdentityService(transaction, keys, NoAudit, OutboxPublisher(), clock)
    val service =
        AuthenticationService(
            transaction,
            keys,
            NoAudit,
            identity,
            TotpService(transaction, keys, NoAudit, clock),
            PasskeyService(transaction, NoAudit, clock),
            clock,
        )

    fun tenant(): TenantContext {
        val id = database.tenantSchema()
        sql.update("INSERT INTO platform.tenants (id, name, status) VALUES (?, 'tenant', 'ACTIVE')", id)
        val context = TenantContext(id, kms.createKey("tenant-${UUID.randomUUID()}"))
        TenantContext.with(context) { keys.createTenantKey() }
        return context
    }

    fun TenantContext.user(email: String): UUID =
        TenantContext.with(this) {
            val id = identity.invite(email, UserRole.USER, INVITER)
            identity.acceptInvitation(identity.issueInvitation(id, INVITER).shouldNotBeNull(), Actor.User(id))
            id
        }

    fun TenantContext.trust(
        user: UUID,
        presented: String? = null,
    ): IssuedDevice = TenantContext.with(this) { transaction.execute { service.trustDevice(it, user, presented, clock.instant()) } }

    fun TenantContext.devices(token: String): Set<UUID> = TenantContext.with(this) { service.devices(DeviceToken(token).hash()) }

    fun TenantContext.revoke(user: UUID): Int = TenantContext.with(this) { transaction.execute { service.revokeDevices(user, INVITER) } }

    fun TenantContext.cleanup() {
        TenantContext.with(this) { transaction.execute { service.deviceCleanup.delete(it, clock.instant().atOffset(ZoneOffset.UTC)) } }
    }

    fun TenantContext.table(name: String) = "\"${TenantSchema(tenantId).name}\".$name"

    fun TenantContext.rows(user: UUID): List<Map<String, Any?>> =
        sql.queryForList("SELECT * FROM ${table("trusted_devices")} WHERE user_id = ? ORDER BY last_login_at", user)

    fun TenantContext.row(
        user: UUID,
        token: String,
    ): Map<String, Any?> =
        sql.queryForMap("SELECT * FROM ${table("trusted_devices")} WHERE user_id = ? AND token_hash = ?", user, sha256(token))
}

private fun sha256(value: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())

private fun Any?.asInstant(): Instant =
    when (this) {
        is Timestamp -> toInstant()
        is OffsetDateTime -> toInstant()
        else -> error("Not a timestamp: $this")
    }

class TrustedDevicesTest :
    FunSpec({
        val fixture = DevicesFixture()

        with(fixture) {
            context("trusting a device") {
                test("creates a token of 256 random bits and stores only its hash, live for 90 days") {
                    val tenant = tenant()
                    val ada = tenant.user("ada@acme.test")

                    val trust = tenant.trust(ada)

                    trust.renewed shouldBe false
                    trust.evicted shouldBe 0
                    trust.token shouldMatch Regex("[A-Za-z0-9_-]{43}")
                    val row = tenant.rows(ada).single()
                    (row["token_hash"] as ByteArray).toList() shouldBe sha256(trust.token).toList()
                    row["created_at"].asInstant() shouldBe clock.now
                    row["last_login_at"].asInstant() shouldBe clock.now
                    row["expires_at"].asInstant() shouldBe clock.now.plus(LIFETIME)
                    row["password_failed_attempts"] shouldBe 0
                    row["totp_failed_attempts"] shouldBe 0
                    tenant.devices(trust.token).shouldContainExactly(ada)
                }

                test("renews the row of the same browser, which moves its expiry 90 days past this login") {
                    val tenant = tenant()
                    val ada = tenant.user("ada@acme.test")
                    val first = tenant.trust(ada)
                    val createdAt = clock.now
                    clock.advance(Duration.ofDays(30))

                    val renewed = tenant.trust(ada, first.token)

                    renewed.renewed shouldBe true
                    renewed.token shouldBe first.token
                    val row = tenant.rows(ada).single()
                    row["created_at"].asInstant() shouldBe createdAt
                    row["last_login_at"].asInstant() shouldBe clock.now
                    row["expires_at"].asInstant() shouldBe clock.now.plus(LIFETIME)
                }

                test("never adopts a token the tenant does not know") {
                    val tenant = tenant()
                    val ada = tenant.user("ada@acme.test")
                    val made = "chosen-by-the-browser"

                    val trust = tenant.trust(ada, made)

                    trust.renewed shouldBe false
                    trust.token shouldNotBe made
                    tenant.devices(made).shouldBeEmpty()
                }

                test("gives a new token in place of one whose rows all expired") {
                    val tenant = tenant()
                    val ada = tenant.user("ada@acme.test")
                    val old = tenant.trust(ada)
                    clock.advance(LIFETIME)

                    val trust = tenant.trust(ada, old.token)

                    trust.renewed shouldBe false
                    trust.token shouldNotBe old.token
                    tenant.devices(trust.token).shouldContainExactly(ada)
                }

                test("lets two users of one browser share its token, one row each") {
                    val tenant = tenant()
                    val ada = tenant.user("ada@acme.test")
                    val grace = tenant.user("grace@acme.test")
                    val first = tenant.trust(ada)

                    val second = tenant.trust(grace, first.token)

                    second.renewed shouldBe false
                    second.token shouldBe first.token
                    tenant.devices(first.token).shouldContainExactlyInAnyOrder(ada, grace)
                }

                test("starts afresh the expired row of a user under a token another user keeps live") {
                    val tenant = tenant()
                    val ada = tenant.user("ada@acme.test")
                    val grace = tenant.user("grace@acme.test")
                    val shared = tenant.trust(ada).token
                    clock.advance(Duration.ofDays(60))
                    tenant.trust(grace, shared)
                    clock.advance(Duration.ofDays(31))
                    sql.update("UPDATE ${tenant.table("trusted_devices")} SET password_failed_attempts = 4 WHERE user_id = ?", ada)

                    val trust = tenant.trust(ada, shared)

                    trust.renewed shouldBe false
                    trust.token shouldBe shared
                    val row = tenant.row(ada, shared)
                    row["created_at"].asInstant() shouldBe clock.now
                    row["password_failed_attempts"] shouldBe 0
                }

                test("keeps 20 devices of a user, so the 21st evicts the one that logged in longest ago") {
                    val tenant = tenant()
                    val ada = tenant.user("ada@acme.test")
                    val grace = tenant.user("grace@acme.test")
                    tenant.trust(grace)
                    val tokens =
                        (1..20).map {
                            clock.advance(Duration.ofMinutes(1))
                            tenant.trust(ada).also { trust -> trust.evicted shouldBe 0 }.token
                        }
                    clock.advance(Duration.ofMinutes(1))
                    tenant.trust(ada, tokens.first())
                    clock.advance(Duration.ofMinutes(1))

                    val twentyFirst = tenant.trust(ada)

                    twentyFirst.evicted shouldBe 1
                    tenant.rows(ada) shouldHaveSize 20
                    tenant.devices(tokens[1]).shouldBeEmpty()
                    tenant.devices(tokens.first()).shouldContainExactly(ada)
                    tenant.devices(twentyFirst.token).shouldContainExactly(ada)
                    tenant.rows(grace) shouldHaveSize 1
                }

                test("two logins of one user that finish at once in one browser both trust it, in one row") {
                    val tenant = tenant()
                    val ada = tenant.user("ada@acme.test")
                    val shared = tenant.trust(tenant.user("grace@acme.test")).token
                    val inserted = CountDownLatch(1)
                    val commit = CountDownLatch(1)
                    val executor = Executors.newFixedThreadPool(2)
                    try {
                        val first =
                            executor.submit<IssuedDevice> {
                                TenantContext.with(tenant) {
                                    transaction.execute { dsl ->
                                        service.trustDevice(dsl, ada, shared, clock.instant()).also {
                                            inserted.countDown()
                                            commit.await(WAIT_SECONDS, TimeUnit.SECONDS)
                                        }
                                    }
                                }
                            }
                        inserted.await(WAIT_SECONDS, TimeUnit.SECONDS) shouldBe true
                        val second = executor.submit<IssuedDevice> { tenant.trust(ada, shared) }
                        sql.awaitLockWaits { second.isDone } shouldBe true
                        commit.countDown()

                        listOf(first, second).map { it.get(WAIT_SECONDS, TimeUnit.SECONDS).token } shouldBe listOf(shared, shared)
                    } finally {
                        commit.countDown()
                        executor.shutdownNow()
                    }
                    tenant.rows(ada) shouldHaveSize 1
                }

                test("a renewal of a row that a revocation deleted after it was read renews nothing") {
                    val tenant = tenant()
                    val ada = tenant.user("ada@acme.test")
                    val device = TrustedDevice.trust(sha256("revoked-meanwhile"), ada, clock.now)
                    val rows = TrustedDevices()
                    TenantContext.with(tenant) { transaction.execute { rows.add(it, device) } }

                    TenantContext.with(tenant) { transaction.execute { rows.renew(it, device) } } shouldBe true
                    tenant.revoke(ada)
                    TenantContext.with(tenant) { transaction.execute { rows.renew(it, device) } } shouldBe false
                    tenant.rows(ada).shouldBeEmpty()
                }
            }

            context("a live device") {
                test("is one whose row has not reached its expiry") {
                    val tenant = tenant()
                    val ada = tenant.user("ada@acme.test")
                    val token = tenant.trust(ada).token

                    clock.advance(LIFETIME.minusNanos(1_000))
                    tenant.devices(token) shouldHaveSize 1
                    clock.advance(Duration.ofNanos(1_000))
                    tenant.devices(token).shouldBeEmpty()
                }

                test("belongs to its own tenant only") {
                    val acme = tenant()
                    val globex = tenant()
                    val token = acme.trust(acme.user("ada@acme.test")).token

                    globex.devices(token).shouldBeEmpty()
                }
            }

            context("ending trust") {
                test("revoking a user deletes only that user's devices and counts them") {
                    val tenant = tenant()
                    val ada = tenant.user("ada@acme.test")
                    val grace = tenant.user("grace@acme.test")
                    val shared = tenant.trust(ada).token
                    tenant.trust(ada)
                    tenant.trust(grace, shared)

                    tenant.revoke(ada) shouldBe 2

                    tenant.rows(ada).shouldBeEmpty()
                    tenant.devices(shared).shouldContainExactly(grace)
                    tenant.revoke(ada) shouldBe 0
                }

                test("deleting the user deletes their devices") {
                    val tenant = tenant()
                    val ada = tenant.user("ada@acme.test")
                    val token = tenant.trust(ada).token

                    sql.update("DELETE FROM ${tenant.table("users")} WHERE id = ?", ada)

                    tenant.rows(ada).shouldBeEmpty()
                    tenant.devices(token).shouldBeEmpty()
                }

                test("the cleanup removes expired rows and keeps live ones") {
                    val tenant = tenant()
                    val ada = tenant.user("ada@acme.test")
                    val grace = tenant.user("grace@acme.test")
                    tenant.trust(ada)
                    clock.advance(Duration.ofDays(1))
                    val live = tenant.trust(grace).token
                    clock.advance(LIFETIME.minusDays(1))

                    tenant.cleanup()

                    tenant.rows(ada).shouldBeEmpty()
                    tenant.rows(grace).map { (it["token_hash"] as ByteArray).toList() }.shouldContainExactly(listOf(sha256(live).toList()))
                }
            }
        }
    })

package idp.authentication.application

import idp.authentication.domain.DeviceToken
import idp.identity.application.AttemptCounter
import idp.identity.application.Attempts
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
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import org.springframework.jdbc.core.JdbcTemplate
import java.security.SecureRandom
import java.sql.Timestamp
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.HexFormat
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private const val WAIT_SECONDS = 30L
private val INVITER = Actor.User(UUID.randomUUID())

private class AttemptsClock : Clock() {
    @Volatile
    var now: Instant = Instant.now().truncatedTo(ChronoUnit.MICROS)

    override fun instant(): Instant = now

    override fun getZone(): ZoneId = ZoneOffset.UTC

    override fun withZone(zone: ZoneId): Clock = this
}

private object SilentAudit : AuditLog {
    override fun recordChange(record: AuditRecord) = Unit

    override fun recordDenial(record: AuditRecord) = Unit
}

private class AttemptsFixture {
    val clock = AttemptsClock()
    val database = TestDatabase.migrated()
    val sql = JdbcTemplate(database.owner())
    val kms = OpenBaoKeyManagementService(TestOpenBao.address, TestOpenBao.TOKEN)
    val runtime = database.pooled("app_runtime")
    val transaction = TenantTransaction(runtime)
    val keys = KeyHierarchy(kms, transaction, PlatformTransaction(runtime), Duration.ofMinutes(1))
    val identity = IdentityService(transaction, keys, SilentAudit, OutboxPublisher(), clock)
    val service =
        AuthenticationService(
            transaction,
            keys,
            SilentAudit,
            identity,
            TotpService(transaction, keys, SilentAudit, clock),
            PasskeyService(transaction, SilentAudit, clock),
            clock,
        )

    fun tenant(): TenantContext {
        val id = database.tenantSchema()
        sql.update("INSERT INTO platform.tenants (id, name, status) VALUES (?, 'tenant', 'ACTIVE')", id)
        val context = TenantContext(id, kms.createKey("tenant-${UUID.randomUUID()}"))
        TenantContext.with(context) { keys.createTenantKey() }
        return context
    }

    fun TenantContext.user(email: String): UUID = TenantContext.with(this) { identity.invite(email, UserRole.USER, INVITER) }

    fun TenantContext.trusted(
        user: UUID,
        presented: String? = null,
    ): DeviceToken =
        DeviceToken(TenantContext.with(this) { transaction.execute { service.trustDevice(it, user, presented, clock.instant()) } }.token)

    fun TenantContext.counter(
        token: DeviceToken,
        user: UUID,
        factor: LoginFactor = LoginFactor.PASSWORD,
    ): AttemptCounter = service.deviceAttempts(token.hash(), user, factor)

    fun <T> TenantContext.acting(block: () -> T): T = TenantContext.with(this, block)

    fun TenantContext.table(name: String) = "\"${TenantSchema(tenantId).name}\".$name"

    fun TenantContext.row(
        user: UUID,
        token: DeviceToken,
    ): Map<String, Any?> =
        sql.queryForMap("SELECT * FROM ${table("trusted_devices")} WHERE user_id = ? AND token_hash = ?", user, token.hash())
}

private fun Any?.asInstant(): Instant? =
    when (this) {
        null -> null
        is Timestamp -> toInstant()
        is OffsetDateTime -> toInstant()
        else -> error("Not a timestamp: $this")
    }

class DeviceAttemptsTest :
    FunSpec({
        val fixture = AttemptsFixture()

        test("a new device starts with no failures and no delay") {
            fixture.run {
                val tenant = tenant()
                val user = tenant.user("fresh@acme.test")
                val token = tenant.trusted(user)

                val attempts = tenant.acting { tenant.counter(token, user).current() }.shouldNotBeNull()

                attempts.failed shouldBe 0
                attempts.nextAttemptAt.shouldBeNull()
            }
        }

        test("a claim stores the failure and the delay on the row of that device and user") {
            fixture.run {
                val tenant = tenant()
                val user = tenant.user("claim@acme.test")
                val token = tenant.trusted(user)
                val counter = tenant.counter(token, user)
                val next = clock.now.plusSeconds(4)

                tenant.acting { counter.claim(counter.current()!!, next) } shouldBe true

                val row = tenant.row(user, token)
                row["password_failed_attempts"] shouldBe 1
                row["password_next_attempt_at"].asInstant() shouldBe next
                row["totp_failed_attempts"] shouldBe 0
                tenant.acting { counter.current() }.shouldNotBeNull().failed shouldBe 1
            }
        }

        test("a claim against a count it did not see goes nowhere") {
            fixture.run {
                val tenant = tenant()
                val user = tenant.user("stale@acme.test")
                val token = tenant.trusted(user)
                val counter = tenant.counter(token, user)
                val seen = tenant.acting { counter.current() }.shouldNotBeNull()
                tenant.acting { counter.claim(seen, null) } shouldBe true

                tenant.acting { counter.claim(seen, null) } shouldBe false

                tenant.row(user, token)["password_failed_attempts"] shouldBe 1
            }
        }

        test("parallel claims on one device go one at a time") {
            val parallel = 8
            fixture.run {
                val tenant = tenant()
                val user = tenant.user("parallel@acme.test")
                val token = tenant.trusted(user)
                val seen = tenant.acting { tenant.counter(token, user).current() }.shouldNotBeNull()
                val barrier = CyclicBarrier(parallel)
                val pool = Executors.newFixedThreadPool(parallel)

                val results =
                    (1..parallel)
                        .map {
                            pool.submit<Boolean> {
                                barrier.await(WAIT_SECONDS, TimeUnit.SECONDS)
                                tenant.acting { tenant.counter(token, user).claim(seen, null) }
                            }
                        }.map { it.get(WAIT_SECONDS, TimeUnit.SECONDS) }
                pool.shutdown()

                results.count { it } shouldBe 1
                tenant.row(user, token)["password_failed_attempts"] shouldBe 1
            }
        }

        test("password and TOTP count apart, and clearing one leaves the other") {
            fixture.run {
                val tenant = tenant()
                val user = tenant.user("apart@acme.test")
                val token = tenant.trusted(user)
                val password = tenant.counter(token, user, LoginFactor.PASSWORD)
                val totp = tenant.counter(token, user, LoginFactor.TOTP)
                val delay = clock.now.plusSeconds(2)
                tenant.acting {
                    password.claim(password.current()!!, delay) shouldBe true
                    totp.claim(totp.current()!!, null) shouldBe true
                    totp.claim(totp.current()!!, delay) shouldBe true
                }

                tenant.acting { password.clear() }

                val row = tenant.row(user, token)
                row["password_failed_attempts"] shouldBe 0
                row["password_next_attempt_at"].shouldBeNull()
                row["totp_failed_attempts"] shouldBe 2
                row["totp_next_attempt_at"].asInstant() shouldBe delay
            }
        }

        test("the users of one browser count apart") {
            fixture.run {
                val tenant = tenant()
                val first = tenant.user("first@acme.test")
                val second = tenant.user("second@acme.test")
                val token = tenant.trusted(first)
                tenant.trusted(second, presented = token.value)
                val counter = tenant.counter(token, first)

                tenant.acting { counter.claim(counter.current()!!, null) } shouldBe true

                tenant.row(first, token)["password_failed_attempts"] shouldBe 1
                tenant.row(second, token)["password_failed_attempts"] shouldBe 0
            }
        }

        test("a user the device is not trusted for has no counter on it") {
            fixture.run {
                val tenant = tenant()
                val owner = tenant.user("owner@acme.test")
                val stranger = tenant.user("stranger@acme.test")
                val token = tenant.trusted(owner)
                val counter = tenant.counter(token, stranger)

                tenant.acting { counter.current() }.shouldBeNull()
                tenant.acting { counter.claim(Attempts(0, null), null) } shouldBe false
                tenant.row(owner, token)["password_failed_attempts"] shouldBe 0
            }
        }

        test("an expired device has no counter, and a claim on it goes nowhere") {
            fixture.run {
                val tenant = tenant()
                val user = tenant.user("expired@acme.test")
                val token = tenant.trusted(user)
                val counter = tenant.counter(token, user)
                val seen = tenant.acting { counter.current() }.shouldNotBeNull()

                clock.now = clock.now.plus(Duration.ofDays(91))

                tenant.acting { counter.current() }.shouldBeNull()
                tenant.acting { counter.claim(seen, null) } shouldBe false
                tenant.row(user, token)["password_failed_attempts"] shouldBe 0
            }
        }

        test("a device that lost its trust has no counter") {
            fixture.run {
                val tenant = tenant()
                val user = tenant.user("revoked@acme.test")
                val token = tenant.trusted(user)
                val counter = tenant.counter(token, user)

                tenant.acting { transaction.execute { service.revokeDevices(user, INVITER) } }

                tenant.acting { counter.current() }.shouldBeNull()
            }
        }

        test("the counters of one tenant are not those of another") {
            fixture.run {
                val first = tenant()
                val second = tenant()
                val user = first.user("tenant@acme.test")
                val token = first.trusted(user)

                second.acting { second.counter(token, user).current() }.shouldBeNull()
            }
        }

        test("passkeys and recovery codes count no attempts on a device") {
            fixture.run {
                val token = DeviceToken.generate(SecureRandom())

                listOf(LoginFactor.PASSKEY, LoginFactor.RECOVERY_CODE).forEach { factor ->
                    shouldThrow<IllegalArgumentException> { service.deviceAttempts(token.hash(), UUID.randomUUID(), factor) }
                }
            }
        }

        test("the counter prints neither the token hash nor the token") {
            fixture.run {
                val token = DeviceToken.generate(SecureRandom())
                val hash = token.hash()

                val text = service.deviceAttempts(hash, UUID.randomUUID(), LoginFactor.TOTP).toString()

                listOf(
                    HexFormat.of().formatHex(hash),
                    Base64.getEncoder().encodeToString(hash),
                    Base64.getUrlEncoder().withoutPadding().encodeToString(hash),
                    token.value,
                ).forEach { text shouldNotContain it }
            }
        }
    })

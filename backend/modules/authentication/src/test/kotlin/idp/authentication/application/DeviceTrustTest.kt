package idp.authentication.application

import idp.authentication.adapters.persistence.TenantPolicies
import idp.authentication.domain.DeviceToken
import idp.authentication.domain.FlowUser
import idp.authentication.domain.StepNotAllowed
import idp.authentication.domain.TenantPolicy
import idp.identity.application.IdentityService
import idp.identity.application.PasskeyService
import idp.identity.application.TotpService
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.crypto.adapter.OpenBaoKeyManagementService
import idp.sharedkernel.migration.TenantSchema
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.tenant.TenantTransaction
import idp.sharedkernel.testing.MovableClock
import idp.sharedkernel.testing.TestDatabase
import idp.sharedkernel.testing.TestOpenBao
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldNotContain
import org.springframework.jdbc.core.JdbcTemplate
import java.security.MessageDigest
import java.security.SecureRandom
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

private const val ADA = "ada@acme.test"
private const val GRACE = "grace@acme.test"
private const val IP = "198.51.100.7"
private const val USER_AGENT = "Mozilla/5.0 (Macintosh)"
private const val MAX_DEVICES = 2
private val ADMIN = Actor.User(UUID.randomUUID())

private class TrustAudit : AuditLog {
    val changes = CopyOnWriteArrayList<AuditRecord>()

    override fun recordChange(record: AuditRecord) {
        changes += record
    }

    override fun recordDenial(record: AuditRecord) = Unit
}

private class TrustFixture {
    val clock = MovableClock()
    val database = TestDatabase.migrated()
    val sql = JdbcTemplate(database.owner())
    val kms = OpenBaoKeyManagementService(TestOpenBao.address, TestOpenBao.TOKEN)
    val runtime = database.role("app_runtime")
    val transaction = TenantTransaction(runtime)
    val keys = KeyHierarchy(kms, transaction, PlatformTransaction(runtime), Duration.ofMinutes(1))
    val audit = TrustAudit()
    val identity = IdentityService(transaction, keys, audit, OutboxPublisher(), clock)
    val trustedDevices = TrustedDeviceService(transaction, audit, clock, MAX_DEVICES)
    val service =
        AuthenticationService(
            transaction,
            keys,
            audit,
            identity,
            TotpService(transaction, keys, audit, OutboxPublisher(), clock),
            PasskeyService(transaction, audit, OutboxPublisher(), clock),
            trustedDevices,
            clock,
        )

    /** MFA is off for users by default, so a password alone completes a login, and only a user with a TOTP is asked for it. */
    fun tenant(policy: TenantPolicy = TenantPolicy(mfaForUsers = false)): TenantContext {
        val id = database.tenantSchema()
        sql.update("INSERT INTO platform.tenants (id, name, status) VALUES (?, 'tenant', 'ACTIVE')", id)
        val context = TenantContext(id, kms.createKey("tenant-${UUID.randomUUID()}"))
        TenantContext.with(context) {
            keys.createTenantKey()
            transaction.execute { dsl ->
                val policies = TenantPolicies()
                val version = policies.load(dsl).version
                policies.save(dsl, TenantPolicy(policy.mfaForUsers, policy.passkeyRequired, version = version))
            }
        }
        return context
    }

    fun <T> TenantContext.acting(block: AuthenticationService.() -> T): T = TenantContext.with(this) { service.block() }

    fun TenantContext.user(
        email: String = ADA,
        totp: Boolean = true,
    ): UUID =
        TenantContext.with(this) {
            val id = identity.invite(email, UserRole.USER, ADMIN)
            identity.acceptInvitation(identity.issueInvitation(id, ADMIN).shouldNotBeNull(), Actor.User(id))
            if (totp) {
                val credential = "INSERT INTO ${table("totp_credentials")} (user_id, secret_ciphertext, confirmed_at) VALUES (?, ?, now())"
                sql.update(credential, id, ByteArray(1))
            }
            audit.changes.clear()
            id
        }

    fun TenantContext.passwordOnly(
        email: String = ADA,
        device: String? = null,
    ): CompletedFlow =
        acting {
            val flow = startFlow().also { identify(it, email) }
            onFlow(flow) { current, now -> current.passwordPassed(now) }
            completeFlow(flow, IP, USER_AGENT, device)
        }

    fun TenantContext.withTotp(
        email: String = ADA,
        device: String? = null,
    ): CompletedFlow =
        acting {
            val flow = startFlow().also { identify(it, email) }
            onFlow(flow) { current, now ->
                current.passwordPassed(now)
                current.totpPassed(now)
            }
            completeFlow(flow, IP, USER_AGENT, device)
        }

    fun TenantContext.withPasskey(
        user: UUID,
        device: String? = null,
    ): CompletedFlow =
        acting {
            val flow = startFlow()
            onFlow(flow) { current, now -> current.passkeyPassed(FlowUser(user, UserRole.USER, emptySet()), now) }
            completeFlow(flow, IP, USER_AGENT, device)
        }

    /** A user without a factor enrolls [factor] after the password, as the policy of the tenant asks, and completes the login. */
    fun TenantContext.enrolling(
        factor: LoginFactor,
        device: String? = null,
    ): CompletedFlow =
        acting {
            val flow = startFlow().also { identify(it, ADA) }
            passwordPassed(flow)
            val userId = claimEnrollment(flow, factor)
            when (factor) {
                LoginFactor.TOTP -> {
                    val totp = "INSERT INTO ${table("totp_credentials")} (user_id, secret_ciphertext, confirmed_at) VALUES (?, ?, now())"
                    sql.update(totp, userId, ByteArray(1))
                }
                else -> {
                    val passkey =
                        "INSERT INTO ${table("passkey_credentials")} (id, user_id, credential_id, attested_credential_data, sign_count, " +
                            "backup_eligible, backed_up, created_at) VALUES (?, ?, ?, ?, 0, false, false, now())"
                    sql.update(passkey, UUID.randomUUID(), userId, ByteArray(16).also(SecureRandom()::nextBytes), ByteArray(1))
                }
            }
            enrolled(flow, factor)
            releaseStep(flow)
            completeFlow(flow, IP, USER_AGENT, device)
        }

    fun TenantContext.table(name: String) = "\"${TenantSchema(tenantId).name}\".$name"

    fun TenantContext.devices(user: UUID): List<Map<String, Any?>> =
        sql.queryForList("SELECT * FROM ${table("trusted_devices")} WHERE user_id = ?", user)

    fun TenantContext.trusted(
        user: UUID,
        token: String,
    ): Boolean =
        sql.queryForObject(
            "SELECT count(*) FROM ${table("trusted_devices")} WHERE user_id = ? AND token_hash = ?",
            Int::class.java,
            user,
            sha256(token),
        ) == 1

    fun TenantContext.expiry(
        user: UUID,
        token: String,
    ): Instant =
        sql
            .queryForObject(
                "SELECT expires_at FROM ${table("trusted_devices")} WHERE user_id = ? AND token_hash = ?",
                Timestamp::class.java,
                user,
                sha256(token),
            )!!
            .toInstant()

    fun TenantContext.sessionId(token: String): UUID =
        sql.queryForObject("SELECT id FROM ${table("sso_sessions")} WHERE token_hash = ?", UUID::class.java, sha256(token))!!

    fun TenantContext.sessionDevice(token: String): ByteArray? =
        sql.queryForObject("SELECT device_hash FROM ${table("sso_sessions")} WHERE token_hash = ?", ByteArray::class.java, sha256(token))

    fun TenantContext.joined(block: AuthenticationService.() -> Unit) {
        TenantContext.with(this) { transaction.execute { service.block() } }
    }
}

private fun sha256(value: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())

private fun CompletedFlow.deviceToken(): String = device.shouldNotBeNull().token

private fun CompletedFlow.sessionToken(): String = session.shouldNotBeNull().token

class DeviceTrustTest :
    FunSpec({
        val fixture = TrustFixture()

        with(fixture) {
            context("a completed login") {
                test("with a password and a TOTP trusts its browser and links the session to it") {
                    val tenant = tenant()
                    val ada = tenant.user()

                    val completed = tenant.withTotp()

                    val device = completed.device.shouldNotBeNull()
                    device.renewed shouldBe false
                    device.evicted shouldBe 0
                    tenant.trusted(ada, device.token) shouldBe true
                    tenant.sessionDevice(completed.sessionToken()).shouldNotBeNull().toList() shouldBe sha256(device.token).toList()
                }

                test("with a passkey trusts its browser") {
                    val tenant = tenant()
                    val ada = tenant.user(totp = false)

                    val completed = tenant.withPasskey(ada)

                    tenant.trusted(ada, completed.deviceToken()) shouldBe true
                }

                test("with a password alone gives no trust, and keeps the token the browser holds on the session") {
                    val tenant = tenant()
                    val ada = tenant.user(totp = false)
                    val presented = DeviceToken.generate(SecureRandom()).value

                    val completed = tenant.passwordOnly(device = presented)

                    completed.session.shouldNotBeNull()
                    completed.device.shouldBeNull()
                    tenant.devices(ada).shouldBeEmpty()
                    tenant.sessionDevice(completed.sessionToken()).shouldNotBeNull().toList() shouldBe sha256(presented).toList()
                }

                test("with a password alone and no device token leaves the session without one") {
                    val tenant = tenant()
                    tenant.user(totp = false)

                    tenant.sessionDevice(tenant.passwordOnly().sessionToken()).shouldBeNull()
                }

                test("with a password and a TOTP enrolled in it gives no trust, though the login proved both") {
                    val tenant = tenant(TenantPolicy())
                    val ada = tenant.user(totp = false)
                    val presented = DeviceToken.generate(SecureRandom()).value

                    val completed = tenant.enrolling(LoginFactor.TOTP, presented)

                    completed.factors shouldBe setOf(LoginFactor.PASSWORD, LoginFactor.TOTP)
                    completed.device.shouldBeNull()
                    tenant.devices(ada).shouldBeEmpty()
                    tenant.sessionDevice(completed.sessionToken()).shouldNotBeNull().toList() shouldBe sha256(presented).toList()
                }

                test("with a password and a passkey enrolled in it gives no trust, though the login proved both") {
                    val tenant = tenant(TenantPolicy(passkeyRequired = true))
                    val ada = tenant.user(totp = false)

                    val completed = tenant.enrolling(LoginFactor.PASSKEY)

                    completed.factors shouldBe setOf(LoginFactor.PASSWORD, LoginFactor.PASSKEY)
                    completed.session.shouldNotBeNull()
                    completed.device.shouldBeNull()
                    tenant.devices(ada).shouldBeEmpty()
                }

                test("after one that enrolled the factor trusts its browser with that factor") {
                    val tenant = tenant(TenantPolicy())
                    val ada = tenant.user(totp = false)
                    val presented = DeviceToken.generate(SecureRandom()).value
                    tenant.enrolling(LoginFactor.TOTP, presented)

                    val device = tenant.withTotp(device = presented).device.shouldNotBeNull()

                    tenant.trusted(ada, device.token) shouldBe true
                }

                test("again from the same browser renews the trust under the same token") {
                    val tenant = tenant()
                    val ada = tenant.user()
                    val first = tenant.withTotp().deviceToken()
                    val before = tenant.expiry(ada, first)
                    clock.offset = clock.offset.plus(Duration.ofMinutes(1))

                    val renewed = tenant.withTotp(device = first).device.shouldNotBeNull()

                    renewed.renewed shouldBe true
                    renewed.token shouldBe first
                    tenant.devices(ada) shouldHaveSize 1
                    tenant.expiry(ada, first) shouldBeGreaterThan before
                }

                test("with a token the tenant does not know gives a new one") {
                    val tenant = tenant()
                    val ada = tenant.user()
                    val unknown = DeviceToken.generate(SecureRandom()).value

                    val device = tenant.withTotp(device = unknown).device.shouldNotBeNull()

                    device.renewed shouldBe false
                    device.token shouldNotBe unknown
                    tenant.devices(ada) shouldHaveSize 1
                }

                test("with a token not of the shape the tenant issues treats the browser as holding none") {
                    val tenant = tenant()
                    tenant.user(totp = false)
                    val malformed = "chosen-by-the-browser"

                    tenant.sessionDevice(tenant.passwordOnly(device = malformed).sessionToken()).shouldBeNull()
                    tenant.user(GRACE)
                    val device = tenant.withTotp(GRACE, device = malformed).device.shouldNotBeNull()
                    device.token shouldNotBe malformed
                }

                test("beyond the limit drops the device that logged in longest ago and says so") {
                    val tenant = tenant()
                    val ada = tenant.user()
                    val oldest = tenant.withTotp().deviceToken()
                    tenant.withTotp()

                    val third = tenant.withTotp().device.shouldNotBeNull()

                    third.evicted shouldBe 1
                    tenant.devices(ada) shouldHaveSize MAX_DEVICES
                    tenant.trusted(ada, oldest) shouldBe false
                }

                test("that continues a session and proves nothing new neither gives nor renews trust") {
                    val tenant = tenant()
                    val ada = tenant.user()
                    val first = tenant.withTotp()
                    val before = tenant.expiry(ada, first.deviceToken())
                    clock.offset = clock.offset.plus(Duration.ofMinutes(1))

                    val continued =
                        tenant.acting {
                            val flow = startFlow(sessionToken = first.sessionToken())
                            completeFlow(flow, IP, USER_AGENT, first.deviceToken())
                        }

                    continued.session.shouldBeNull()
                    continued.device.shouldBeNull()
                    tenant.expiry(ada, first.deviceToken()) shouldBe before
                }

                test("that steps a session up with a TOTP and opens a new session trusts its browser") {
                    val tenant = tenant()
                    val ada = tenant.user(totp = false)
                    val first = tenant.passwordOnly()
                    val totp = "INSERT INTO ${tenant.table(
                        "totp_credentials",
                    )} (user_id, secret_ciphertext, confirmed_at) VALUES (?, ?, now())"
                    sql.update(totp, ada, ByteArray(1))

                    val stepped =
                        tenant.acting {
                            val flow = startFlow(FlowContinuation(requiresMultiFactor = true), sessionToken = first.sessionToken())
                            onFlow(flow) { current, now -> current.totpPassed(now) }
                            completeFlow(flow, IP, USER_AGENT)
                        }

                    stepped.session.shouldNotBeNull()
                    stepped.device.shouldNotBeNull().renewed shouldBe false
                    tenant.trusted(ada, stepped.deviceToken()) shouldBe true
                }

                test("that is refused gives no trust") {
                    val tenant = tenant()
                    val ada = tenant.user()

                    shouldThrow<StepNotAllowed> {
                        tenant.acting {
                            val flow = startFlow().also { identify(it, ADA) }
                            onFlow(flow) { current, now -> current.passwordPassed(now) }
                            completeFlow(flow, IP, USER_AGENT)
                        }
                    }

                    tenant.devices(ada).shouldBeEmpty()
                }

                test("hides the device token from toString") {
                    val tenant = tenant()
                    tenant.user()
                    val device = tenant.withTotp().device.shouldNotBeNull()

                    device.toString() shouldNotContain device.token
                }
            }

            context("ending the sessions of a user") {
                test("deletes their devices, leaves other users alone and counts them in the audit") {
                    val tenant = tenant()
                    val ada = tenant.user()
                    val grace = tenant.user(GRACE)
                    tenant.withTotp()
                    tenant.withTotp()
                    tenant.withTotp(GRACE)
                    audit.changes.clear()

                    tenant.joined { revokeUserSessions(ada, ADMIN, IP) }

                    tenant.devices(ada).shouldBeEmpty()
                    tenant.devices(grace) shouldHaveSize 1
                    val record = audit.changes.single()
                    record.action shouldBe "session.revoked_for_user"
                    record.details shouldBe mapOf("sessions" to "2", "devices" to "2")
                }

                test("keeps the device of the session that is kept") {
                    val tenant = tenant()
                    val ada = tenant.user()
                    val kept = tenant.withTotp()
                    val ended = tenant.withTotp()
                    audit.changes.clear()

                    tenant.joined { revokeUserSessions(ada, Actor.User(ada), IP, kept = tenant.sessionId(kept.sessionToken())) }

                    tenant.trusted(ada, kept.deviceToken()) shouldBe true
                    tenant.trusted(ada, ended.deviceToken()) shouldBe false
                    audit.changes.single().details shouldBe mapOf("sessions" to "1", "devices" to "1")
                }

                test("keeps nothing for a kept session of someone else") {
                    val tenant = tenant()
                    val ada = tenant.user()
                    tenant.user(GRACE)
                    val shared = tenant.withTotp().deviceToken()
                    val theirs = tenant.withTotp(GRACE, device = shared)

                    tenant.joined { revokeUserSessions(ada, ADMIN, IP, kept = tenant.sessionId(theirs.sessionToken())) }

                    tenant.devices(ada).shouldBeEmpty()
                }
            }

            context("ending every session of the tenant") {
                test("deletes every device of the tenant and no other, and counts them") {
                    val tenant = tenant()
                    val other = tenant()
                    tenant.user()
                    tenant.user(GRACE)
                    val outsider = other.user()
                    tenant.withTotp()
                    tenant.withTotp(GRACE)
                    other.withTotp()
                    audit.changes.clear()

                    tenant.joined { revokeAllSessions(Actor.System) }

                    sql.queryForObject("SELECT count(*) FROM ${tenant.table("trusted_devices")}", Int::class.java) shouldBe 0
                    other.devices(outsider) shouldHaveSize 1
                    val record = audit.changes.single()
                    record.action shouldBe "session.revoked_for_tenant"
                    record.details shouldBe mapOf("sessions" to "2", "devices" to "2")
                }
            }

            context("revoking the devices of a user") {
                test("deletes them without ending a session and records device.revoked") {
                    val tenant = tenant()
                    val ada = tenant.user()
                    val grace = tenant.user(GRACE)
                    val session = tenant.withTotp().sessionToken()
                    tenant.withTotp()
                    tenant.withTotp(GRACE)
                    audit.changes.clear()

                    var revoked = 0
                    tenant.joined { revoked = trustedDevices.revoke(ada, Actor.User(ada), IP) }

                    revoked shouldBe 2
                    tenant.devices(ada).shouldBeEmpty()
                    tenant.devices(grace) shouldHaveSize 1
                    tenant.acting { resolveSession(session) }.shouldNotBeNull()
                    val record = audit.changes.single()
                    record.action shouldBe "device.revoked"
                    record.actor shouldBe Actor.User(ada)
                    record.target shouldBe AuditTarget.user(ada)
                    record.ip shouldBe IP
                    record.details shouldBe mapOf("devices" to "2")
                }

                test("keeps the device of the session that is kept") {
                    val tenant = tenant()
                    val ada = tenant.user()
                    val kept = tenant.withTotp()
                    val other = tenant.withTotp().deviceToken()
                    audit.changes.clear()

                    tenant.joined { trustedDevices.revoke(ada, Actor.User(ada), IP, kept = tenant.sessionId(kept.sessionToken())) }

                    tenant.trusted(ada, kept.deviceToken()) shouldBe true
                    tenant.trusted(ada, other) shouldBe false
                    audit.changes.single().details shouldBe mapOf("devices" to "1")
                }

                test("with nothing to delete records nothing") {
                    val tenant = tenant()
                    val ada = tenant.user()

                    tenant.joined { trustedDevices.revoke(ada, Actor.User(ada)) }

                    audit.changes.shouldBeEmpty()
                }

                test("rolls back with the caller") {
                    val tenant = tenant()
                    val ada = tenant.user()
                    tenant.withTotp()

                    shouldThrow<IllegalArgumentException> {
                        tenant.joined {
                            trustedDevices.revoke(ada, Actor.User(ada))
                            throw IllegalArgumentException("the caller failed")
                        }
                    }

                    tenant.devices(ada) shouldHaveSize 1
                }
            }

            context("ending one session") {
                test("ends the trust its user gave the browser of that session, and counts it in the audit") {
                    val tenant = tenant()
                    val ada = tenant.user()
                    val grace = tenant.user(GRACE)
                    val kept = tenant.withTotp()
                    val ended = tenant.withTotp()
                    tenant.withTotp(GRACE, device = ended.deviceToken())
                    val id = tenant.sessionId(ended.sessionToken())
                    audit.changes.clear()

                    tenant.acting { revokeSession(ada, id, Actor.User(ada), IP) }

                    tenant.trusted(ada, ended.deviceToken()) shouldBe false
                    tenant.trusted(ada, kept.deviceToken()) shouldBe true
                    tenant.trusted(grace, ended.deviceToken()) shouldBe true
                    audit.changes.single().details shouldBe mapOf("session" to "$id", "devices" to "1")
                }

                test("of a browser it never trusted ends no trust") {
                    val tenant = tenant()
                    val ada = tenant.user(totp = false)
                    val id = tenant.sessionId(tenant.passwordOnly().sessionToken())
                    audit.changes.clear()

                    tenant.acting { revokeSession(ada, id, Actor.User(ada), IP) }

                    audit.changes.single().details shouldBe mapOf("session" to "$id", "devices" to "0")
                }
            }

            context("logging out") {
                test("keeps the trust of the browser") {
                    val tenant = tenant()
                    val ada = tenant.user()
                    val completed = tenant.withTotp()

                    tenant.acting { logout(ada, tenant.sessionId(completed.sessionToken()), IP) }

                    tenant.trusted(ada, completed.deviceToken()) shouldBe true
                    audit.changes.map { it.action }.shouldContainExactly("session.opened", "session.logged_out")
                }
            }
        }
    })

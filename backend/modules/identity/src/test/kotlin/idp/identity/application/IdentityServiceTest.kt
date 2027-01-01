package idp.identity.application

import idp.identity.adapters.persistence.UserProfiles
import idp.identity.adapters.persistence.Users
import idp.identity.domain.EmailRequired
import idp.identity.domain.EmailTaken
import idp.identity.domain.ForbiddenUserChange
import idp.identity.domain.InvalidEmail
import idp.identity.domain.InvalidUsername
import idp.identity.domain.LastAdminRequired
import idp.identity.domain.LoginRequired
import idp.identity.domain.OneLoginExpected
import idp.identity.domain.User
import idp.identity.domain.UserProfile
import idp.identity.domain.UsernameTaken
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.crypto.FieldDecryptionException
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.crypto.adapter.OpenBaoKeyManagementService
import idp.sharedkernel.migration.TenantSchema
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.persistence.VersionConflictException
import idp.sharedkernel.scheduling.TenantCleanup
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.security.UserRole.TENANT_ADMIN
import idp.sharedkernel.security.UserRole.USER
import idp.sharedkernel.security.UserStatus
import idp.sharedkernel.tenant.Entitlements
import idp.sharedkernel.tenant.Limit
import idp.sharedkernel.tenant.Plan
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.tenant.TenantTransaction
import idp.sharedkernel.tenant.UserLimitReached
import idp.sharedkernel.testing.MovableClock
import idp.sharedkernel.testing.TestDatabase
import idp.sharedkernel.testing.TestOpenBao
import idp.sharedkernel.testing.outcome
import idp.sharedkernel.testing.startWaiting
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.jooq.DSLContext
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.core.JdbcTemplate
import java.nio.charset.StandardCharsets.ISO_8859_1
import java.security.MessageDigest
import java.time.Duration
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private const val EMAIL = "ada.lovelace@acme.test"
private const val NAME = "Ada Lovelace"
private const val PHONE = "+81 90 1234 5678"
private const val IP = "198.51.100.7"
private const val WAIT_SECONDS = 30L
private const val FREE_LIMIT = 100
private const val POLL_MILLIS = 10L
private val ADMIN = Actor.User(UUID.randomUUID())
private val KEY_CACHE_TTL: Duration = Duration.ofMinutes(1)
private val TTL: Duration = Duration.ofHours(72)

private class RecordingAudit : AuditLog {
    val changes = CopyOnWriteArrayList<AuditRecord>()

    @Volatile var failing = false

    @Volatile var onChange: () -> Unit = {}

    override fun recordChange(record: AuditRecord) {
        check(!failing) { "audit is down" }
        onChange()
        changes += record
    }

    override fun recordDenial(record: AuditRecord) = throw UnsupportedOperationException()
}

private class Identity {
    val database = TestDatabase.migrated()
    val sql = JdbcTemplate(database.owner())
    val kms = OpenBaoKeyManagementService(TestOpenBao.address, TestOpenBao.TOKEN)
    val runtime = database.role("worker_runtime")
    val transaction = TenantTransaction(runtime)
    val keys = KeyHierarchy(kms, transaction, PlatformTransaction(runtime), KEY_CACHE_TTL)
    val audit = RecordingAudit()
    val clock = MovableClock()
    val service = IdentityService(transaction, keys, audit, OutboxPublisher(), clock, TTL)

    fun tenant(): TenantContext {
        val id = database.tenantSchema()
        sql.update("INSERT INTO platform.tenants (id, name, status) VALUES (?, 'tenant', 'ACTIVE')", id)
        val context = TenantContext(id, kms.createKey("tenant-${UUID.randomUUID()}"))
        TenantContext.with(context) { keys.createTenantKey() }
        return context
    }

    fun <T> TenantContext.acting(block: IdentityService.() -> T): T = TenantContext.with(this) { service.block() }

    fun waitingForLock(): Boolean =
        sql.queryForObject(
            "SELECT exists (SELECT FROM pg_locks l JOIN pg_database d ON d.oid = l.database " +
                "WHERE l.locktype = 'advisory' AND NOT l.granted AND d.datname = current_database())",
            Boolean::class.java,
        ) == true

    fun TenantContext.table(name: String) = "\"${TenantSchema(tenantId).name}\".$name"

    fun TenantContext.invite(
        email: String = EMAIL,
        role: UserRole = USER,
    ): UUID = acting { invite(email, role, ADMIN, IP) }

    fun TenantContext.named(username: String): UUID = acting { invite(null, USER, ADMIN, IP, username = username) }

    fun TenantContext.active(
        email: String = EMAIL,
        role: UserRole = USER,
    ): UUID {
        val user = invite(email, role)
        acting { acceptInvitation(checkNotNull(issueInvitation(user, ADMIN)), Actor.Anonymous) }
        return user
    }

    fun TenantContext.events(): List<Map<String, Any?>> =
        sql.queryForList(
            "SELECT aggregate_type, aggregate_id, event_type, payload::text AS payload FROM platform.outbox WHERE tenant_id = ?",
            tenantId,
        )

    fun TenantContext.rows(name: String): List<Map<String, Any?>> = sql.queryForList("SELECT * FROM ${table(name)}")

    fun TenantContext.on(
        plan: Plan,
        maxUsers: Long? = null,
    ): TenantContext = copy(entitlements = Entitlements(plan, overrides = listOfNotNull(maxUsers?.let { Limit.MAX_USERS to it }).toMap()))

    /** Rows only, without keys or profiles: enough for the count, and far faster than inviting each one. */
    fun TenantContext.seed(
        count: Int,
        status: UserStatus = UserStatus.ACTIVE,
    ) {
        sql.update(
            "INSERT INTO ${table("users")} (id, email_index, email_ciphertext, role, status) " +
                "SELECT gen_random_uuid(), decode(md5(random()::text || g), 'hex'), decode('00', 'hex'), 'USER', ? " +
                "FROM generate_series(1, ?) g",
            status.name,
            count,
        )
    }

    fun TenantContext.counted(): Int =
        sql.queryForObject("SELECT count(*) FROM ${table("users")} WHERE status IN ('INVITED', 'ACTIVE')", Int::class.java)!!

    fun <T> TenantContext.inTransaction(block: (DSLContext) -> T): T = TenantContext.with(this) { transaction.execute(block) }

    fun actions(): List<String> = audit.changes.map { it.action }
}

private fun sha256(text: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())

/** Bytes stay comparable to text this way, whatever they hold. */
private fun printed(value: Any?): String =
    when (value) {
        is ByteArray -> String(value, ISO_8859_1)
        else -> value.toString()
    }

class IdentityServiceTest :
    FunSpec({
        context("inviting") {
            test("a new user waits with the given role, a key and a profile") {
                Identity().run {
                    val tenant = tenant()

                    val user = tenant.invite(role = TENANT_ADMIN)

                    val view = tenant.acting { user(user) }.shouldNotBeNull()
                    view.role shouldBe TENANT_ADMIN
                    view.status shouldBe UserStatus.INVITED
                    tenant.acting { emailOf(user) } shouldBe EMAIL
                    tenant
                        .acting { profile(user) }
                        .shouldNotBeNull()
                        .name
                        .shouldBeNull()
                }
            }

            test("the event carries only the ID") {
                Identity().run {
                    val tenant = tenant()

                    val user = tenant.invite()

                    val event = tenant.events().single()
                    event["event_type"] shouldBe IdentityEvents.INVITED
                    event["aggregate_type"] shouldBe IdentityEvents.AGGREGATE
                    event["aggregate_id"] shouldBe user
                    event["payload"].toString() shouldNotContain EMAIL
                }
            }

            test("an invalid address is refused and leaves nothing behind") {
                Identity().run {
                    val tenant = tenant()

                    shouldThrow<InvalidEmail> { tenant.invite("not an address") }

                    tenant.rows("users").shouldBeEmpty()
                    tenant.rows("user_keys").shouldBeEmpty()
                }
            }

            test("a failed audit record rolls the user and its event back") {
                Identity().run {
                    val tenant = tenant()
                    audit.failing = true

                    shouldThrow<IllegalStateException> { tenant.invite() }

                    tenant.rows("users").shouldBeEmpty()
                    tenant.rows("user_keys").shouldBeEmpty()
                    tenant.events().shouldBeEmpty()
                }
            }
        }

        context("ensuring a user") {
            val product = Actor.Product(UUID.randomUUID())

            test("creates a user with the role USER and the given name, and one invitation") {
                Identity().run {
                    val tenant = tenant()

                    val user = tenant.acting { ensureUser(EMAIL, "  $NAME ", product, IP) }

                    user.created shouldBe true
                    user.status shouldBe UserStatus.INVITED
                    tenant.acting { user(user.id) }?.role shouldBe USER
                    tenant.acting { profile(user.id) }?.name shouldBe NAME
                    tenant.events().single()["event_type"] shouldBe IdentityEvents.INVITED
                    audit.changes.single().run {
                        action shouldBe "user.created"
                        actor shouldBe product
                        ip shouldBe IP
                    }
                }
            }

            test("finds the user of the address however it is written, and changes nothing about them") {
                Identity().run {
                    val tenant = tenant()
                    val admin = tenant.active(role = TENANT_ADMIN)
                    tenant.acting { updateProfile(admin, ProfileChange(NAME, null), ADMIN) }
                    val events = tenant.events()
                    audit.changes.clear()

                    val user = tenant.acting { ensureUser(" ${EMAIL.uppercase()}", "Somebody Else", product) }

                    user.id shouldBe admin
                    user.created shouldBe false
                    user.status shouldBe UserStatus.ACTIVE
                    tenant.acting { user(admin) }?.role shouldBe TENANT_ADMIN
                    tenant.acting { profile(admin) }?.name shouldBe NAME
                    tenant.events() shouldBe events
                    audit.changes.shouldBeEmpty()
                }
            }

            test("leaves a blocked user blocked") {
                Identity().run {
                    val tenant = tenant()
                    val blocked = tenant.active()
                    tenant.acting { block(blocked, ADMIN) }

                    tenant.acting { ensureUser(EMAIL, null, product) }.status shouldBe UserStatus.BLOCKED

                    tenant.acting { user(blocked) }?.status shouldBe UserStatus.BLOCKED
                }
            }

            test("invites again once the last invitation ran out, and once only") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.acting { ensureUser(EMAIL, null, product) }

                    clock.offset = TTL.minusMinutes(1)
                    tenant.acting { ensureUser(EMAIL, null, product) }
                    tenant.events() shouldHaveSize 1

                    clock.offset = TTL.plusMinutes(1)
                    repeat(3) { tenant.acting { ensureUser(EMAIL, null, product) }.id shouldBe user.id }
                    tenant.events().map { it["event_type"] } shouldBe List(2) { IdentityEvents.INVITED }
                    audit.changes.last().run {
                        action shouldBe "user.invitation_resent"
                        actor shouldBe product
                    }
                }
            }

            test("counts from the last invitation an admin asked for") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.acting { ensureUser(EMAIL, null, product) }
                    clock.offset = TTL.plusMinutes(1)
                    tenant.acting { resendInvitation(user.id, ADMIN) }

                    tenant.acting { ensureUser(EMAIL, null, product) }

                    tenant.events() shouldHaveSize 2
                }
            }

            test("invites nobody again who has accepted") {
                Identity().run {
                    val tenant = tenant()
                    tenant.active()
                    clock.offset = TTL.plusMinutes(1)

                    tenant.acting { ensureUser(EMAIL, null, product) }.status shouldBe UserStatus.ACTIVE

                    tenant.events() shouldHaveSize 1
                }
            }

            test("callers at the same time end in one user and one invitation") {
                Identity().run {
                    val tenant = tenant()
                    val callers = Executors.newFixedThreadPool(8)

                    val found =
                        try {
                            callers
                                .invokeAll(List(8) { Callable { tenant.acting { ensureUser(EMAIL, null, product) } } })
                                .map { it.get(WAIT_SECONDS, TimeUnit.SECONDS) }
                        } finally {
                            callers.shutdownNow()
                        }

                    found.map { it.id }.toSet() shouldHaveSize 1
                    found.count { it.created } shouldBe 1
                    tenant.rows("users") shouldHaveSize 1
                    tenant.rows("user_keys") shouldHaveSize 1
                    tenant.events() shouldHaveSize 1
                }
            }

            test("counts a new user against the limit and never one who is there") {
                Identity().run {
                    val tenant = tenant().on(Plan.FREE)
                    val there = tenant.acting { ensureUser(EMAIL, null, product) }
                    tenant.seed(FREE_LIMIT - 1)

                    shouldThrow<UserLimitReached> { tenant.acting { ensureUser("grace@acme.test", null, product) } }

                    tenant.acting { ensureUser(EMAIL, null, product) }.id shouldBe there.id
                    tenant.rows("user_keys") shouldHaveSize 1
                }
            }

            test("creates and finds a user by a username in any case, and mails nobody") {
                Identity().run {
                    val tenant = tenant()

                    val user = tenant.acting { ensureUser(null, NAME, product, username = "A-0042") }
                    clock.offset = TTL.plusMinutes(1)
                    val again = tenant.acting { ensureUser(null, null, product, username = "a-0042") }

                    user.created shouldBe true
                    again.run { Triple(id, status, created) } shouldBe Triple(user.id, UserStatus.INVITED, false)
                    tenant.acting { loginsOf(user.id) }.shouldNotBeNull().run { email to username } shouldBe (null to "A-0042")
                    tenant.events().shouldBeEmpty()
                    audit.changes.map { it.action } shouldBe listOf("user.created")
                }
            }

            test("finds one who has both logins by either") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.acting { invite(EMAIL, USER, ADMIN, username = "ada") }

                    tenant.acting { ensureUser(EMAIL, null, product) }.id shouldBe user
                    tenant.acting { ensureUser(null, null, product, username = "ada") }.id shouldBe user
                }
            }

            test("callers with one username at the same time end in one user") {
                Identity().run {
                    val tenant = tenant()
                    val callers = Executors.newFixedThreadPool(8)

                    val found =
                        try {
                            callers
                                .invokeAll(List(8) { Callable { tenant.acting { ensureUser(null, null, product, username = "ada") } } })
                                .map { it.get(WAIT_SECONDS, TimeUnit.SECONDS) }
                        } finally {
                            callers.shutdownNow()
                        }

                    found.map { it.id }.toSet() shouldHaveSize 1
                    found.count { it.created } shouldBe 1
                }
            }

            test("refuses both logins at once, none, and a username that is none") {
                Identity().run {
                    val tenant = tenant()

                    shouldThrow<OneLoginExpected> { tenant.acting { ensureUser(EMAIL, null, product, username = "ada") } }
                    shouldThrow<LoginRequired> { tenant.acting { ensureUser(null, null, product) } }
                    shouldThrow<InvalidUsername> { tenant.acting { ensureUser(null, null, product, username = EMAIL) } }

                    tenant.rows("users").shouldBeEmpty()
                }
            }

            test("refuses an address that is none and a name nobody has") {
                Identity().run {
                    val tenant = tenant()

                    shouldThrow<InvalidEmail> { tenant.acting { ensureUser("ada", null, product) } }
                    listOf("", "   ", "a".repeat(201), "Ada\nLovelace", "Ada\u0000").forEach { name ->
                        shouldThrow<InvalidUserName> { tenant.acting { ensureUser(EMAIL, name, product) } }
                    }

                    tenant.rows("users").shouldBeEmpty()
                }
            }
        }

        context("the first admin") {
            test("is invited as a tenant admin by the system") {
                Identity().run {
                    val tenant = tenant()

                    val user = tenant.acting { inviteFirstAdmin(EMAIL) }

                    tenant.acting { user(user) }.shouldNotBeNull().role shouldBe TENANT_ADMIN
                    audit.changes.single().actor shouldBe Actor.System
                }
            }

            test("a repeat finds the same user and sends nothing new") {
                Identity().run {
                    val tenant = tenant()
                    val first = tenant.acting { inviteFirstAdmin(EMAIL) }

                    val second = tenant.acting { inviteFirstAdmin(EMAIL) }

                    second shouldBe first
                    tenant.rows("users") shouldHaveSize 1
                    tenant.events() shouldHaveSize 1
                }
            }

            test("is the earliest admin, not a later admin or a user") {
                Identity().run {
                    val tenant = tenant()
                    tenant.invite("user@acme.example")
                    val first = tenant.acting { inviteFirstAdmin(EMAIL) }
                    tenant.invite("later@acme.example", TENANT_ADMIN)

                    tenant.acting { firstAdmin() } shouldBe first
                }
            }

            test("is absent before provisioning invited anyone") {
                Identity().run {
                    val tenant = tenant()
                    tenant.invite()

                    tenant.acting { firstAdmin() }.shouldBeNull()
                }
            }
        }

        context("the user limit") {
            test("the 100th user is created and the 101st is refused, leaving nothing behind") {
                Identity().run {
                    val tenant = tenant().on(Plan.FREE)
                    tenant.seed(FREE_LIMIT - 1)

                    tenant.invite("hundredth@acme.example")
                    shouldThrow<UserLimitReached> { tenant.invite("hundred-and-first@acme.example") }

                    tenant.counted() shouldBe FREE_LIMIT
                    tenant.rows("user_keys") shouldHaveSize 1
                    tenant.events() shouldHaveSize 1
                    actions().shouldContainExactly("user.created")
                }
            }

            test("blocked users do not count") {
                Identity().run {
                    val tenant = tenant().on(Plan.FREE)
                    tenant.seed(FREE_LIMIT - 1)
                    tenant.seed(5, UserStatus.BLOCKED)

                    tenant.invite()

                    tenant.counted() shouldBe FREE_LIMIT
                }
            }

            test("the count the console shows is the one the limit checks") {
                Identity().run {
                    val tenant = tenant().on(Plan.FREE)
                    tenant.seed(3)
                    tenant.seed(2, UserStatus.INVITED)
                    tenant.seed(4, UserStatus.BLOCKED)

                    tenant.acting { invitedOrActiveCount() } shouldBe 5L
                }
            }

            test("invited users count") {
                Identity().run {
                    val tenant = tenant().on(Plan.FREE)
                    tenant.seed(FREE_LIMIT, UserStatus.INVITED)

                    shouldThrow<UserLimitReached> { tenant.invite() }
                }
            }

            test("unblocking is refused over the limit and the user stays blocked") {
                Identity().run {
                    val tenant = tenant().on(Plan.FREE)
                    val user = tenant.active()
                    tenant.acting { block(user, ADMIN) }
                    tenant.seed(FREE_LIMIT)
                    audit.changes.clear()

                    shouldThrow<UserLimitReached> { tenant.acting { unblock(user, ADMIN) } }

                    tenant.acting { user(user) }.shouldNotBeNull().status shouldBe UserStatus.BLOCKED
                    audit.changes.shouldBeEmpty()
                }
            }

            test("unblocking into the last free place succeeds") {
                Identity().run {
                    val tenant = tenant().on(Plan.FREE)
                    val user = tenant.active()
                    tenant.acting { block(user, ADMIN) }
                    tenant.seed(FREE_LIMIT - 1)

                    tenant.acting { unblock(user, ADMIN) }

                    tenant.acting { user(user) }.shouldNotBeNull().status shouldBe UserStatus.ACTIVE
                }
            }

            test("unblocking a user who is not blocked is refused for that, not for the limit") {
                Identity().run {
                    val tenant = tenant().on(Plan.FREE)
                    val user = tenant.active()
                    tenant.seed(FREE_LIMIT)

                    shouldThrow<ForbiddenUserChange> { tenant.acting { unblock(user, ADMIN) } }
                }
            }

            test("a raised override lets more in, and a lowered one fewer") {
                Identity().run {
                    val raised = tenant().on(Plan.FREE, maxUsers = 150)
                    raised.seed(FREE_LIMIT)
                    val lowered = tenant().on(Plan.FREE, maxUsers = 5)
                    lowered.seed(5)

                    raised.invite()
                    shouldThrow<UserLimitReached> { lowered.invite() }

                    raised.counted() shouldBe FREE_LIMIT + 1
                }
            }

            test("HUB has no limit") {
                Identity().run {
                    val tenant = tenant().on(Plan.HUB)
                    tenant.seed(FREE_LIMIT)

                    tenant.invite()

                    tenant.counted() shouldBe FREE_LIMIT + 1
                }
            }

            test("without entitlements, as in worker, ops and the migrator, no limit is checked") {
                Identity().run {
                    val tenant = tenant()
                    tenant.seed(FREE_LIMIT)

                    tenant.invite()

                    tenant.counted() shouldBe FREE_LIMIT + 1
                }
            }

            test("a full tenant inviting an address it already has hears that the address is taken") {
                Identity().run {
                    val tenant = tenant().on(Plan.FREE)
                    tenant.invite("grace@acme.example")
                    tenant.seed(FREE_LIMIT - 1)

                    shouldThrow<EmailTaken> { tenant.invite("grace@acme.example") }
                    shouldThrow<UserLimitReached> { tenant.invite("edsger@acme.example") }
                }
            }

            test("two parallel creations at 99 let only one through") {
                Identity().run {
                    val tenant = tenant().on(Plan.FREE)
                    tenant.seed(FREE_LIMIT - 1)
                    // The audit record runs after the insert and before the commit. The first to reach it waits there until the other
                    // reaches it too, which only happens without the lock, or waits for the lock. A stall of either cannot fake a pass.
                    val inserted = AtomicInteger()
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS)
                    audit.onChange = {
                        inserted.incrementAndGet()
                        while (inserted.get() < 2 && !waitingForLock() && System.nanoTime() < deadline) Thread.sleep(POLL_MILLIS)
                    }

                    val outcomes =
                        listOf("grace@acme.example", "edsger@acme.example")
                            .map { email -> CompletableFuture.supplyAsync { runCatching { tenant.invite(email) } } }
                            .map { it.get(WAIT_SECONDS, TimeUnit.SECONDS) }

                    outcomes.count { it.isSuccess } shouldBe 1
                    outcomes.mapNotNull { it.exceptionOrNull() }.single().shouldBeInstanceOf<UserLimitReached>()
                    tenant.counted() shouldBe FREE_LIMIT
                }
            }

            test("the first admin and the re-invite of an admin pass at the limit") {
                Identity().run {
                    val tenant = tenant().on(Plan.FREE)
                    val blockedAdmin = tenant.invite("grace@acme.example", TENANT_ADMIN)
                    sql.update("UPDATE ${tenant.table("users")} SET status = 'BLOCKED' WHERE id = ?", blockedAdmin)
                    tenant.seed(FREE_LIMIT)

                    val first = tenant.acting { inviteFirstAdmin(EMAIL) }
                    val reinvited = tenant.acting { reinviteAdmin("grace@acme.example") }
                    val fresh = tenant.acting { reinviteAdmin("edsger@acme.example") }

                    reinvited shouldBe blockedAdmin
                    listOf(first, reinvited, fresh).forEach { id ->
                        tenant.acting { user(id) }.shouldNotBeNull().status shouldBe UserStatus.INVITED
                    }
                    tenant.counted() shouldBe FREE_LIMIT + 3
                }
            }
        }

        context("email uniqueness") {
            test("a second user with the same address is refused") {
                Identity().run {
                    val tenant = tenant()
                    tenant.invite()

                    shouldThrow<EmailTaken> { tenant.invite() }

                    tenant.rows("users") shouldHaveSize 1
                    tenant.rows("user_keys") shouldHaveSize 1
                }
            }

            test("another spelling of the address is the same user") {
                Identity().run {
                    val tenant = tenant()
                    tenant.invite()

                    shouldThrow<EmailTaken> { tenant.invite(" ADA.Lovelace@ACME.test ") }
                    shouldThrow<EmailTaken> { tenant.invite("ａｄａ.lovelace@acme.test") }
                }
            }

            test("the refusal does not repeat the address") {
                Identity().run {
                    val tenant = tenant()
                    tenant.invite()

                    shouldThrow<EmailTaken> { tenant.invite() }.message.shouldNotBeNull() shouldNotContain "lovelace"
                }
            }

            test("two concurrent invitations leave one user") {
                Identity().run {
                    val tenant = tenant()
                    val barrier = CyclicBarrier(2)

                    val outcomes =
                        List(2) {
                            CompletableFuture.supplyAsync {
                                barrier.await(WAIT_SECONDS, TimeUnit.SECONDS)
                                runCatching { tenant.invite() }
                            }
                        }.map { it.get(WAIT_SECONDS, TimeUnit.SECONDS) }

                    outcomes.count { it.isSuccess } shouldBe 1
                    tenant.rows("users") shouldHaveSize 1
                }
            }

            test("the same address in two tenants is two users with unrelated indexes") {
                Identity().run {
                    val first = tenant()
                    val second = tenant()

                    first.invite()
                    second.invite()

                    printed(first.rows("users").single()["email_index"]) shouldNotBe
                        printed(second.rows("users").single()["email_index"])
                }
            }

            test("the blind index finds a user by the exact address") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.invite()

                    tenant.acting { findByLogin("Ada.Lovelace@acme.test") }.shouldNotBeNull().id shouldBe user
                    tenant.acting { findByLogin("ada@acme.test") }.shouldBeNull()
                }
            }
        }

        context("a username") {
            test("signs a user in without an email, whom no mail invites") {
                Identity().run {
                    val tenant = tenant()

                    val user = tenant.named("00123")

                    tenant.acting { loginsOf(user) }.shouldNotBeNull().run { listOf(email, username, shown) } shouldBe
                        listOf(null, "00123", "00123")
                    tenant.acting { emailOf(user) }.shouldBeNull()
                    tenant.acting { findByLogin("\uFF10\uFF10123") }.shouldNotBeNull().id shouldBe user
                    tenant.acting { findByLogin("123") }.shouldBeNull()
                    tenant.events().shouldBeEmpty()
                }
            }

            test("stands beside an email, and either finds the user") {
                Identity().run {
                    val tenant = tenant()

                    val user = tenant.acting { invite(EMAIL, USER, ADMIN, name = NAME, username = "Ada") }

                    listOf("ada", EMAIL).forEach { tenant.acting { findByLogin(it) }.shouldNotBeNull().id shouldBe user }
                    tenant.acting { people(listOf(user)) }.getValue(user).run { listOf(logins.shown, name) } shouldBe listOf(EMAIL, NAME)
                    tenant.events().single()["event_type"] shouldBe IdentityEvents.INVITED
                    tenant
                        .rows("users")
                        .single()
                        .values
                        .map(::printed)
                        .forEach { it shouldNotContain "Ada" }
                }
            }

            test("belongs to one user, whatever its case, and the refusal does not repeat it") {
                Identity().run {
                    val tenant = tenant()
                    val ada = tenant.named("ada")
                    val bob = tenant.named("bob")

                    shouldThrow<UsernameTaken> { tenant.named("ADA") }.message.shouldNotBeNull() shouldNotContain "ADA"
                    shouldThrow<UsernameTaken> { tenant.acting { changeUsername(bob, "Ada", ADMIN) } }
                    shouldThrow<UsernameTaken> { tenant.acting { invite(EMAIL, USER, ADMIN, username = "ada") } }
                    tenant.rows("users") shouldHaveSize 2
                    tenant.invite()
                    shouldThrow<EmailTaken> { tenant.acting { invite(EMAIL, USER, ADMIN, username = "carol") } }
                    shouldThrow<EmailTaken> { tenant.acting { invite(EMAIL, USER, ADMIN, username = "ada") } }
                    tenant.acting { findByLogin("carol") }.shouldBeNull()
                    tenant.acting { changeUsername(ada, "ADA", ADMIN) }
                    tenant.acting { loginsOf(ada) }.shouldNotBeNull().username shouldBe "ADA"
                }
            }

            test("goes to one of two users created at once") {
                Identity().run {
                    val tenant = tenant()
                    val barrier = CyclicBarrier(2)

                    val outcomes =
                        List(2) {
                            CompletableFuture.supplyAsync {
                                barrier.await(WAIT_SECONDS, TimeUnit.SECONDS)
                                runCatching { tenant.named("ada") }
                            }
                        }.map { it.get(WAIT_SECONDS, TimeUnit.SECONDS) }

                    outcomes.single { it.isFailure }.exceptionOrNull().shouldBeInstanceOf<UsernameTaken>()
                    tenant.rows("users") shouldHaveSize 1
                }
            }

            test("goes to the first who takes it, when an invitation and a change of a login meet") {
                Identity().run {
                    val tenant = tenant()
                    val (ada, bob) = tenant.active("ada@acme.test") to tenant.active("bob@acme.test")
                    val taken = "carol@acme.test"
                    val change =
                        tenant.acting {
                            requestEmailChange(ada, taken, ADMIN)
                            checkNotNull(issueEmailChange(ada, ADMIN))
                        }

                    fun rename(
                        user: UUID,
                        username: String,
                    ): () -> Unit = { service.changeUsername(user, username, ADMIN) }

                    fun invite(
                        email: String?,
                        username: String?,
                    ): () -> Unit = { service.invite(email, USER, ADMIN, username = username) }

                    listOf(
                        Triple("two changes", rename(ada, "one") to rename(bob, "ONE"), UsernameTaken::class),
                        Triple("an invitation first", invite(null, "two") to rename(bob, "two"), UsernameTaken::class),
                        Triple("a change first", rename(bob, "three") to invite(null, "three"), UsernameTaken::class),
                        Triple("an address", invite(taken, null) to { service.confirmEmailChange(change) }, EmailChangeNotValid::class),
                    ).forEach { (kind, meeting, refusal) ->
                        withClue(kind) {
                            val (first, second) = meeting
                            val waiting =
                                tenant.acting {
                                    transaction.execute {
                                        first()
                                        sql.startWaiting { tenant.acting { second() } }
                                    }
                                }
                            waiting
                                .outcome()
                                .exceptionOrNull()
                                .shouldNotBeNull()::class shouldBe refusal
                        }
                    }
                }
            }

            test("changes and goes with a record, and the same one again changes nothing") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.invite()
                    audit.changes.clear()

                    tenant.acting { changeUsername(user, "ada", ADMIN, IP) }
                    tenant.acting { changeUsername(user, " ada ", ADMIN, IP) }
                    tenant.acting { findByLogin("ada") }.shouldNotBeNull().id shouldBe user
                    tenant.acting { changeUsername(user, null, ADMIN, IP) }

                    tenant.acting { findByLogin("ada") }.shouldBeNull()
                    actions() shouldBe List(2) { "user.username_changed" }
                    audit.changes.forEach { it.details.toString() shouldNotContain "ada" }
                }
            }

            test("is all a user without an email has, who is no admin and gets no mail") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.named("ada")

                    shouldThrow<LoginRequired> { tenant.acting { changeUsername(user, null, ADMIN) } }
                    shouldThrow<EmailRequired> { tenant.acting { changeRole(user, TENANT_ADMIN, ADMIN) } }
                    shouldThrow<EmailRequired> { tenant.acting { invite(null, TENANT_ADMIN, ADMIN, username = "bob") } }
                    shouldThrow<EmailRequired> { tenant.acting { resendInvitation(user, ADMIN) } }
                    shouldThrow<LoginRequired> { tenant.acting { invite(null, USER, ADMIN) } }
                    tenant.acting { issueInvitation(user, Actor.System) }.shouldBeNull()
                    tenant.events().shouldBeEmpty()
                }
            }

            test("goes with the user, and is free again") {
                Identity().run {
                    val tenant = tenant()
                    tenant.named("ada")
                    tenant.acting { eraseUser(checkNotNull(findByLogin("ada")).id, ADMIN) }

                    tenant.acting { findByLogin("ada") }.shouldBeNull()
                    tenant.named("ada")
                }
            }

            test("the database holds the rules too") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.named("ada")
                    listOf(
                        "username_ciphertext = NULL" to "users_username_whole",
                        "email_index = decode('01', 'hex')" to "users_email_whole",
                        "username_index = NULL, username_ciphertext = NULL" to "users_has_login",
                        "role = 'TENANT_ADMIN'" to "users_admin_has_email",
                        "directory_login = 'USERNAME'" to "users_directory_login_managed",
                        "directory_login = 'USERNAME', directory_state = 'RELEASED'" to "users_directory_login_managed",
                        "directory_login = 'EMAIL', directory_state = 'ACTIVE'" to "users_directory_login_held",
                    ).forEach { (change, check) ->
                        shouldThrow<DataAccessException> {
                            sql.update("UPDATE ${tenant.table("users")} SET $change WHERE id = ?", user)
                        }.message shouldContain check
                    }
                }
            }
        }

        context("invitations") {
            test("the row stores only the hash of the token") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.invite()

                    val token = tenant.acting { issueInvitation(user, Actor.System) }.shouldNotBeNull()

                    val row = tenant.rows("invitations").single()
                    row["token_hash"] shouldBe sha256(token)
                    row.values.map(::printed).forEach { it shouldNotContain token }
                }
            }

            test("accepting activates the user") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.invite()
                    val token = tenant.acting { issueInvitation(user, Actor.System) }.shouldNotBeNull()

                    tenant.acting { acceptInvitation(token, Actor.Anonymous, IP) } shouldBe user

                    tenant.acting { user(user) }.shouldNotBeNull().status shouldBe UserStatus.ACTIVE
                }
            }

            test("an invitation works once") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.invite()
                    val token = tenant.acting { issueInvitation(user, Actor.System) }.shouldNotBeNull()
                    tenant.acting { acceptInvitation(token, Actor.Anonymous) }

                    shouldThrow<InvitationNotValid> { tenant.acting { acceptInvitation(token, Actor.Anonymous) } }

                    tenant.rows("invitations").shouldBeEmpty()
                }
            }

            test("two concurrent accepts of one token give one success") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.invite()
                    val token = tenant.acting { issueInvitation(user, Actor.System) }.shouldNotBeNull()
                    val barrier = CyclicBarrier(2)

                    val outcomes =
                        List(2) {
                            CompletableFuture.supplyAsync {
                                barrier.await(WAIT_SECONDS, TimeUnit.SECONDS)
                                runCatching { tenant.acting { acceptInvitation(token, Actor.Anonymous) } }
                            }
                        }.map { it.get(WAIT_SECONDS, TimeUnit.SECONDS) }

                    outcomes.count { it.isSuccess } shouldBe 1
                }
            }

            test("an invitation expires") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.invite()
                    val token = tenant.acting { issueInvitation(user, Actor.System) }.shouldNotBeNull()
                    clock.offset = TTL.plusSeconds(1)

                    shouldThrow<InvitationNotValid> { tenant.acting { acceptInvitation(token, Actor.Anonymous) } }

                    tenant.acting { user(user) }.shouldNotBeNull().status shouldBe UserStatus.INVITED
                }
            }

            test("a second invitation cancels the first") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.invite()
                    val first = tenant.acting { issueInvitation(user, Actor.System) }.shouldNotBeNull()
                    val second = tenant.acting { issueInvitation(user, Actor.System) }.shouldNotBeNull()

                    shouldThrow<InvitationNotValid> { tenant.acting { acceptInvitation(first, Actor.Anonymous) } }

                    tenant.acting { acceptInvitation(second, Actor.Anonymous) } shouldBe user
                }
            }

            test("resending leaves an event for a new link and an audit record") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.invite()

                    tenant.acting { resendInvitation(user, ADMIN, IP) }

                    tenant.events().filter { it["event_type"] == IdentityEvents.INVITED }.map { it["aggregate_id"] } shouldBe
                        listOf(user, user)
                    val record = audit.changes.last()
                    record.action shouldBe "user.invitation_resent"
                    record.actor shouldBe ADMIN
                    record.target shouldBe AuditTarget.user(user)
                    record.ip shouldBe IP
                }
            }

            test("resending is refused for a user who already accepted, and for one who is not there") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.active()
                    val before = tenant.events().size

                    shouldThrow<NotInvited> { tenant.acting { resendInvitation(user, ADMIN) } }
                    shouldThrow<UserNotFound> { tenant.acting { resendInvitation(UUID.randomUUID(), ADMIN) } }

                    tenant.events() shouldHaveSize before
                    actions() shouldNotContain "user.invitation_resent"
                }
            }

            test("an unknown token is refused the same way as a spent one") {
                Identity().run {
                    val tenant = tenant()

                    shouldThrow<InvitationNotValid> { tenant.acting { acceptInvitation("made-up", Actor.Anonymous) } }
                }
            }

            test("a token of one tenant means nothing in another") {
                Identity().run {
                    val first = tenant()
                    val second = tenant()
                    val user = first.invite()
                    val token = first.acting { issueInvitation(user, Actor.System) }.shouldNotBeNull()

                    shouldThrow<InvitationNotValid> { second.acting { acceptInvitation(token, Actor.Anonymous) } }
                }
            }

            test("a user who already accepted gets no new link") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.active()

                    tenant.acting { issueInvitation(user, Actor.System) }.shouldBeNull()

                    tenant.rows("invitations").shouldBeEmpty()
                }
            }

            test("a deleted user gets no link") {
                Identity().run {
                    val tenant = tenant()

                    tenant.acting { issueInvitation(UUID.randomUUID(), Actor.System) }.shouldBeNull()
                }
            }
        }

        context("the invitation cleanup") {
            test("removes expired rows and keeps live ones and their users") {
                Identity().run {
                    val tenant = tenant()
                    val expired = tenant.invite("ada@acme.test")
                    tenant.acting { issueInvitation(expired, Actor.System) }
                    clock.offset = TTL.plusSeconds(1)
                    val live = tenant.invite("grace@acme.test")
                    tenant.acting { issueInvitation(live, Actor.System) }

                    tenant.inTransaction { service.invitationCleanup.delete(it, clock.instant().atOffset(ZoneOffset.UTC)) }

                    tenant.rows("invitations").map { it["user_id"] }.shouldContainExactly(live)
                    tenant.rows("users") shouldHaveSize 2
                }
            }

            test("has a stable name, which is its lock") {
                Identity().run {
                    val cleanup: TenantCleanup = service.invitationCleanup

                    cleanup.name shouldBe "invitations"
                }
            }
        }

        context("the last admin") {
            test("cannot be blocked, demoted or erased") {
                Identity().run {
                    val tenant = tenant()
                    val admin = tenant.active(role = TENANT_ADMIN)

                    shouldThrow<LastAdminRequired> { tenant.acting { block(admin, ADMIN) } }
                    shouldThrow<LastAdminRequired> { tenant.acting { changeRole(admin, USER, ADMIN) } }
                    shouldThrow<LastAdminRequired> { tenant.acting { eraseUser(admin, ADMIN) } }

                    val view = tenant.acting { user(admin) }.shouldNotBeNull()
                    view.status shouldBe UserStatus.ACTIVE
                    view.role shouldBe TENANT_ADMIN
                }
            }

            test("two admins can lose one of them") {
                Identity().run {
                    val tenant = tenant()
                    val first = tenant.active("ada@acme.test", TENANT_ADMIN)
                    val second = tenant.active("grace@acme.test", TENANT_ADMIN)

                    tenant.acting { block(first, ADMIN) }

                    shouldThrow<LastAdminRequired> { tenant.acting { block(second, ADMIN) } }
                }
            }

            test("an invited admin does not stand in for an active one") {
                Identity().run {
                    val tenant = tenant()
                    val active = tenant.active("ada@acme.test", TENANT_ADMIN)
                    tenant.invite("grace@acme.test", TENANT_ADMIN)

                    shouldThrow<LastAdminRequired> { tenant.acting { block(active, ADMIN) } }
                }
            }

            test("two admins blocking each other at once leave one") {
                Identity().run {
                    val tenant = tenant()
                    val admins = listOf(tenant.active("ada@acme.test", TENANT_ADMIN), tenant.active("grace@acme.test", TENANT_ADMIN))
                    // The audit record runs after the update and before the commit. Both reach it only if nothing locks them apart.
                    val bothUpdated = CyclicBarrier(2)
                    audit.onChange = { runCatching { bothUpdated.await(1, TimeUnit.SECONDS) } }

                    val outcomes =
                        admins
                            .map { admin -> CompletableFuture.supplyAsync { runCatching { tenant.acting { block(admin, ADMIN) } } } }
                            .map { it.get(WAIT_SECONDS, TimeUnit.SECONDS) }

                    outcomes.count { it.isSuccess } shouldBe 1
                    outcomes.mapNotNull { it.exceptionOrNull() }.single().shouldBeInstanceOf<LastAdminRequired>()
                }
            }
        }

        context("the active admins") {
            test("are the active admins by id, without invited or blocked admins or users") {
                Identity().run {
                    val tenant = tenant()
                    val ada = tenant.active("ada@acme.test", TENANT_ADMIN)
                    val grace = tenant.active("grace@acme.test", TENANT_ADMIN)
                    val blocked = tenant.active("blocked@acme.test", TENANT_ADMIN)
                    tenant.acting { block(blocked, ADMIN) }
                    tenant.invite("invited@acme.test", TENANT_ADMIN)
                    tenant.active("user@acme.test")

                    tenant.acting { activeAdmins() }.shouldContainExactly(listOf(ada, grace).sortedBy { it.toString() })
                }
            }

            test("are none in a tenant without an active admin") {
                Identity().run {
                    val tenant = tenant()
                    tenant.invite(role = TENANT_ADMIN)

                    tenant.acting { activeAdmins() }.shouldBeEmpty()
                }
            }
        }

        context("blocking") {
            test("a blocked user can return") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.active()

                    tenant.acting { block(user, ADMIN) }
                    tenant.acting { user(user) }.shouldNotBeNull().status shouldBe UserStatus.BLOCKED

                    tenant.acting { unblock(user, ADMIN) }
                    tenant.acting { user(user) }.shouldNotBeNull().status shouldBe UserStatus.ACTIVE
                }
            }

            test("a missing user answers as not found") {
                Identity().run {
                    val tenant = tenant()

                    shouldThrow<UserNotFound> { tenant.acting { block(UUID.randomUUID(), ADMIN) } }
                }
            }

            test("a broken status rule keeps the user as it was") {
                Identity().run {
                    val tenant = tenant()

                    listOf(tenant.invite(), tenant.named("ada")).forEach { user ->
                        shouldThrow<ForbiddenUserChange> { tenant.acting { block(user, ADMIN) } }

                        tenant.acting { user(user) }.shouldNotBeNull().status shouldBe UserStatus.INVITED
                    }
                }
            }
        }

        context("erasing") {
            test("takes the user, the key, the profile and the invitation, and the address is free again") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.invite()
                    tenant.acting { issueInvitation(user, Actor.System) }

                    tenant.acting { eraseUser(user, ADMIN) }

                    listOf("users", "user_keys", "user_profiles", "invitations").forEach { tenant.rows(it).shouldBeEmpty() }
                    tenant.acting { emailOf(user) }.shouldBeNull()
                    tenant.invite() shouldNotBe user
                }
            }

            test("publishes an event with the IDs alone, for the erasure journal") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.invite()

                    tenant.acting { eraseUser(user, ADMIN) }

                    val event = tenant.events().single { it["event_type"] == IdentityEvents.ERASED }
                    event["aggregate_type"] shouldBe IdentityEvents.AGGREGATE
                    event["aggregate_id"] shouldBe user
                    event["payload"] shouldBe "{}"
                }
            }

            test("a refused erasure publishes nothing") {
                Identity().run {
                    val tenant = tenant()
                    val admin = tenant.active(role = TENANT_ADMIN)

                    shouldThrow<LastAdminRequired> { tenant.acting { eraseUser(admin, ADMIN) } }

                    tenant.events().filter { it["event_type"] == IdentityEvents.ERASED }.shouldBeEmpty()
                }
            }

            test("a user who comes back by the same address gets a new ID") {
                Identity().run {
                    val tenant = tenant()
                    val first = tenant.active()
                    tenant.acting { eraseUser(first, ADMIN) }

                    val second = tenant.active()

                    second shouldNotBe first
                    tenant.acting { user(first) }.shouldBeNull()
                }
            }

            test("applied again after a restore, it ignores the last-admin rule and is audited under the system") {
                Identity().run {
                    val tenant = tenant()
                    val admin = tenant.active(role = TENANT_ADMIN)

                    tenant.acting { eraseAgain(admin) } shouldBe true

                    listOf("users", "user_keys", "user_profiles").forEach { tenant.rows(it).shouldBeEmpty() }
                    audit.changes.last().run {
                        actor shouldBe Actor.System
                        action shouldBe IdentityEvents.ERASED
                        target shouldBe AuditTarget.user(admin)
                    }
                }
            }

            test("applied again to a user who is gone, it changes nothing") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.invite()
                    tenant.acting { eraseUser(user, ADMIN) }
                    val before = actions()

                    tenant.acting { eraseAgain(user) } shouldBe false

                    actions() shouldBe before
                    tenant.events().count { it["event_type"] == IdentityEvents.ERASED } shouldBe 1
                }
            }
        }

        context("aggregates") {
            test("editing the profile and changing the status do not conflict") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.active()
                    val rows = UserProfiles()
                    val staleProfile = tenant.inTransaction { rows.find(it, user) }.shouldNotBeNull()

                    tenant.acting { block(user, ADMIN) }

                    staleProfile.update(byteArrayOf(1), byteArrayOf(2))
                    tenant.inTransaction { rows.save(it, staleProfile) } shouldBe staleProfile.version + 1
                    tenant.acting { user(user) }.shouldNotBeNull().status shouldBe UserStatus.BLOCKED
                }
            }

            test("each aggregate still conflicts with itself") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.active()
                    val rows = Users()
                    val stale = tenant.inTransaction { rows.find(it, user) }.shouldNotBeNull()

                    tenant.acting { block(user, ADMIN) }

                    stale.block(otherActiveAdmins = 1)
                    shouldThrow<VersionConflictException> { tenant.inTransaction { rows.save(it, stale) } }
                }
            }

            test("the profile refers to the user only by ID") {
                UserProfile::class.java.declaredFields.map { it.type } shouldNotContain User::class.java
            }
        }

        context("the profile") {
            test("reads back what was stored") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.active()

                    tenant.acting { updateProfile(user, ProfileChange(NAME, PHONE), Actor.User(user), IP) }

                    val profile = tenant.acting { profile(user) }.shouldNotBeNull()
                    profile.name shouldBe NAME
                    profile.phone shouldBe PHONE
                }
            }

            test("a name given at the invitation is stored in the profile") {
                Identity().run {
                    val tenant = tenant()

                    val user = tenant.acting { invite(EMAIL, USER, ADMIN, IP, NAME) }

                    tenant.acting { profile(user) }.shouldNotBeNull().name shouldBe NAME
                }
            }

            test("toString of the view prints no personal data") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.active()
                    tenant.acting { updateProfile(user, ProfileChange(NAME, PHONE), Actor.User(user)) }

                    val printed = tenant.acting { profile(user) }.toString()

                    printed shouldNotContain NAME
                    printed shouldNotContain PHONE
                }
            }
        }

        context("the list of people") {
            fun TenantContext.createdAt(
                identity: Identity,
                user: UUID,
                at: String,
            ) = with(identity) { sql.update("UPDATE ${table("users")} SET created_at = ?::timestamptz WHERE id = ?", at, user) }

            test("shows the newest first, page by page, also where users were created at the same time") {
                val identity = Identity()
                identity.run {
                    val tenant = tenant()
                    val old = tenant.acting { invite("old@acme.test", USER, ADMIN, name = NAME) }
                    val twins = listOf("one@acme.test", "two@acme.test").map { tenant.invite(it) }
                    tenant.createdAt(identity, old, "2026-01-01T00:00:00Z")
                    twins.forEach { tenant.createdAt(identity, it, "2026-02-01T00:00:00.123456Z") }

                    val pages = (0..2).map { tenant.acting { people(PeopleFilter(), 1, offset = it) } }
                    tenant.acting { people(PeopleFilter(), 1, offset = 3) }.shouldBeEmpty()
                    tenant.acting { countPeople(PeopleFilter()) } shouldBe 3
                    tenant.acting { countPeople(PeopleFilter(among = setOf(old, UUID.randomUUID()))) } shouldBe 1

                    pages.map { it.single().user.id } shouldContainExactly
                        twins.sortedWith { a, b -> b.toString().compareTo(a.toString()) } + old
                    val shown = pages.last().single()
                    shown.logins.shown shouldBe "old@acme.test"
                    shown.name shouldBe NAME
                    pages.first().single().name shouldBe null
                }
            }

            test("is narrowed by role, status and a set of users, and all of them together") {
                Identity().run {
                    val tenant = tenant()
                    val admin = tenant.active("admin@acme.test", TENANT_ADMIN)
                    val active = tenant.active("active@acme.test")
                    val invited = tenant.invite("invited@acme.test")

                    fun ids(filter: PeopleFilter) = tenant.acting { people(filter, 10) }.map { it.user.id }.toSet()

                    ids(PeopleFilter()) shouldBe setOf(admin, active, invited)
                    ids(PeopleFilter(role = TENANT_ADMIN)) shouldBe setOf(admin)
                    ids(PeopleFilter(status = UserStatus.ACTIVE)) shouldBe setOf(admin, active)
                    ids(PeopleFilter(among = setOf(active, invited, UUID.randomUUID()))) shouldBe setOf(active, invited)
                    ids(PeopleFilter(USER, UserStatus.ACTIVE, setOf(admin, active, invited))) shouldBe setOf(active)
                    ids(PeopleFilter(among = emptySet())) shouldBe emptySet()
                }
            }

            test("names those of the asked users who are there") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.invite()
                    val erased = tenant.invite("erased@acme.test")
                    tenant.acting { eraseUser(erased, ADMIN) }

                    val people = tenant.acting { people(listOf(user, erased)) }

                    people.keys shouldBe setOf(user)
                    people.getValue(user).logins.email shouldBe EMAIL
                    tenant().acting { people(listOf(user)) } shouldBe emptyMap()
                    tenant.acting { people(emptyList()) } shouldBe emptyMap()
                    people.toString() shouldNotContain EMAIL
                }
            }
        }

        context("the claims of a user") {
            test("give each asked field and nothing more") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.active()
                    tenant.acting { updateProfile(user, ProfileChange(NAME, PHONE), ADMIN) }

                    tenant.acting { claims(user, setOf(UserClaim.EMAIL, UserClaim.NAME)) } shouldBe
                        mapOf(UserClaim.EMAIL to EMAIL, UserClaim.NAME to NAME)
                    tenant.acting { claims(user, setOf(UserClaim.PHONE)) } shouldBe mapOf(UserClaim.PHONE to PHONE)
                    tenant.acting { claims(user, emptySet()) } shouldBe emptyMap()
                }
            }

            test("leave out a field without a value") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.active()

                    tenant.acting { claims(user, UserClaim.entries.toSet()) } shouldBe mapOf(UserClaim.EMAIL to EMAIL)
                }
            }

            test("decrypt only the asked fields: a broken field that was not asked for does not matter") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.active()
                    tenant.acting { updateProfile(user, ProfileChange(NAME, PHONE), ADMIN) }
                    sql.update("UPDATE ${tenant.table("user_profiles")} SET phone_ciphertext = '\\x00'::bytea WHERE user_id = ?", user)

                    tenant.acting { claims(user, setOf(UserClaim.EMAIL, UserClaim.NAME)) }.keys shouldBe
                        setOf(UserClaim.EMAIL, UserClaim.NAME)
                    shouldThrow<FieldDecryptionException> { tenant.acting { claims(user, setOf(UserClaim.PHONE)) } }
                }
            }

            test("of a user who is gone are refused") {
                Identity().run {
                    val tenant = tenant()

                    shouldThrow<UserNotFound> { tenant.acting { claims(UUID.randomUUID(), setOf(UserClaim.EMAIL)) } }
                }
            }
        }

        context("data at rest") {
            test("no table holds personal data or a token in the open") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.invite()
                    tenant.acting { updateProfile(user, ProfileChange(NAME, PHONE), ADMIN) }
                    val token = tenant.acting { issueInvitation(user, Actor.System) }.shouldNotBeNull()

                    val stored = listOf("users", "user_profiles", "invitations").flatMap { tenant.rows(it) }.flatMap { it.values }

                    stored.shouldNotBeEmpty()
                    listOf(EMAIL, "lovelace", NAME, PHONE, token).forEach { secret ->
                        stored.map(::printed).forEach { it shouldNotContain secret }
                    }
                    tenant.events().map(::printed).forEach { it shouldNotContain EMAIL }
                }
            }

            test("the ciphertext of one user does not open under another") {
                Identity().run {
                    val tenant = tenant()
                    val first = tenant.invite("ada@acme.test")
                    val second = tenant.invite("grace@acme.test")
                    val stolen =
                        sql.queryForObject(
                            "SELECT email_ciphertext FROM ${tenant.table("users")} WHERE id = ?",
                            ByteArray::class.java,
                            first,
                        )

                    sql.update("UPDATE ${tenant.table("users")} SET email_ciphertext = ? WHERE id = ?", stolen, second)

                    shouldThrow<FieldDecryptionException> { tenant.acting { emailOf(second) } }
                }
            }

            test("a key without a user cannot commit") {
                Identity().run {
                    val tenant = tenant()

                    shouldThrow<DataAccessException> {
                        sql.update("INSERT INTO ${tenant.table("user_keys")} (user_id, keyset) VALUES (?, '\\x00')", UUID.randomUUID())
                    }
                }
            }
        }

        context("the audit") {
            test("records the creation, a block, a return and a role change") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.active()
                    audit.changes.clear()

                    tenant.acting { block(user, ADMIN, IP) }
                    tenant.acting { unblock(user, ADMIN, IP) }
                    tenant.acting { changeRole(user, TENANT_ADMIN, ADMIN, IP) }

                    actions().shouldContainExactly("user.blocked", "user.unblocked", "user.role_changed")
                    audit.changes.forEach {
                        it.actor shouldBe ADMIN
                        it.target shouldBe AuditTarget.user(user)
                        it.ip shouldBe IP
                    }
                    audit.changes.last().details shouldBe mapOf("from" to "USER", "to" to "TENANT_ADMIN")
                }
            }

            test("the creation names the actor, the target and the role, never the address") {
                Identity().run {
                    val tenant = tenant()

                    val user = tenant.invite(role = TENANT_ADMIN)

                    val record = audit.changes.single()
                    record.action shouldBe "user.created"
                    record.actor shouldBe ADMIN
                    record.target shouldBe AuditTarget.user(user)
                    record.ip shouldBe IP
                    record.details shouldBe mapOf("role" to "TENANT_ADMIN")
                }
            }

            test("issuing, accepting, editing and erasing are recorded") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.invite()
                    val token = tenant.acting { issueInvitation(user, Actor.System) }.shouldNotBeNull()
                    tenant.acting { acceptInvitation(token, Actor.Anonymous, IP) }
                    tenant.acting { updateProfile(user, ProfileChange(NAME, null), Actor.User(user)) }
                    tenant.acting { eraseUser(user, ADMIN) }

                    actions().shouldContainExactly(
                        "user.created",
                        "user.invitation_issued",
                        "user.invitation_accepted",
                        "user.profile_updated",
                        "user.erased",
                    )
                    audit.changes.flatMap { it.details.values }.forEach { value ->
                        listOf(EMAIL, NAME).forEach { value shouldNotContain it }
                    }
                }
            }

            test("an unchanged role writes nothing") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.active()
                    audit.changes.clear()

                    tenant.acting { changeRole(user, USER, ADMIN) }

                    audit.changes.shouldBeEmpty()
                }
            }

            test("a refused change writes nothing") {
                Identity().run {
                    val tenant = tenant()
                    val admin = tenant.active(role = TENANT_ADMIN)
                    audit.changes.clear()

                    shouldThrow<LastAdminRequired> { tenant.acting { block(admin, ADMIN) } }

                    audit.changes.shouldBeEmpty()
                }
            }

            test("a change of state fails with its audit record") {
                Identity().run {
                    val tenant = tenant()
                    val user = tenant.active()
                    audit.failing = true

                    shouldThrow<IllegalStateException> { tenant.acting { block(user, ADMIN) } }

                    audit.failing = false
                    tenant.acting { user(user) }.shouldNotBeNull().status shouldBe UserStatus.ACTIVE
                }
            }
        }
    })

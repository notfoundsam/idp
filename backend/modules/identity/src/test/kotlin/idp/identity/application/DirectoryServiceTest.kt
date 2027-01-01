package idp.identity.application

import idp.identity.domain.DirectoryDecides
import idp.identity.domain.InvalidEmail
import idp.identity.domain.InvalidUsername
import idp.identity.domain.LastAdminRequired
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.crypto.adapter.OpenBaoKeyManagementService
import idp.sharedkernel.migration.TenantSchema
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.security.UserRole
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
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Duration
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

private const val ADA = "ada@acme.test"
private const val BOB = "bob@acme.test"
private const val NUMBER = "00123"
private val ADMIN = Actor.User(UUID.randomUUID())
private val DIRECTORY = Actor.System

private class DirectoryRecords : AuditLog {
    val changes = CopyOnWriteArrayList<AuditRecord>()

    override fun recordChange(record: AuditRecord) {
        changes += record
    }

    override fun recordDenial(record: AuditRecord) = error("a directory denies nothing")
}

private class Directory {
    private val database = TestDatabase.migrated()
    val sql = JdbcTemplate(database.owner())
    private val kms = OpenBaoKeyManagementService(TestOpenBao.address, TestOpenBao.TOKEN)
    private val runtime = database.role("app_runtime")
    private val transaction = TenantTransaction(runtime)
    private val keys = KeyHierarchy(kms, transaction, PlatformTransaction(runtime), Duration.ofMinutes(1))
    private val audit = DirectoryRecords()
    private val clock = MovableClock()
    val identity = IdentityService(transaction, keys, audit, OutboxPublisher(), clock)
    val service = DirectoryService(transaction, keys, audit, OutboxPublisher(), identity, clock)
    private val links = AccessLinkService(transaction, identity, audit, clock)

    fun tenant(maxUsers: Long? = null): TenantContext {
        val id = database.tenantSchema()
        sql.update("INSERT INTO platform.tenants (id, name, status) VALUES (?, 'tenant', 'ACTIVE')", id)
        val limits = maxUsers?.let { mapOf(Limit.MAX_USERS to it) }.orEmpty()
        val context = TenantContext(id, kms.createKey("tenant-${UUID.randomUUID()}"), Entitlements(Plan.HUB, overrides = limits))
        TenantContext.with(context) { keys.createTenantKey() }
        return context
    }

    fun <T> TenantContext.acting(block: DirectoryService.() -> T): T = TenantContext.with(this) { service.block() }

    fun <T> TenantContext.asking(block: IdentityService.() -> T): T = TenantContext.with(this) { identity.block() }

    /** One who accepted an invitation. */
    fun TenantContext.active(
        email: String,
        role: UserRole = UserRole.USER,
    ): UUID =
        asking {
            invite(email, role, ADMIN).also { acceptInvitation(checkNotNull(issueInvitation(it, ADMIN)), Actor.Anonymous) }
        }.also { forget() }

    /** One without an email, who used the link of an admin. */
    fun TenantContext.activeByUsername(username: String): UUID =
        asking {
            invite(null, UserRole.USER, ADMIN, username = username).also { acceptInvitation(activation(it), Actor.Anonymous) }
        }.also { forget() }

    fun TenantContext.activation(user: UUID): String =
        TenantContext.with(this) { links.issueActivations(setOf(user), ADMIN) }.single().token

    fun TenantContext.reset(user: UUID): String = TenantContext.with(this) { links.issueReset(user, ADMIN) }.token

    fun TenantContext.named(
        user: UUID,
        login: String,
    ): DirectoryUser = acting { change(user, DirectoryChange(login), DIRECTORY) }.user

    fun TenantContext.logins(user: UUID): Pair<String?, String?> = asking { loginsOf(user) }.shouldNotBeNull().run { email to username }

    fun TenantContext.notices(): List<String> =
        sql.queryForList("SELECT kind FROM \"${TenantSchema(tenantId).name}\".user_notices", String::class.java).filterNotNull()

    fun TenantContext.provisioned(
        login: String = ADA,
        name: String? = "Ada Lovelace",
        externalId: String? = null,
        active: Boolean? = null,
    ): DirectoryUser = acting { create(login, DirectoryChange(name = name, externalId = externalId, active = active), DIRECTORY).user }

    fun TenantContext.status(id: UUID): UserStatus = asking { user(id) }.shouldNotBeNull().status

    fun TenantContext.events(type: String): Int =
        sql.queryForObject("SELECT count(*) FROM platform.outbox WHERE tenant_id = ? AND event_type = ?", Int::class.java, tenantId, type)!!

    fun TenantContext.invitations(): Int =
        sql.queryForObject("SELECT count(*) FROM \"${TenantSchema(tenantId).name}\".invitations", Int::class.java)!!

    fun forget() = audit.changes.clear()

    fun actions(): List<String> = audit.changes.map { it.action }
}

class DirectoryServiceTest :
    FunSpec({
        context("a user without an email") {
            test("comes in by a username, which reads back as it was sent, and gets no mail") {
                Directory().run {
                    val tenant = tenant()

                    val user = tenant.provisioned("JYoung", externalId = "jyoung")

                    user.run { listOf(login, email, active) } shouldBe listOf("JYoung", null, true)
                    tenant.events(IdentityEvents.INVITED) shouldBe 0
                    tenant.acting { listOf(findByLogin("jyoung"), findByExternalId("jyoung"), find(user.id)) }.map { it?.login } shouldBe
                        listOf("JYoung", "JYoung", "JYoung")
                    tenant.acting { managed(0, 10) }.run { first.map { it.login } to second } shouldBe (listOf("JYoung") to 1)
                    actions() shouldBe listOf("user.created", "user.directory_managed", "user.directory_changed")
                    shouldThrow<DirectoryUserExists> { tenant.provisioned("jyoung") }
                }
            }

            test("is told from one whose number differs by a zero") {
                Directory().run {
                    val tenant = tenant()

                    val users = listOf(NUMBER, "123").map { tenant.provisioned(it).id }

                    listOf(NUMBER, "123").map { tenant.acting { findByLogin(it) }?.id } shouldBe users
                }
            }

            test("returns from a block without a mail, by the directory and by an admin after it let go") {
                Directory().run {
                    val tenant = tenant()
                    val user = tenant.provisioned(NUMBER).id
                    tenant.activation(user)

                    tenant.acting { change(user, DirectoryChange(active = false), DIRECTORY) }.stopped shouldBe true
                    tenant.invitations() shouldBe 0
                    tenant.acting { change(user, DirectoryChange(active = true), DIRECTORY) }
                    tenant.status(user) shouldBe UserStatus.INVITED

                    tenant.acting { release(user, DIRECTORY) }
                    tenant.asking { unblock(user, ADMIN) }
                    tenant.status(user) shouldBe UserStatus.INVITED
                    tenant.events(IdentityEvents.INVITED) shouldBe 0
                }
            }

            test("comes back under the same username after the directory deleted them") {
                Directory().run {
                    val tenant = tenant()
                    val user = tenant.activeByUsername(NUMBER)
                    tenant.named(user, NUMBER)
                    tenant.acting { release(user, DIRECTORY) }
                    tenant.acting { findByLogin(NUMBER) }.shouldBeNull()

                    tenant.provisioned(NUMBER).id shouldBe user

                    tenant.status(user) shouldBe UserStatus.ACTIVE
                }
            }
        }

        context("the login the directory names") {
            test("takes over a user from a file by either login, and the other stays") {
                Directory().run {
                    val tenant = tenant()
                    val user = tenant.asking { invite(ADA, UserRole.USER, ADMIN, username = NUMBER) }
                    forget()

                    tenant.acting { listOf(findByLogin(ADA), findByLogin(NUMBER), findByEmail(ADA)) }.map { it?.login } shouldBe
                        listOf(ADA, NUMBER, ADA)
                    repeat(2) { tenant.named(user, NUMBER).run { listOf(login, email) } shouldBe listOf(NUMBER, ADA) }

                    tenant.logins(user) shouldBe (ADA to NUMBER)
                    actions() shouldBe listOf("user.directory_managed")
                    tenant.events(IdentityEvents.CHANGED) shouldBe 0
                }
            }

            test("is the only one that finds the user, so nobody else is joined to the account") {
                Directory().run {
                    val tenant = tenant()
                    val user = tenant.asking { invite(ADA, UserRole.USER, ADMIN, username = NUMBER) }

                    tenant.named(user, NUMBER)
                    tenant.acting { findByLogin(ADA) }.shouldBeNull()
                    tenant.acting { findByLogin(NUMBER) }?.id shouldBe user
                    tenant.acting { findByEmail(ADA) }?.login shouldBe NUMBER
                    shouldThrow<DirectoryUserExists> { tenant.provisioned(ADA) }

                    tenant.named(user, ADA)
                    tenant.acting { findByLogin(NUMBER) }.shouldBeNull()
                    tenant.acting { findByLogin(ADA) }?.id shouldBe user
                }
            }

            test("a username in place of an email ends the email, tells its owner and keeps the password") {
                Directory().run {
                    val tenant = tenant()
                    val bob = tenant.active(BOB)
                    tenant.named(bob, BOB)
                    val reset = tenant.asking { issuePasswordReset(bob, Actor.System) }.shouldNotBeNull()
                    forget()

                    tenant.named(bob, NUMBER).run { listOf(login, email) } shouldBe listOf(NUMBER, null)

                    tenant.logins(bob) shouldBe (null to NUMBER)
                    tenant.status(bob) shouldBe UserStatus.ACTIVE
                    tenant.asking { previousEmailOf(bob) } shouldBe BOB
                    tenant.asking { passwordResetOwner(reset) }.shouldBeNull()
                    listOf(IdentityEvents.EMAIL_CHANGED, IdentityEvents.CHANGED).map { tenant.events(it) } shouldBe listOf(1, 1)
                    actions() shouldBe listOf("user.username_changed", "user.email_removed")
                }
            }

            test(
                "an email in place of a username is added with a notice, ends the link of an admin and goes again with the next username",
            ) {
                Directory().run {
                    val tenant = tenant()
                    val user = tenant.activeByUsername(NUMBER)
                    tenant.named(user, NUMBER)
                    val reset = tenant.reset(user)
                    forget()

                    tenant.named(user, ADA).run { listOf(login, email) } shouldBe listOf(ADA, ADA)

                    tenant.logins(user) shouldBe (ADA to NUMBER)
                    tenant.notices() shouldBe listOf("EMAIL_ADDED")
                    tenant.asking { previousEmailOf(user) }.shouldBeNull()
                    tenant.asking { passwordResetOwner(reset) }.shouldBeNull()
                    actions() shouldBe listOf("user.email_changed")

                    tenant.named(user, NUMBER)
                    tenant.logins(user) shouldBe (null to NUMBER)
                    tenant.notices().shouldBeEmpty()
                    actions().last() shouldBe "user.email_removed"
                }
            }

            test("another username replaces the old one and leaves an email the directory did not name") {
                Directory().run {
                    val tenant = tenant()
                    val user = tenant.asking { invite(ADA, UserRole.USER, ADMIN, username = NUMBER) }
                    tenant.named(user, NUMBER)

                    tenant.named(user, "00777")

                    tenant.logins(user) shouldBe (ADA to "00777")
                    tenant.asking { findByLogin(NUMBER) }.shouldBeNull()
                    tenant.events(IdentityEvents.EMAIL_CHANGED) shouldBe 0
                }
            }

            test("voids the link of an invited user, and only an email brings a new one") {
                Directory().run {
                    val tenant = tenant()
                    val user = tenant.provisioned(NUMBER).id
                    tenant.activation(user)

                    tenant.named(user, "00777")
                    tenant.invitations() shouldBe 0
                    tenant.events(IdentityEvents.INVITED) shouldBe 0

                    tenant.activation(user)
                    tenant.named(user, ADA)
                    tenant.invitations() shouldBe 0
                    tenant.events(IdentityEvents.INVITED) shouldBe 1
                    tenant.notices().shouldBeEmpty()

                    val mailed = tenant.asking { issueInvitation(user, Actor.System) }.shouldNotBeNull()
                    tenant.named(user, NUMBER)
                    tenant.asking { invitationOwner(mailed) }.shouldBeNull()
                    tenant.asking { previousEmailOf(user) }.shouldBeNull()
                    tenant.events(IdentityEvents.INVITED) shouldBe 1
                }
            }

            test("is refused when somebody else has it, and nothing of the change stays") {
                Directory().run {
                    val tenant = tenant()
                    tenant.provisioned(NUMBER)
                    val bob = tenant.active(BOB)

                    shouldThrow<DirectoryUserExists> {
                        tenant.acting { change(bob, DirectoryChange(NUMBER, name = "Robert"), DIRECTORY) }
                    }

                    tenant.logins(bob) shouldBe (BOB to null)
                    tenant
                        .asking { user(bob) }
                        .shouldNotBeNull()
                        .directory
                        .shouldBeNull()
                }
            }

            test("given to two users at the same time stays with one") {
                Directory().run {
                    val tenant = tenant()
                    val users = List(2) { tenant.provisioned("user$it").id }
                    val callers = Executors.newFixedThreadPool(2)

                    val outcomes =
                        try {
                            callers.invokeAll(users.map { Callable { runCatching { tenant.named(it, NUMBER) } } }).map { it.get() }
                        } finally {
                            callers.shutdownNow()
                        }

                    outcomes.count { it.isSuccess } shouldBe 1
                    (outcomes.firstNotNullOf { it.exceptionOrNull() } is DirectoryUserExists) shouldBe true
                }
            }

            test("is free of the directory after it deleted the user or was disconnected") {
                Directory().run {
                    val tenant = tenant()
                    val released = tenant.active(BOB)
                    tenant.named(released, BOB)
                    val disconnected = tenant.provisioned(NUMBER).id

                    tenant.acting { release(released, DIRECTORY) }
                    tenant.acting { disconnect(ADMIN) }
                    tenant.asking { unblock(released, ADMIN) }

                    tenant.asking { changeUsername(released, "bob", ADMIN) }
                    tenant.asking { changeUsername(disconnected, "ada", ADMIN) }
                    tenant.logins(released) shouldBe (BOB to "bob")
                    tenant.logins(disconnected) shouldBe (null to "ada")
                }
            }
        }

        context("creating") {
            test("invites the user under the name and ID of the directory, which finds them by either and in its list") {
                Directory().run {
                    val tenant = tenant()

                    val user = tenant.provisioned(externalId = "jyoung")

                    user.run { listOf(login, email, name, externalId, active) } shouldBe listOf(ADA, ADA, "Ada Lovelace", "jyoung", true)
                    tenant.asking { user(user.id) }.shouldNotBeNull().run { listOf(role, status, directory) } shouldBe
                        listOf(UserRole.USER, UserStatus.INVITED, DirectoryState.ACTIVE)
                    tenant.events(IdentityEvents.INVITED) shouldBe 1
                    tenant.acting { findByEmail(ADA.uppercase()) }?.id shouldBe user.id
                    tenant.acting { findByExternalId("jyoung") }?.id shouldBe user.id
                    tenant.acting { findByExternalId("JYOUNG") }.shouldBeNull()
                    tenant.acting { managed(0, 10) }.run { first.map { it.id } to second } shouldBe (listOf(user.id) to 1)
                    actions() shouldBe listOf("user.created", "user.directory_managed", "user.directory_changed")
                }
            }

            test("is refused for an address or an external ID that is there, and at the user limit") {
                Directory().run {
                    val tenant = tenant(maxUsers = 2)
                    tenant.active(BOB)
                    tenant.provisioned(externalId = "one")

                    shouldThrow<DirectoryUserExists> { tenant.provisioned(BOB) }
                    shouldThrow<UserLimitReached> { tenant.provisioned("carol@acme.test") }
                    shouldThrow<InvalidEmail> { tenant.provisioned("ada@") }
                    shouldThrow<InvalidUsername> { tenant.provisioned("j young") }

                    val roomy = tenant()
                    roomy.provisioned(externalId = "one")
                    shouldThrow<DirectoryUserExists> { roomy.provisioned(BOB, externalId = "one") }
                    roomy.asking { findByLogin(BOB) }.shouldBeNull()
                }
            }

            test("of an inactive user takes no place and sends nobody a link") {
                Directory().run {
                    val tenant = tenant()

                    val user = tenant.provisioned(active = false)

                    user.active shouldBe false
                    tenant.status(user.id) shouldBe UserStatus.BLOCKED
                    tenant.asking { issueInvitation(user.id, Actor.System) }.shouldBeNull()
                }
            }

            test("by callers at the same time ends in one user") {
                Directory().run {
                    val tenant = tenant()
                    val callers = Executors.newFixedThreadPool(6)

                    val outcomes =
                        try {
                            callers.invokeAll(List(6) { Callable { runCatching { tenant.provisioned() } } }).map { it.get() }
                        } finally {
                            callers.shutdownNow()
                        }

                    outcomes.count { it.isSuccess } shouldBe 1
                    outcomes.mapNotNull { it.exceptionOrNull() }.forEach { (it is DirectoryUserExists) shouldBe true }
                    tenant.events(IdentityEvents.INVITED) shouldBe 1
                }
            }
        }

        context("changing") {
            test("takes over a user who is there, and a repeat writes nothing") {
                Directory().run {
                    val tenant = tenant()
                    val bob = tenant.active(BOB)
                    val change = DirectoryChange(BOB, "Bob Builder", "bob", active = true)

                    repeat(2) { tenant.acting { change(bob, change, DIRECTORY) }.stopped shouldBe false }

                    actions() shouldBe listOf("user.directory_managed", "user.directory_changed")
                    tenant.asking { user(bob) }.shouldNotBeNull().directory shouldBe DirectoryState.ACTIVE
                    tenant.asking { profile(bob) }?.name shouldBe "Bob Builder"
                    tenant.status(bob) shouldBe UserStatus.ACTIVE
                }
            }

            test("the address moves with a notice to the old one, and a waiting change of the user is dropped") {
                Directory().run {
                    val tenant = tenant()
                    val bob = tenant.active(BOB)
                    tenant.asking { requestEmailChange(bob, "private@bob.test", ADMIN) }

                    tenant.acting { change(bob, DirectoryChange(login = "robert@acme.test"), DIRECTORY) }.user.email shouldBe
                        "robert@acme.test"

                    tenant.asking { emailOf(bob) } shouldBe "robert@acme.test"
                    tenant.asking { previousEmailOf(bob) } shouldBe BOB
                    tenant.asking { pendingEmailOf(bob) }.shouldBeNull()
                    tenant.events(IdentityEvents.EMAIL_CHANGED) shouldBe 1
                    tenant.asking { findByLogin(BOB) }.shouldBeNull()
                }
            }

            test("the address of an invited user moves with a new link, and the old link is void") {
                Directory().run {
                    val tenant = tenant()
                    val user = tenant.provisioned()
                    val old = tenant.asking { issueInvitation(user.id, Actor.System) }.shouldNotBeNull()

                    tenant.acting { change(user.id, DirectoryChange(login = BOB), DIRECTORY) }

                    tenant.asking { invitationOwner(old) }.shouldBeNull()
                    tenant.events(IdentityEvents.INVITED) shouldBe 2
                    tenant.events(IdentityEvents.EMAIL_CHANGED) shouldBe 0
                }
            }

            test("neither takes an address that is there nor changes the one of an admin") {
                Directory().run {
                    val tenant = tenant()
                    val admin = tenant.active("boss@acme.test", UserRole.TENANT_ADMIN)
                    val user = tenant.provisioned()

                    shouldThrow<DirectoryUserExists> {
                        tenant.acting {
                            change(
                                user.id,
                                DirectoryChange(login = "boss@acme.test"),
                                DIRECTORY,
                            )
                        }
                    }
                    shouldThrow<AdminLoginFixed> {
                        tenant.acting {
                            change(
                                admin,
                                DirectoryChange(login = "thief@evil.test"),
                                DIRECTORY,
                            )
                        }
                    }

                    shouldThrow<AdminLoginFixed> { tenant.named(admin, NUMBER) }

                    tenant.logins(admin) shouldBe ("boss@acme.test" to null)
                    tenant
                        .asking { user(admin) }
                        .shouldNotBeNull()
                        .directory
                        .shouldBeNull()
                }
            }

            test("refuses a name or an external ID that nobody can read") {
                Directory().run {
                    val tenant = tenant()
                    val user = tenant.provisioned()

                    shouldThrow<InvalidUserName> { tenant.acting { change(user.id, DirectoryChange(name = "a\nb"), DIRECTORY) } }
                    listOf("", "a".repeat(257), "a\u0000").forEach {
                        shouldThrow<InvalidExternalId> { tenant.acting { change(user.id, DirectoryChange(externalId = it), DIRECTORY) } }
                    }
                }
            }
        }

        context("deactivating") {
            test("blocks the user once, and activating lets them back") {
                Directory().run {
                    val tenant = tenant()
                    val bob = tenant.active(BOB)
                    val reset = tenant.asking { issuePasswordReset(bob, Actor.System) }.shouldNotBeNull()
                    forget()

                    fun active(value: Boolean) = tenant.acting { change(bob, DirectoryChange(active = value), DIRECTORY) }

                    listOf(active(false).stopped, active(false).stopped) shouldBe listOf(true, false)
                    tenant.status(bob) shouldBe UserStatus.BLOCKED
                    shouldThrow<DirectoryDecides> { tenant.asking { unblock(bob, ADMIN) } }
                    active(true).user.active shouldBe true
                    tenant.status(bob) shouldBe UserStatus.ACTIVE
                    tenant.asking { passwordResetOwner(reset) }.shouldBeNull()
                    actions() shouldBe listOf("user.directory_managed", "user.blocked", "user.unblocked")
                }
            }

            test("voids the link of an invited user, who gets another on the way back") {
                Directory().run {
                    val tenant = tenant()
                    val user = tenant.provisioned()
                    tenant.asking { issueInvitation(user.id, Actor.System) }

                    tenant.acting { change(user.id, DirectoryChange(active = false), DIRECTORY) }.stopped shouldBe true
                    tenant.invitations() shouldBe 0
                    tenant.acting { change(user.id, DirectoryChange(active = true), DIRECTORY) }

                    tenant.status(user.id) shouldBe UserStatus.INVITED
                    tenant.events(IdentityEvents.INVITED) shouldBe 2
                }
            }

            test("leaves a block by an admin alone, also after the directory says active") {
                Directory().run {
                    val tenant = tenant()
                    val bob = tenant.active(BOB)
                    tenant.asking { block(bob, ADMIN) }

                    listOf(false, true).forEach {
                        tenant.acting { change(bob, DirectoryChange(active = it), DIRECTORY) }.stopped shouldBe
                            false
                    }

                    tenant.status(bob) shouldBe UserStatus.BLOCKED
                    tenant.asking { unblock(bob, ADMIN) }
                    tenant.status(bob) shouldBe UserStatus.ACTIVE
                }
            }

            test("never blocks the last admin, and a return needs a place") {
                Directory().run {
                    val tenant = tenant(maxUsers = 2)
                    val admin = tenant.active("boss@acme.test", UserRole.TENANT_ADMIN)
                    val bob = tenant.active(BOB)

                    shouldThrow<LastAdminRequired> { tenant.acting { change(admin, DirectoryChange(active = false), DIRECTORY) } }
                    tenant.acting { change(bob, DirectoryChange(active = false), DIRECTORY) }
                    tenant.provisioned()
                    shouldThrow<UserLimitReached> { tenant.acting { change(bob, DirectoryChange(active = true), DIRECTORY) } }

                    tenant.status(admin) shouldBe UserStatus.ACTIVE
                    tenant.status(bob) shouldBe UserStatus.BLOCKED
                }
            }
        }

        context("deleting") {
            test("blocks the user, hides them from the directory, and creating them again brings them back") {
                Directory().run {
                    val tenant = tenant()
                    val bob = tenant.active(BOB)
                    tenant.acting { change(bob, DirectoryChange(externalId = "bob"), DIRECTORY) }

                    tenant.acting { release(bob, DIRECTORY) }

                    tenant.status(bob) shouldBe UserStatus.BLOCKED
                    tenant.acting { listOf(find(bob), findByEmail(BOB), findByExternalId("bob")) } shouldBe listOf(null, null, null)
                    tenant.acting { managed(0, 10) }.first.shouldBeEmpty()
                    shouldThrow<UserNotFound> { tenant.acting { release(bob, DIRECTORY) } }
                    shouldThrow<UserNotFound> { tenant.acting { change(bob, DirectoryChange(active = true), DIRECTORY) } }

                    tenant.provisioned(BOB, name = null, externalId = "bob").id shouldBe bob
                    tenant.status(bob) shouldBe UserStatus.ACTIVE
                }
            }

            test("is refused for a user no directory manages, and leaves the last admin") {
                Directory().run {
                    val tenant = tenant()
                    val admin = tenant.active("boss@acme.test", UserRole.TENANT_ADMIN)
                    shouldThrow<UserNotFound> { tenant.acting { release(admin, DIRECTORY) } }
                    tenant.acting { change(admin, DirectoryChange(active = true), DIRECTORY) }

                    shouldThrow<LastAdminRequired> { tenant.acting { release(admin, DIRECTORY) } }

                    tenant.status(admin) shouldBe UserStatus.ACTIVE
                }
            }

            test("lets an admin bring the user back, who is then free of the directory") {
                Directory().run {
                    val tenant = tenant()
                    val bob = tenant.active(BOB)
                    tenant.acting { change(bob, DirectoryChange(active = true), DIRECTORY) }
                    tenant.acting { release(bob, DIRECTORY) }

                    tenant.asking { unblock(bob, ADMIN) }

                    tenant.asking { user(bob) }.shouldNotBeNull().run { listOf(status, directory) } shouldBe listOf(UserStatus.ACTIVE, null)
                }
            }
        }

        test("a managed user does not change the own address, and one free again does") {
            Directory().run {
                val tenant = tenant()
                val bob = tenant.active(BOB)
                tenant.acting { change(bob, DirectoryChange(active = true), DIRECTORY) }
                shouldThrow<DirectoryDecides> { tenant.asking { requestEmailChange(bob, "new@bob.test", Actor.User(bob)) } }

                tenant.acting { release(bob, DIRECTORY) }
                tenant.asking { unblock(bob, ADMIN) }

                tenant.asking { requestEmailChange(bob, "new@bob.test", Actor.User(bob)) }
            }
        }

        test("the pages of managed users together show each one once") {
            Directory().run {
                val tenant = tenant()
                tenant.active("outside@acme.test")
                val users = List(5) { tenant.provisioned("user$it@acme.test").id }

                val pages = listOf(0, 2, 4).map { offset -> tenant.acting { managed(offset, 2) } }

                pages.flatMap { it.first }.map { it.id } shouldBe users
                pages.map { it.second } shouldBe listOf(5, 5, 5)
                pages.last().first shouldHaveSize 1
            }
        }
    })

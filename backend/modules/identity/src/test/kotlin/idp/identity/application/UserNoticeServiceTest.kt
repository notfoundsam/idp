package idp.identity.application

import idp.identity.domain.credential.TotpSecret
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
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

private const val EMAIL = "ada@acme.test"
private const val IP = "198.51.100.7"
private const val KEPT = 5
private val ADMIN = Actor.User(UUID.randomUUID())
private val HOLD: Duration = Duration.ofMinutes(15)
private val LIFETIME: Duration = Duration.ofDays(90)

private class NoticeAudit : AuditLog {
    val changes = CopyOnWriteArrayList<AuditRecord>()

    @Volatile var failing = false

    override fun recordChange(record: AuditRecord) {
        check(!failing) { "audit is down" }
        changes += record
    }

    override fun recordDenial(record: AuditRecord) = error("a notice denies nothing")
}

private class Notices {
    private val database = TestDatabase.migrated()
    private val sql = JdbcTemplate(database.owner())
    private val kms = OpenBaoKeyManagementService(TestOpenBao.address, TestOpenBao.TOKEN)
    private val runtime = database.role("app_runtime")
    private val transaction = TenantTransaction(runtime)
    private val keys = KeyHierarchy(kms, transaction, PlatformTransaction(runtime), Duration.ofMinutes(1))
    val audit = NoticeAudit()
    val clock = MovableClock()
    val identity = IdentityService(transaction, keys, audit, OutboxPublisher(), clock)
    private val links = AccessLinkService(transaction, identity, audit, clock)
    private val totp = TotpService(transaction, keys, audit, OutboxPublisher(), clock)
    val service = serviceHolding(HOLD)
    val tenant = tenant()

    fun tenant(): TenantContext {
        val id = database.tenantSchema()
        sql.update("INSERT INTO platform.tenants (id, name, status) VALUES (?, 'tenant', 'ACTIVE')", id)
        val context = TenantContext(id, kms.createKey("tenant-${UUID.randomUUID()}"))
        TenantContext.with(context) { keys.createTenantKey() }
        return context
    }

    fun serviceHolding(hold: Duration) = UserNoticeService(transaction, audit, hold)

    fun rows(): Int = sql.queryForObject("SELECT count(*) FROM \"${TenantSchema(tenant.tenantId).name}\".user_notices", Int::class.java)!!

    fun <T> acting(block: () -> T): T = TenantContext.with(tenant, block)

    fun withoutEmail(username: String = "ada"): UUID =
        acting {
            val user = identity.invite(null, UserRole.USER, ADMIN, username = username)
            identity.acceptInvitation(links.issueActivations(setOf(user), ADMIN).single().token, Actor.Anonymous)
        }

    fun withEmail(): UUID =
        acting {
            val user = identity.invite(EMAIL, UserRole.USER, ADMIN, username = "ada")
            identity.acceptInvitation(checkNotNull(identity.issueInvitation(user, ADMIN)), Actor.Anonymous)
        }

    fun addTotp(user: UUID) =
        acting {
            val secret = TotpSecret.decoded(totp.enroll(user).secret)
            totp.confirm(user, secret.code(TotpSecret.stepAt(clock.instant())), Actor.User(user)) shouldBe true
        }

    fun resetPassword(user: UUID) = acting { identity.completePasswordReset(links.issueReset(user, ADMIN).token, IP) }

    fun resetMfa(user: UUID) = acting { identity.resetMfa(user, ADMIN, IP) }

    fun addEmail(user: UUID) =
        acting {
            identity.requestEmailChange(user, EMAIL, Actor.User(user))
            identity.confirmEmailChange(checkNotNull(identity.issueEmailChange(user, Actor.System)), IP)
        }

    /** What a login shows that begins once every change so far has waited long enough. */
    fun due(
        user: UUID,
        startedAt: Instant = clock.instant().plus(HOLD),
    ): List<UserNoticeView> = acting { service.dueAt(user, startedAt) }

    fun kinds(user: UUID): List<UserNoticeKind> = due(user).map { it.kind }

    fun cleanUp() =
        acting {
            transaction.execute { identity.noticeCleanup.delete(it, clock.instant().atOffset(ZoneOffset.UTC)) }
        }
}

class UserNoticeServiceTest :
    FunSpec({
        context("what a user without an email is told") {
            test("each change of how they sign in, the newest first, with its time") {
                Notices().run {
                    val user = withoutEmail()
                    due(user).shouldBeEmpty()
                    val before = clock.instant()

                    addTotp(user)
                    resetPassword(user)
                    resetMfa(user)
                    addEmail(user)

                    kinds(user) shouldContainExactly
                        listOf(
                            UserNoticeKind.EMAIL_ADDED,
                            UserNoticeKind.MFA_RESET,
                            UserNoticeKind.PASSWORD_RESET,
                            UserNoticeKind.TOTP_ADDED,
                        )
                    due(user).forEach { (it.occurredAt >= before.minusMillis(1) && it.occurredAt <= clock.instant()) shouldBe true }
                }
            }

            test("nothing of the same changes for a user with an email") {
                Notices().run {
                    val user = withEmail()

                    addTotp(user)
                    acting { identity.completePasswordReset(checkNotNull(identity.issuePasswordReset(user, Actor.System))) }
                    resetMfa(user)
                    acting {
                        identity.requestEmailChange(user, "ada.new@acme.test", Actor.User(user))
                        identity.confirmEmailChange(checkNotNull(identity.issueEmailChange(user, Actor.System)))
                    }

                    due(user).shouldBeEmpty()
                }
            }

            test("nothing more once they have an email, while the notices from before stay") {
                Notices().run {
                    val user = withoutEmail()
                    addEmail(user)

                    addTotp(user)

                    kinds(user) shouldBe listOf(UserNoticeKind.EMAIL_ADDED)
                }
            }

            test("nothing of a change that rolled back") {
                Notices().run {
                    val user = withoutEmail()
                    audit.failing = true

                    shouldThrow<IllegalStateException> { resetMfa(user) }

                    due(user).shouldBeEmpty()
                }
            }

            test("nothing of what happened to somebody else") {
                Notices().run {
                    val user = withoutEmail()
                    val other = withoutEmail("grace")

                    resetMfa(other)

                    due(user).shouldBeEmpty()
                    kinds(other) shouldBe listOf(UserNoticeKind.MFA_RESET)
                }
            }

            test("the last changes of one kind, and many of them hide none of another") {
                Notices().run {
                    val user = withoutEmail()
                    resetPassword(user)
                    repeat(KEPT) { resetMfa(user) }
                    val oldest = due(user).last { it.kind == UserNoticeKind.MFA_RESET }

                    resetMfa(user)

                    kinds(user) shouldBe List(KEPT) { UserNoticeKind.MFA_RESET } + UserNoticeKind.PASSWORD_RESET
                    due(user) shouldNotContain oldest
                }
            }
        }

        context("a change that has just happened") {
            test("waits, so whoever made it neither reads of it nor confirms it in the login right after") {
                Notices().run {
                    val user = withoutEmail()
                    resetPassword(user)
                    val occurredAt = due(user).single().occurredAt

                    due(user, startedAt = occurredAt.plus(HOLD).minusMillis(1)).shouldBeEmpty()
                    due(user, startedAt = occurredAt.plus(HOLD)) shouldHaveSize 1
                }
            }

            test("cannot wait for less than nothing") {
                Notices().run { shouldThrow<IllegalArgumentException> { serviceHolding(Duration.ofSeconds(-1)) } }
            }
        }

        context("confirming") {
            test("deletes what was shown and records which kinds, while a change that came meanwhile stays") {
                Notices().run {
                    val user = withoutEmail()
                    addTotp(user)
                    resetMfa(user)
                    val shown = due(user)
                    resetPassword(user)
                    audit.changes.clear()

                    acting { service.confirm(user, shown.map { it.id }.toSet(), Actor.User(user), IP) }

                    kinds(user) shouldBe listOf(UserNoticeKind.PASSWORD_RESET)
                    audit.changes.single() shouldBe
                        AuditRecord(
                            Actor.User(user),
                            "user.notices_confirmed",
                            AuditTarget.user(user),
                            IP,
                            mapOf("notices" to "TOTP_ADDED,MFA_RESET"),
                        )
                }
            }

            test("leaves the notices of somebody else, and records nothing when there was nothing to delete") {
                Notices().run {
                    val user = withoutEmail()
                    val other = withoutEmail("grace")
                    resetMfa(other)
                    val ids = due(other).map { it.id }.toSet()
                    audit.changes.clear()

                    acting { service.confirm(user, ids + UUID.randomUUID(), Actor.User(user), IP) }

                    kinds(other) shouldBe listOf(UserNoticeKind.MFA_RESET)
                    audit.changes.shouldBeEmpty()
                }
            }

            test("keeps them when it cannot be recorded") {
                Notices().run {
                    val user = withoutEmail()
                    resetMfa(user)
                    val ids = due(user).map { it.id }.toSet()
                    audit.failing = true

                    shouldThrow<IllegalStateException> { acting { service.confirm(user, ids, Actor.User(user)) } }

                    due(user) shouldHaveSize 1
                }
            }
        }

        context("how long a notice is kept") {
            test("90 days, and not a moment more") {
                Notices().run {
                    val user = withoutEmail()
                    resetMfa(user)

                    clock.offset = LIFETIME.minusMinutes(1)
                    cleanUp()
                    kinds(user) shouldBe listOf(UserNoticeKind.MFA_RESET)

                    clock.offset = LIFETIME.plusMinutes(1)
                    cleanUp()
                    due(user).shouldBeEmpty()
                    identity.noticeCleanup.name shouldBe "user-notices"
                }
            }

            test("no longer than the user") {
                Notices().run {
                    val user = withoutEmail()
                    resetMfa(user)

                    acting { identity.eraseUser(user, ADMIN) }

                    rows() shouldBe 0
                }
            }
        }
    })

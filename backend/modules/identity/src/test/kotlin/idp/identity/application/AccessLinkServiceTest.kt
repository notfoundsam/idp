package idp.identity.application

import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.crypto.adapter.OpenBaoKeyManagementService
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.security.UserStatus
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.tenant.TenantTransaction
import idp.sharedkernel.testing.MovableClock
import idp.sharedkernel.testing.TestDatabase
import idp.sharedkernel.testing.TestOpenBao
import idp.sharedkernel.testing.outcome
import idp.sharedkernel.testing.startWaiting
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.ranges.shouldBeIn
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

private const val EMAIL = "ada@acme.test"
private const val IP = "198.51.100.7"
private val ADMIN = Actor.User(UUID.randomUUID())

private class LinkAudit : AuditLog {
    val changes = CopyOnWriteArrayList<AuditRecord>()

    override fun recordChange(record: AuditRecord) {
        changes += record
    }

    override fun recordDenial(record: AuditRecord) = error("a link denies nothing")
}

private class Links {
    private val database = TestDatabase.migrated()
    private val sql = JdbcTemplate(database.owner())
    private val kms = OpenBaoKeyManagementService(TestOpenBao.address, TestOpenBao.TOKEN)
    private val runtime = database.role("app_runtime")
    private val transaction = TenantTransaction(runtime)
    private val keys = KeyHierarchy(kms, transaction, PlatformTransaction(runtime), Duration.ofMinutes(1))
    val audit = LinkAudit()
    val clock = MovableClock()
    val identity = IdentityService(transaction, keys, audit, OutboxPublisher(), clock)
    val service = AccessLinkService(transaction, identity, audit, clock)
    val tenant = tenant()

    fun tenant(): TenantContext {
        val id = database.tenantSchema()
        sql.update("INSERT INTO platform.tenants (id, name, status) VALUES (?, 'tenant', 'ACTIVE')", id)
        val context = TenantContext(id, kms.createKey("tenant-${UUID.randomUUID()}"))
        TenantContext.with(context) { keys.createTenantKey() }
        return context
    }

    fun <T> acting(
        tenant: TenantContext = this.tenant,
        block: () -> T,
    ): T = TenantContext.with(tenant, block)

    fun invited(username: String = "ada"): UUID = acting { identity.invite(null, UserRole.USER, ADMIN, username = username) }

    fun active(username: String = "ada"): UUID =
        invited(username).also { user -> acting { identity.acceptInvitation(activation(user).token, Actor.Anonymous) } }

    fun activation(user: UUID): AccessLink = service.issueActivations(setOf(user), ADMIN, IP).single()

    /** The token of a change to [EMAIL] that [user] asked for. */
    fun emailChange(user: UUID): String =
        acting {
            identity.requestEmailChange(user, EMAIL, Actor.User(user))
            checkNotNull(identity.issueEmailChange(user, Actor.System))
        }

    /** Runs [first], and [second] beside it before it commits, and comes back with how the second ended. */
    fun <T> interleaved(
        first: () -> Unit,
        second: () -> T,
    ): Result<T> =
        acting {
            transaction.execute {
                first()
                sql.startWaiting { acting { second() } }
            }
        }.outcome()

    fun awaiting() = found(PeopleFilter(activationLink = ActivationLinkState.MISSING))

    fun holding() = found(PeopleFilter(activationLink = ActivationLinkState.LIVE))

    private fun found(filter: PeopleFilter): Set<UUID> =
        acting { identity.people(filter, 10) }.map { it.user.id }.toSet().also {
            acting { identity.countPeople(filter) } shouldBe it.size
        }
}

class AccessLinkServiceTest :
    FunSpec({
        context("an activation link") {
            test("lets the user in, with the admin in the journal") {
                Links().run {
                    val user = acting { identity.invite(null, UserRole.USER, ADMIN, name = "Ada Lovelace", username = "00123") }
                    audit.changes.clear()
                    val before = clock.instant()

                    val link = acting { activation(user) }

                    link.run { listOf(userId, username, name) } shouldBe listOf(user, "00123", "Ada Lovelace")
                    link.expiresAt shouldBeIn before.plus(Duration.ofHours(72))..clock.instant().plus(Duration.ofHours(72))
                    link.toString() shouldNotContain link.token
                    audit.changes.single() shouldBe AuditRecord(ADMIN, "user.invitation_issued", AuditTarget.user(user), IP)
                    acting { identity.invitationOwner(link.token) } shouldBe user
                    acting { identity.acceptInvitation(link.token, Actor.Anonymous) }
                    acting { identity.user(user) }.shouldNotBeNull().status shouldBe UserStatus.ACTIVE
                }
            }

            test("voids the one before, and ends after 72 hours") {
                Links().run {
                    val user = invited()
                    val old = acting { activation(user) }
                    val new = acting { activation(user) }

                    acting { identity.invitationOwner(old.token) }.shouldBeNull()
                    acting { service.liveUntil(user) }.shouldNotBeNull()
                    clock.offset = Duration.ofHours(72)
                    acting { identity.invitationOwner(new.token) }.shouldBeNull()
                    acting { service.liveUntil(user) }.shouldBeNull()
                }
            }

            test("outlives a mail event that comes late") {
                Links().run {
                    val user = invited()
                    val link = acting { activation(user) }

                    acting { identity.issueInvitation(user, Actor.System) }.shouldBeNull()

                    acting { identity.invitationOwner(link.token) } shouldBe user
                }
            }

            test("comes for all who are asked for, or for none") {
                Links().run {
                    val waiting = listOf(invited("ada"), invited("bob"))
                    val mailed = acting { identity.invite(EMAIL, UserRole.USER, ADMIN) }
                    val done = active("carol")

                    listOf(mailed, done).forEach {
                        shouldThrow<NoLinkForUser> { acting { service.issueActivations(waiting.toSet() + it, ADMIN) } }
                    }
                    shouldThrow<UserNotFound> { acting { service.issueActivations(waiting.toSet() + UUID.randomUUID(), ADMIN) } }

                    awaiting() shouldBe waiting.toSet()
                    holding().shouldBeEmpty()
                    acting { service.issueActivations(waiting.toSet(), ADMIN) }.map { it.username } shouldContainExactlyInAnyOrder
                        listOf("ada", "bob")
                    awaiting().shouldBeEmpty()
                    holding() shouldBe waiting.toSet()
                    clock.offset = Duration.ofHours(73)
                    awaiting() shouldBe waiting.toSet()
                    holding().shouldBeEmpty()
                }
            }

            test("and an acceptance at the same moment leave no second link that works") {
                Links().run {
                    val (ada, bob) = invited("ada") to invited("bob")
                    val (first, second) = listOf(ada, bob).map { acting { activation(it) }.token }

                    interleaved({ identity.acceptInvitation(first, Actor.Anonymous) }) { activation(ada) }
                        .exceptionOrNull()
                        .shouldBeInstanceOf<NoLinkForUser>()
                    lateinit var link: AccessLink
                    interleaved({ link = activation(bob) }) { identity.acceptInvitation(second, Actor.Anonymous) }
                        .exceptionOrNull()
                        .shouldBeInstanceOf<InvitationNotValid>()

                    acting { identity.user(ada) }.shouldNotBeNull().status shouldBe UserStatus.ACTIVE
                    acting { identity.invitationOwner(link.token) } shouldBe bob
                }
            }

            test("is not for a user of another tenant") {
                Links().run {
                    val user = invited()
                    val other = tenant()

                    shouldThrow<UserNotFound> { acting(other) { activation(user) } }
                    acting(other) { service.liveUntil(user) }.shouldBeNull()
                }
            }
        }

        context("a reset link") {
            test("replaces the password of an active user for a day") {
                Links().run {
                    val user = active()
                    audit.changes.clear()
                    val before = clock.instant()

                    val link = acting { service.issueReset(user, ADMIN, IP) }

                    val inADay = before.plus(Duration.ofHours(24))..clock.instant().plus(Duration.ofHours(24))
                    link.expiresAt shouldBeIn inADay
                    acting { service.liveUntil(user) }.shouldNotBeNull() shouldBeIn inADay
                    audit.changes.single() shouldBe AuditRecord(ADMIN, "user.password_reset_issued", AuditTarget.user(user), IP)
                    acting { identity.issuePasswordReset(user, Actor.System) }.shouldBeNull()
                    acting { identity.completePasswordReset(link.token) } shouldBe user
                    acting { identity.passwordResetOwner(link.token) }.shouldBeNull()
                }
            }

            test("is not for one who waits, is blocked or has an email") {
                Links().run {
                    val waiting = invited("ada")
                    val blocked =
                        active("bob").also {
                            acting { service.issueReset(it, ADMIN) }
                            acting { identity.block(it, ADMIN) }
                        }
                    val mailed =
                        acting {
                            val id = identity.invite(EMAIL, UserRole.USER, ADMIN, username = "carol")
                            val invitation = identity.issueInvitation(id, ADMIN).shouldNotBeNull()
                            service.liveUntil(id).shouldBeNull()
                            identity.acceptInvitation(invitation, Actor.Anonymous)
                            identity.issuePasswordReset(id, Actor.System).shouldNotBeNull()
                            id
                        }

                    listOf(waiting, blocked, mailed).forEach { shouldThrow<NoLinkForUser> { acting { service.issueReset(it, ADMIN) } } }
                    acting { service.liveUntil(blocked) }.shouldBeNull()
                    acting { service.liveUntil(mailed) }.shouldBeNull()
                }
            }

            test("ends once the user has an email, where the mails go from then on") {
                Links().run {
                    val user = active()
                    val link = acting { service.issueReset(user, ADMIN) }

                    val change = emailChange(user)
                    acting { identity.confirmEmailChange(change) }

                    acting { identity.passwordResetOwner(link.token) }.shouldBeNull()
                    acting { identity.previousEmailOf(user) }.shouldBeNull()
                    acting { identity.issuePasswordReset(user, Actor.System) }.shouldNotBeNull()
                    shouldThrow<NoLinkForUser> { acting { service.issueReset(user, ADMIN) } }
                }
            }

            test("ends with a block, and does not come back with the user") {
                Links().run {
                    val user = active()
                    val link = acting { service.issueReset(user, ADMIN) }

                    acting { identity.block(user, ADMIN) }
                    acting { identity.unblock(user, ADMIN) }

                    acting { identity.passwordResetOwner(link.token) }.shouldBeNull()
                    acting { service.liveUntil(user) }.shouldBeNull()
                }
            }

            test("does not outlive a confirmed email, a block or an erasure at the same moment, whichever comes first") {
                fun Links.confirmed(user: UUID): () -> Unit = emailChange(user).let { token -> { identity.confirmEmailChange(token) } }

                mapOf<String, Links.(UUID) -> () -> Unit>(
                    "a confirmed email" to { confirmed(it) },
                    "a block" to { user -> { identity.block(user, ADMIN) } },
                    "an erasure" to { user -> { identity.eraseUser(user, ADMIN) } },
                ).forEach { (kind, endingOf) ->
                    withClue("$kind while the link is issued") {
                        Links().run {
                            val user = active()
                            val ending = endingOf(user)
                            lateinit var link: AccessLink

                            interleaved({ link = service.issueReset(user, ADMIN) }, ending).getOrThrow()

                            if (kind == "a block") acting { identity.unblock(user, ADMIN) }
                            acting { identity.passwordResetOwner(link.token) }.shouldBeNull()
                        }
                    }
                    withClue("a link while $kind") {
                        Links().run {
                            val user = active()

                            val refused = interleaved(endingOf(user)) { service.issueReset(user, ADMIN) }.exceptionOrNull()

                            if (kind == "an erasure") {
                                refused.shouldBeInstanceOf<UserNotFound>()
                            } else {
                                refused.shouldBeInstanceOf<NoLinkForUser>()
                            }
                        }
                    }
                }
            }
        }
    })

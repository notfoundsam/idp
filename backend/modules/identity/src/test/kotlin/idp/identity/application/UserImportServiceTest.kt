package idp.identity.application

import idp.identity.domain.ForbiddenImportChange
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
import idp.sharedkernel.testing.MovableClock
import idp.sharedkernel.testing.TestDatabase
import idp.sharedkernel.testing.TestOpenBao
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Duration
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

private const val ADA = "ada@acme.test"
private const val BOB = "bob@acme.test"
private const val CAROL = "carol@acme.test"
private const val HEADER = "email,name,groups\n"
private val ADMIN = Actor.User(UUID.randomUUID())

private class ImportRecords : AuditLog {
    val changes = CopyOnWriteArrayList<AuditRecord>()

    override fun recordChange(record: AuditRecord) {
        changes += record
    }

    override fun recordDenial(record: AuditRecord) = error("an import denies nothing")
}

private class Imports(
    batchSize: Int = 2,
) {
    private val database = TestDatabase.migrated()
    private val sql = JdbcTemplate(database.owner())
    private val kms = OpenBaoKeyManagementService(TestOpenBao.address, TestOpenBao.TOKEN)
    private val runtime = database.role("app_runtime")
    private val transaction = TenantTransaction(runtime)
    private val keys = KeyHierarchy(kms, transaction, PlatformTransaction(runtime), Duration.ofMinutes(1))
    private val outbox = OutboxPublisher()
    private val records = ImportRecords()
    val clock = MovableClock()
    val identity = IdentityService(transaction, keys, records, outbox, clock)
    val directory = DirectoryService(transaction, keys, records, outbox, identity, clock)
    val groups = GroupService(transaction, records, clock)
    val service = UserImportService(transaction, keys, records, outbox, identity, groups, clock, batchSize)

    fun tenant(maxUsers: Long? = null): TenantContext {
        val id = database.tenantSchema()
        sql.update("INSERT INTO platform.tenants (id, name, status) VALUES (?, 'tenant', 'ACTIVE')", id)
        val limits = maxUsers?.let { mapOf(Limit.MAX_USERS to it) }.orEmpty()
        val context = TenantContext(id, kms.createKey("tenant-${UUID.randomUUID()}"), Entitlements(Plan.HUB, overrides = limits))
        TenantContext.with(context) { keys.createTenantKey() }
        return context
    }

    fun <T> TenantContext.acting(block: () -> T): T = TenantContext.with(this, block)

    /** The step `worker` would take at the last event of the import, which it answers. */
    fun TenantContext.step(id: UUID): Long {
        val version = version(id)
        acting {
            when (latest().status) {
                UserImportStatus.CHECKING -> service.check(id, version)
                else -> service.applyNext(id, version)
            }
        }
        return version
    }

    fun TenantContext.uploaded(content: String): UUID = acting { service.upload(content.toByteArray(), ADMIN) }

    fun TenantContext.ready(content: String): UUID = uploaded(content).also { step(it) }

    fun TenantContext.started(content: String): UUID = ready(content).also { acting { service.start(it, ADMIN) } }

    fun TenantContext.applied(content: String): UserImportReport {
        val id = started(content)
        while (latest().status == UserImportStatus.APPLYING) step(id)
        latest().status shouldBe UserImportStatus.DONE
        return report()
    }

    fun TenantContext.latest(): UserImportView = acting { service.latest() }.shouldNotBeNull()

    fun TenantContext.report(): UserImportReport = latest().report.shouldNotBeNull()

    fun TenantContext.version(id: UUID): Long = sql.queryForObject("SELECT version FROM ${table()} WHERE id = ?", Long::class.java, id)!!

    fun TenantContext.holdsFile(id: UUID): Boolean =
        sql.queryForObject("SELECT content_ciphertext IS NOT NULL FROM ${table()} WHERE id = ?", Boolean::class.java, id)!!

    fun TenantContext.users(): Int = sql.queryForObject("SELECT count(*) FROM \"${TenantSchema(tenantId).name}\".users", Int::class.java)!!

    fun TenantContext.events(type: String): Int =
        sql.queryForObject("SELECT count(*) FROM platform.outbox WHERE tenant_id = ? AND event_type = ?", Int::class.java, tenantId, type)!!

    fun TenantContext.user(email: String): UserView = acting { identity.findByLogin(email) }.shouldNotBeNull()

    fun TenantContext.nameOf(email: String): String? = acting { identity.profile(user(email).id)?.name }

    fun TenantContext.groupsOf(email: String): Collection<String> = acting { groups.groupsOf(user(email).id) }.values

    fun TenantContext.active(email: String): UUID =
        acting {
            identity.invite(email, UserRole.USER, ADMIN).also {
                identity.acceptInvitation(checkNotNull(identity.issueInvitation(it, ADMIN)), Actor.Anonymous)
            }
        }

    fun TenantContext.cleanUp() =
        acting { transaction.execute { dsl -> service.cleanup.delete(dsl, clock.instant().atOffset(ZoneOffset.UTC)) } }

    fun recorded(action: String): AuditRecord = records.changes.single { it.action == action }

    fun actions(): List<String> = records.changes.map { it.action }

    fun forget() = records.changes.clear()

    private fun TenantContext.table() = "\"${TenantSchema(tenantId).name}\".user_imports"
}

private fun UserImportReport.counts() = listOf(newUsers, knownUsers, refused)

private fun UserImportReport.problems() = issues.map { Triple(it.row, it.problem, it.group) }

class UserImportServiceTest :
    FunSpec({
        test("the check tells what the file would do and touches nobody") {
            Imports().run {
                val tenant = tenant()
                tenant.active(ADA)
                tenant.acting { directory.create(BOB, DirectoryChange(name = "Bob"), ADMIN) }
                tenant.acting { groups.createManaged("Staff", null, emptySet(), ADMIN) }
                tenant.acting { groups.create("Sales", null, ADMIN) }
                forget()

                val id = tenant.uploaded("$HEADER$ADA,Ada,sales;STAFF;New\n$BOB,Bob,\n$CAROL,Carol,new;Other\nnobody,,\n")
                tenant.latest().run { listOf(this.id, status, report) } shouldBe listOf(id, UserImportStatus.CHECKING, null)
                tenant.step(id)

                tenant.latest().status shouldBe UserImportStatus.READY
                tenant.report().run {
                    counts() shouldBe listOf(1, 1, 2)
                    listOf(rows, done, overLimit, newGroups, groupNames) shouldBe listOf(4, 0, 0, 2, listOf("New", "Other"))
                    problems() shouldBe
                        listOf(
                            Triple(2, ImportProblem.MANAGED_GROUP, "STAFF"),
                            Triple(3, ImportProblem.MANAGED_USER, null),
                            Triple(5, ImportProblem.EMAIL, null),
                        )
                }
                tenant.users() shouldBe 2
                tenant.nameOf(ADA).shouldBeNull()
                actions() shouldBe listOf("user_import.uploaded")
            }
        }

        test("a started import invites, names and groups the users in batches, and gives up the file at the end") {
            Imports().run {
                val tenant = tenant()
                val ada = tenant.active(ADA)
                tenant.acting { groups.create("Sales", null, ADMIN) }
                val id = tenant.started("$HEADER$ADA,Ada Lovelace,sales\n$BOB,Bob,Sales;New\n$CAROL,,NEW\n")
                forget()

                tenant.step(id)
                tenant.latest().status shouldBe UserImportStatus.APPLYING
                tenant.report().run { done to counts() } shouldBe (2 to listOf(1, 1, 0))
                tenant.holdsFile(id) shouldBe true
                tenant.step(id)

                tenant.latest().status shouldBe UserImportStatus.DONE
                tenant.report().run { done to counts() } shouldBe (3 to listOf(2, 1, 0))
                tenant.holdsFile(id) shouldBe false
                tenant.user(ADA).run { this.id to status } shouldBe (ada to UserStatus.ACTIVE)
                tenant.nameOf(ADA) shouldBe "Ada Lovelace"
                tenant.user(BOB).run { status to role } shouldBe (UserStatus.INVITED to UserRole.USER)
                tenant.groupsOf(ADA) shouldBe listOf("Sales")
                tenant.groupsOf(BOB) shouldContainExactlyInAnyOrder listOf("Sales", "New")
                tenant.groupsOf(CAROL) shouldBe listOf("New")
                tenant.nameOf(CAROL).shouldBeNull()
                recorded("user.profile_updated").actor shouldBe ADMIN
                recorded("group.created").actor shouldBe ADMIN
                recorded("user_import.finished").run { actor to details } shouldBe
                    (ADMIN to mapOf("rows" to "3", "done" to "3", "created" to "2", "known" to "1", "refused" to "0"))
            }
        }

        test("the same file again writes nothing, and nobody loses a name, a group or a block by one that leaves them out") {
            Imports(batchSize = 10).run {
                val tenant = tenant()
                val file = "$HEADER$ADA,Ada,Sales\n$BOB,Bob,\n"
                tenant.applied(file).counts() shouldBe listOf(2, 0, 0)
                val invited = tenant.events(IdentityEvents.INVITED)
                forget()

                tenant.applied(file).counts() shouldBe listOf(0, 2, 0)

                tenant.events(IdentityEvents.INVITED) shouldBe invited
                actions() shouldBe listOf("user_import.uploaded", "user_import.started", "user_import.finished")

                val blocked = tenant.active(CAROL).also { tenant.acting { identity.block(it, ADMIN) } }
                tenant.applied("email\n$ADA\n$CAROL\n")
                tenant.nameOf(ADA) shouldBe "Ada"
                tenant.groupsOf(ADA) shouldBe listOf("Sales")
                tenant.acting { identity.user(blocked) }?.status shouldBe UserStatus.BLOCKED
            }
        }

        test("a user without an email is no user of the file") {
            Imports().run {
                val tenant = tenant()
                val user = tenant.acting { identity.invite(null, UserRole.USER, ADMIN, name = "Ada", username = "ada") }

                tenant.applied(HEADER + "$ADA,Ada Lovelace,\n").newUsers shouldBe 1

                tenant.user(ADA).id shouldNotBe user
                tenant.acting { identity.profile(user) }?.name shouldBe "Ada"
            }
        }

        test("a user whose invitation ran out gets another one") {
            Imports().run {
                val tenant = tenant()
                tenant.applied("email\n$ADA\n")
                clock.offset = Duration.ofDays(4)

                tenant.applied("email\n$ADA\n")

                tenant.events(IdentityEvents.INVITED) shouldBe 2
            }
        }

        test("what the directory manages is left alone and reported, also when it took it over after the check") {
            Imports(batchSize = 10).run {
                val tenant = tenant()
                val id = tenant.ready("$HEADER$ADA,Mine,\n$BOB,Bob,Staff;Sales\n")
                tenant.report().issueCount shouldBe 0
                tenant.acting { directory.create(ADA, DirectoryChange(name = "Theirs"), ADMIN) }
                tenant.acting { groups.createManaged("Staff", null, emptySet(), ADMIN) }
                tenant.acting { service.start(id, ADMIN) }
                tenant.step(id)

                tenant.report().counts() shouldBe listOf(1, 0, 1)
                tenant.report().problems() shouldBe
                    listOf(Triple(2, ImportProblem.MANAGED_USER, null), Triple(3, ImportProblem.MANAGED_GROUP, "Staff"))
                tenant.nameOf(ADA) shouldBe "Theirs"
                tenant.groupsOf(BOB) shouldBe listOf("Sales")
            }
        }

        test("the user limit leaves out who does not fit, and still updates who is there") {
            Imports().run {
                val tenant = tenant(maxUsers = 2)
                tenant.active(CAROL)
                val file = "$HEADER$ADA,Ada,\n$BOB,Bob,Sales\n$CAROL,Carol,\ndave@acme.test,Dave,\n"
                tenant.ready(file).also { id ->
                    tenant.report().run { newUsers to overLimit } shouldBe (3 to 2)
                    tenant.acting { service.cancel(id, ADMIN) }
                }

                tenant.applied(file).run {
                    counts() shouldBe listOf(1, 1, 2)
                    problems() shouldBe listOf(Triple(3, ImportProblem.USER_LIMIT, null), Triple(5, ImportProblem.USER_LIMIT, null))
                }
                tenant.users() shouldBe 2
                tenant.nameOf(CAROL) shouldBe "Carol"
                tenant.acting { groups.groups() }.shouldBeEmpty()
            }
        }

        test("an event that comes twice or too late does nothing") {
            Imports().run {
                val tenant = tenant()
                val id = tenant.uploaded("email\n$ADA\n$BOB\n$CAROL\n")
                val checked = tenant.step(id)
                tenant.acting { service.check(id, checked) }
                tenant.acting { service.start(id, ADMIN) }
                val first = tenant.step(id)

                tenant.acting { service.applyNext(id, first) }
                tenant.acting { service.stop(id, first) }
                tenant.acting { service.check(UUID.randomUUID(), 0) }

                tenant.latest().status shouldBe UserImportStatus.APPLYING
                tenant.report().done shouldBe 2
                tenant.users() shouldBe 2
            }
        }

        test("a cancelled import keeps what it did, does no more, and lets the next one in") {
            Imports().run {
                val tenant = tenant()
                val id = tenant.started("email\n$ADA\n$BOB\n$CAROL\n")
                tenant.step(id)
                val next = tenant.version(id)

                shouldThrow<UserImportRunning> { tenant.uploaded("email\n$ADA\n") }
                tenant.acting { service.cancel(id, ADMIN) }
                tenant.acting { service.applyNext(id, next) }

                tenant.latest().run { status to reason } shouldBe (UserImportStatus.CANCELLED to null)
                tenant.holdsFile(id) shouldBe false
                tenant.users() shouldBe 2
                recorded("user_import.cancelled").details["done"] shouldBe "2"
                shouldThrow<ForbiddenImportChange> { tenant.acting { service.cancel(id, ADMIN) } }
                shouldThrow<ForbiddenImportChange> { tenant.acting { service.start(id, ADMIN) } }
                shouldThrow<UserImportNotFound> { tenant.acting { service.start(UUID.randomUUID(), ADMIN) } }
                tenant.applied("email\n$CAROL\n").counts() shouldBe listOf(1, 0, 0)
            }
        }

        test("a tenant that may import no more is stopped by the system") {
            Imports().run {
                val tenant = tenant()
                val id = tenant.started("email\n$ADA\n")

                tenant.acting { service.stop(id, tenant.version(id)) }

                tenant.latest().run { status to reason } shouldBe (UserImportStatus.CANCELLED to UserImportReason.UNAVAILABLE)
                recorded("user_import.stopped").actor shouldBe Actor.System
                tenant.users() shouldBe 0
            }
        }

        test("a file nobody can read is refused with its reason, and one of a wrong size is not taken") {
            Imports().run {
                val tenant = tenant()
                val id = tenant.ready("mail\n$ADA\n")

                tenant.latest().run { listOf(status, reason, report) } shouldBe
                    listOf(UserImportStatus.REFUSED, UserImportReason.HEADER, null)
                tenant.holdsFile(id) shouldBe false
                shouldThrow<UserImportTooLarge> { tenant.uploaded("") }
                shouldThrow<UserImportTooLarge> { tenant.uploaded("a".repeat(2 * 1024 * 1024 + 1)) }
            }
        }

        test("an import nobody confirms gives up its file after a day, and its row a month later") {
            Imports().run {
                val tenant = tenant()
                tenant.acting { service.latest() }.shouldBeNull()
                val id = tenant.ready("email\n$ADA\n")
                clock.offset = Duration.ofHours(23)
                tenant.cleanUp()
                tenant.latest().status shouldBe UserImportStatus.READY

                clock.offset = Duration.ofHours(25)
                tenant.cleanUp()
                tenant.latest().run { status to reason } shouldBe (UserImportStatus.CANCELLED to UserImportReason.EXPIRED)
                tenant.holdsFile(id) shouldBe false

                clock.offset = Duration.ofDays(32)
                tenant.cleanUp()
                tenant.acting { service.latest() }.shouldBeNull()
            }
        }

        test("an erasure repeated after a restore ends an open import, which would bring the user back") {
            Imports().run {
                val tenant = tenant()
                val ada = tenant.active(ADA)
                val id = tenant.started("email\n$ADA\n$BOB\n")
                val due = tenant.version(id)

                tenant.acting { identity.eraseAgain(ada) } shouldBe true
                tenant.acting { service.applyNext(id, due) }

                tenant.latest().run { status to reason } shouldBe (UserImportStatus.CANCELLED to UserImportReason.EXPIRED)
                tenant.holdsFile(id) shouldBe false
                tenant.users() shouldBe 0
            }
        }

        test("the report names the first thousand issues and counts all of them") {
            Imports(batchSize = 1_000).run {
                val tenant = tenant()
                val file = "email\n" + "nobody\n".repeat(1_500)

                tenant.applied(file).run { Triple(issues.size, issueCount, refused) } shouldBe Triple(1_000, 1_500, 1_500)
            }
        }
    })

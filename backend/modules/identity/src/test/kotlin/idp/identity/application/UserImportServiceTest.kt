package idp.identity.application

import idp.identity.domain.ForbiddenImportChange
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.crypto.adapter.OpenBaoKeyManagementService
import idp.sharedkernel.migration.TenantSchema
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.persistence.VersionConflictException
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
import idp.sharedkernel.testing.outcome
import idp.sharedkernel.testing.startWaiting
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Duration
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

private const val ADA = "ada@acme.test"
private const val BOB = "bob@acme.test"
private const val CAROL = "carol@acme.test"
private const val HEADER = "email,name,groups\n"
private const val LOGINS = "email,username,name\n"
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

    fun TenantContext.user(login: String): UserView = acting { identity.findByLogin(login) }.shouldNotBeNull()

    fun TenantContext.nameOf(login: String): String? = acting { identity.profile(user(login).id)?.name }

    fun TenantContext.loginsOf(login: String): List<String?>? =
        acting { identity.findByLogin(login)?.let { identity.loginsOf(it.id) } }?.run { listOf(email, username) }

    fun TenantContext.invited(
        email: String?,
        username: String?,
        name: String? = null,
    ): UUID = acting { identity.invite(email, UserRole.USER, ADMIN, name = name, username = username) }

    fun TenantContext.awaitingLink(): Int = acting { identity.countPeople(PeopleFilter(activationLink = ActivationLinkState.MISSING)) }

    /** Takes the next step of [id] while [change] of an admin is not committed yet, and tells how the step ended. */
    fun TenantContext.stepMeeting(
        id: UUID,
        change: () -> Unit,
    ): Result<Unit> =
        acting {
            transaction.execute {
                change()
                sql.startWaiting<Unit> { step(id) }
            }
        }.outcome()

    fun TenantContext.groupsOf(login: String): Collection<String> = acting { groups.groupsOf(user(login).id) }.values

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

        test("a file without usernames neither finds nor changes a user without an email") {
            Imports().run {
                val tenant = tenant()
                val user = tenant.invited(null, "ada", "Ada")

                tenant.applied(HEADER + "$ADA,Ada Lovelace,\n").run { newUsers to newWithoutEmail } shouldBe (1 to 0)

                tenant.user(ADA).id shouldNotBe user
                tenant.acting { identity.profile(user) }?.name shouldBe "Ada"
            }
        }

        test("somebody new comes in with a username, invited without a mail, or with both logins and the mail") {
            Imports().run {
                val tenant = tenant()
                tenant.ready("email,username,name,groups\n,00123,Ada,Sales\n$BOB,bob,,Sales\n$CAROL,,,\n").also { id ->
                    tenant.report().run { newUsers to newWithoutEmail } shouldBe (3 to 1)
                    tenant.acting { service.start(id, ADMIN) }
                    repeat(2) { tenant.step(id) }
                }

                tenant.report().run { counts() to newWithoutEmail } shouldBe (listOf(3, 0, 0) to 1)
                tenant.loginsOf("00123") shouldBe listOf(null, "00123")
                tenant.loginsOf(BOB) shouldBe listOf(BOB, "bob")
                tenant.user("00123").run { status to role } shouldBe (UserStatus.INVITED to UserRole.USER)
                tenant.nameOf("00123") shouldBe "Ada"
                tenant.groupsOf("00123") shouldBe listOf("Sales")
                tenant.events(IdentityEvents.INVITED) shouldBe 2
                tenant.awaitingLink() shouldBe 1
            }
        }

        test("a row finds its user by either login and gives a username to whoever has none, also to an admin") {
            Imports(batchSize = 10).run {
                val tenant = tenant()
                val ada = tenant.acting { identity.invite(ADA, UserRole.TENANT_ADMIN, ADMIN) }
                val bob = tenant.invited(BOB, "Bob")
                val carol = tenant.invited(null, "carol")
                forget()

                val file = "$LOGINS$ADA,00123,Ada\n,BOB,Bobby\n,carol,Carol\n"
                tenant.applied(file).counts() shouldBe listOf(0, 3, 0)

                listOf("00123", BOB, "carol").map { tenant.user(it).id } shouldBe listOf(ada, bob, carol)
                listOf(ADA, BOB, "carol").map { tenant.loginsOf(it) } shouldBe
                    listOf(listOf(ADA, "00123"), listOf(BOB, "Bob"), listOf(null, "carol"))
                listOf(ADA, BOB, "carol").map { tenant.nameOf(it) } shouldBe listOf("Ada", "Bobby", "Carol")
                recorded("user.username_changed").run { actor to target?.id } shouldBe (ADMIN to ada)

                forget()
                tenant.applied(file).counts() shouldBe listOf(0, 3, 0)
                actions() shouldBe listOf("user_import.uploaded", "user_import.started", "user_import.finished")
            }
        }

        test("logins that do not fit together change nobody and hand no account to a mailbox, and the rows around them count") {
            Imports(batchSize = 10).run {
                val tenant = tenant()
                tenant.invited(ADA, "ada")
                tenant.invited(BOB, null)
                tenant.invited(null, "00123")
                tenant.invited("dave@acme.test", "dave")
                forget()
                val file =
                    LOGINS +
                        "$BOB,ada,Two users\n" +
                        "$ADA,lovelace,Another username\n" +
                        "other@acme.test,dave,Another email\n" +
                        "thief@acme.test,00123,An email for a user without one\n" +
                        "$CAROL,carol,Carol\n"
                val conflicts = (2..5).map { Triple(it, ImportProblem.LOGIN_CONFLICT, null) }

                tenant.ready(file).also { id ->
                    tenant.report().run { counts() to problems() } shouldBe (listOf(1, 0, 4) to conflicts)
                    tenant.acting { service.start(id, ADMIN) }
                    tenant.step(id)
                }

                tenant.report().run { counts() to problems() } shouldBe (listOf(1, 0, 4) to conflicts)
                listOf("ada", BOB, "00123", "dave").map { tenant.loginsOf(it) } shouldBe
                    listOf(listOf(ADA, "ada"), listOf(BOB, null), listOf(null, "00123"), listOf("dave@acme.test", "dave"))
                listOf("ada", BOB, "00123", "dave").map { tenant.nameOf(it) } shouldBe listOf(null, null, null, null)
                listOf("lovelace", "other@acme.test", "thief@acme.test").map { tenant.loginsOf(it) } shouldBe listOf(null, null, null)
                tenant.nameOf("carol") shouldBe "Carol"
                actions() shouldNotContain "user.username_changed"
            }
        }

        test("a conflict that came after the check is found by the batch, which goes on with the other rows") {
            Imports(batchSize = 10).run {
                val tenant = tenant()
                val ada = tenant.invited(ADA, null)
                val bob = tenant.invited(BOB, null)
                val id = tenant.ready("$LOGINS$ADA,001,Ada\n$BOB,002,Bob\n$CAROL,003,Carol\nerin@acme.test,004,Erin\n")
                tenant.report().run { counts() to issueCount } shouldBe (listOf(2, 2, 0) to 0)
                tenant.acting { identity.changeUsername(ada, "ada", ADMIN) }
                tenant.invited(null, "002")
                tenant.invited(null, "003")
                tenant.acting { service.start(id, ADMIN) }
                tenant.step(id)

                tenant.report().run { counts() to problems() } shouldBe
                    (listOf(1, 0, 3) to (2..4).map { Triple(it, ImportProblem.LOGIN_CONFLICT, null) })
                tenant.loginsOf(ADA) shouldBe listOf(ADA, "ada")
                tenant.acting { identity.loginsOf(bob) }?.username.shouldBeNull()
                tenant.loginsOf("003") shouldBe listOf(null, "003")
                tenant.loginsOf("004") shouldBe listOf("erin@acme.test", "004")
            }
        }

        test("a username an admin gives away while a batch runs takes no row of the batch back") {
            Imports(batchSize = 10).run {
                val tenant = tenant()
                val id = tenant.started("$LOGINS$ADA,,Ada\n,00123,Grace\n$BOB,,Bob\n")

                tenant.stepMeeting(id) { identity.invite(null, UserRole.USER, ADMIN, username = "00123") }.getOrThrow()

                tenant.latest().status shouldBe UserImportStatus.DONE
                tenant.report().run { counts() to issueCount } shouldBe (listOf(2, 1, 0) to 0)
                tenant.users() shouldBe 3
                listOf(ADA, "00123", BOB).map { tenant.nameOf(it) } shouldBe listOf("Ada", "Grace", "Bob")
            }
        }

        test("a username an admin gives to a user whom the batch has read stays, and the batch comes again") {
            Imports(batchSize = 10).run {
                val tenant = tenant()
                val ada = tenant.active(ADA)
                val id = tenant.started("$LOGINS$CAROL,,Carol\n$ADA,001,\n$BOB,,Bob\n")

                tenant
                    .stepMeeting(id) { identity.changeUsername(ada, "ada", ADMIN) }
                    .exceptionOrNull()
                    .shouldBeInstanceOf<VersionConflictException>()

                tenant.users() shouldBe 1
                tenant.report().done shouldBe 0
                tenant.step(id)
                tenant.report().run { counts() to problems() } shouldBe
                    (listOf(2, 0, 1) to listOf(Triple(3, ImportProblem.LOGIN_CONFLICT, null)))
                tenant.loginsOf(ADA) shouldBe listOf(ADA, "ada")
                listOf(CAROL, BOB).map { tenant.nameOf(it) } shouldBe listOf("Carol", "Bob")
            }
        }

        listOf(10, 1).forEach { batchSize ->
            test("a row about somebody whom a row above was refused for is left out too, in batches of $batchSize") {
                Imports(batchSize).run {
                    val tenant = tenant()
                    tenant.invited(ADA, "ada")
                    val file = "$LOGINS$ADA,lovelace,\n,ada,Ada\n$BOB,,Bob\n"
                    val refused = listOf(Triple(2, ImportProblem.LOGIN_CONFLICT, null), Triple(3, ImportProblem.REPEATED, null))

                    tenant.ready(file).also { id ->
                        tenant.report().run { counts() to problems() } shouldBe (listOf(1, 0, 2) to refused)
                        tenant.acting { service.cancel(id, ADMIN) }
                    }
                    tenant.applied(file).run { counts() to problems() } shouldBe (listOf(1, 0, 2) to refused)

                    tenant.loginsOf(ADA) shouldBe listOf(ADA, "ada")
                    listOf(ADA, BOB).map { tenant.nameOf(it) } shouldBe listOf(null, "Bob")
                }
            }
        }

        test("one person in two rows counts once, by whatever login and in whatever batch") {
            Imports(batchSize = 2).run {
                val tenant = tenant()
                tenant.invited(ADA, "ada")
                tenant.invited(BOB, "bob")
                val file = "$LOGINS$ADA,,First\n,ada,Second\n,bob,Third\n$CAROL,carol,Carol\n$BOB,,Fourth\n,CAROL,Fifth\n"
                val repeated = listOf(3, 6, 7).map { Triple(it, ImportProblem.REPEATED, null) }

                tenant.ready(file).also { id ->
                    tenant.report().run { counts() to problems() } shouldBe (listOf(1, 2, 3) to repeated)
                    tenant.acting { service.cancel(id, ADMIN) }
                }
                tenant.applied(file).run { counts() to problems() } shouldBe (listOf(1, 2, 3) to repeated)

                listOf(ADA, BOB, CAROL).map { tenant.nameOf(it) } shouldBe listOf("First", "Third", "Carol")
            }
        }

        test("a user of the directory gets no username from a file, and a blocked one keeps the block") {
            Imports(batchSize = 10).run {
                val tenant = tenant()
                val id = tenant.ready("$LOGINS$ADA,001,Mine\n$BOB,002,Bob\n")
                tenant.report().issueCount shouldBe 0
                tenant.acting { directory.create(ADA, DirectoryChange(name = "Theirs"), ADMIN) }
                val bob = tenant.active(BOB).also { tenant.acting { identity.block(it, ADMIN) } }
                tenant.acting { service.start(id, ADMIN) }
                tenant.step(id)

                tenant.report().run { counts() to problems() } shouldBe
                    (listOf(0, 1, 1) to listOf(Triple(2, ImportProblem.MANAGED_USER, null)))
                tenant.loginsOf(ADA) shouldBe listOf(ADA, null)
                tenant.nameOf(ADA) shouldBe "Theirs"
                tenant.user("002").run { this.id to status } shouldBe (bob to UserStatus.BLOCKED)
            }
        }

        test("the user limit counts who has only a username, and the report who of those that fit has no email") {
            Imports().run {
                val tenant = tenant(maxUsers = 2)
                val file = "$LOGINS$ADA,,\n,001,\n,002,\n$BOB,003,\n"
                val beyond = listOf(4, 5).map { Triple(it, ImportProblem.USER_LIMIT, null) }

                tenant.ready(file).also { id ->
                    tenant.report().run { listOf(newUsers, overLimit, newWithoutEmail) } shouldBe listOf(4, 2, 1)
                    tenant.acting { service.cancel(id, ADMIN) }
                }
                tenant.applied(file).run { Triple(counts(), newWithoutEmail, problems()) } shouldBe
                    Triple(listOf(2, 0, 2), 1, beyond)

                tenant.users() shouldBe 2
            }
        }

        test("an erased user comes back from a file as somebody new, and a freed username goes to whoever the file says") {
            Imports().run {
                val tenant = tenant()
                val former = tenant.invited(null, "00123", "Ada")
                val id = tenant.started("${LOGINS}$BOB,00123,Bob\n")
                tenant.acting { identity.eraseUser(former, ADMIN) }
                tenant.step(id)

                tenant.report().counts() shouldBe listOf(1, 0, 0)
                tenant.loginsOf("00123") shouldBe listOf(BOB, "00123")
                tenant.nameOf("00123") shouldBe "Bob"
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

        test("a user without an email whose link ran out is told of no invitation, and still waits for a link") {
            Imports().run {
                val tenant = tenant()
                tenant.applied("$LOGINS,00123,\n")
                clock.offset = Duration.ofDays(4)
                forget()

                tenant.applied("$LOGINS,00123,\n").counts() shouldBe listOf(0, 1, 0)

                tenant.events(IdentityEvents.INVITED) shouldBe 0
                actions() shouldBe listOf("user_import.uploaded", "user_import.started", "user_import.finished")
                tenant.awaitingLink() shouldBe 1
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

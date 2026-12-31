package idp.identity.application

import idp.identity.adapters.persistence.Groups
import idp.identity.adapters.persistence.IMPORT_KEPT
import idp.identity.adapters.persistence.UserImportCleanup
import idp.identity.adapters.persistence.UserImports
import idp.identity.adapters.persistence.Users
import idp.identity.domain.Group
import idp.identity.domain.ImportFile
import idp.identity.domain.ImportRefused
import idp.identity.domain.ImportRow
import idp.identity.domain.Logins
import idp.identity.domain.User
import idp.identity.domain.UserImport
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.crypto.DerivedKey
import idp.sharedkernel.crypto.FieldContext
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.domain.Conflict
import idp.sharedkernel.domain.DomainRuleViolation
import idp.sharedkernel.domain.NotFound
import idp.sharedkernel.outbox.NewEvent
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.persistence.stored
import idp.sharedkernel.scheduling.TenantCleanup
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.tenant.TenantTransaction
import org.jooq.DSLContext
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.kotlinModule
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

private const val UPLOADED = "user_import.uploaded"
private const val STARTED = "user_import.started"
private const val FINISHED = "user_import.finished"
private const val CANCELLED = "user_import.cancelled"
private const val STOPPED = "user_import.stopped"
private const val CONTENT_FIELD = "user_imports.content_ciphertext"
private const val REPORT_FIELD = "user_imports.report_ciphertext"
private const val MAX_BYTES = 2 * 1024 * 1024

/** What the report names. Everything beyond is only counted. */
private const val MAX_ISSUES = 1_000
private const val MAX_GROUP_NAMES = 100

/** Users read by their address in one query. */
private const val LOOKUP = 1_000

/** How long an import waits for its next step, whoever has to take it. */
private val STEP_TTL: Duration = Duration.ofDays(1)

object UserImportEvents {
    const val AGGREGATE = "user_import"
    const val CHECK_DUE = "user_import.check_due"
    const val BATCH_DUE = "user_import.batch_due"
}

enum class UserImportStatus {
    CHECKING,
    READY,
    APPLYING,
    DONE,
    REFUSED,
    CANCELLED,
}

/** Why a file was refused, or who but an admin ended the import. */
enum class UserImportReason {
    ENCODING,
    QUOTES,
    HEADER,
    EMPTY,
    TOO_MANY_ROWS,
    UNAVAILABLE,
    EXPIRED,
}

enum class ImportProblem {
    COLUMNS,
    EMAIL,
    NAME,
    GROUPS,
    REPEATED,
    MANAGED_USER,
    USER_LIMIT,

    /** Only this group is left out, the rest of the row counts. */
    MANAGED_GROUP,

    /** As [MANAGED_GROUP]: the tenant can have no more groups. */
    GROUP_LIMIT,
}

/** [row] as a spreadsheet counts. */
class UserImportIssue(
    val row: Int,
    val problem: ImportProblem,
    val group: String? = null,
)

/**
 * What an import would do while it waits for an admin, and what it did from its start on. [refused] rows change nothing. [overLimit],
 * [newGroups] and [groupNames] come from the check alone, and [groupNames] and [issues] hold the first ones only.
 */
data class UserImportReport(
    val rows: Int,
    val done: Int = 0,
    val newUsers: Int = 0,
    val knownUsers: Int = 0,
    val refused: Int = 0,
    val overLimit: Int = 0,
    val newGroups: Int = 0,
    val groupNames: List<String> = emptyList(),
    val issueCount: Int = 0,
    val issues: List<UserImportIssue> = emptyList(),
)

/** [report] is null until the file was checked, and for one that was refused. */
class UserImportView(
    val id: UUID,
    val status: UserImportStatus,
    val reason: UserImportReason?,
    val createdAt: Instant,
    val report: UserImportReport?,
)

class UserImportNotFound(
    id: UUID,
) : NotFound("No import $id")

class UserImportRunning : Conflict("The tenant has an import that did not end yet")

class UserImportTooLarge : DomainRuleViolation("A file of users has 1 to $MAX_BYTES bytes")

/** Releases overlap, so a report may hold a field this one does not know. */
private val json: JsonMapper =
    JsonMapper
        .builder()
        .addModule(kotlinModule())
        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .build()

/**
 * Brings users in from a file. `app` takes the file and the word of the admin, `worker` checks and applies it by the events. A batch is
 * one transaction, so a crash loses nothing and repeats nothing, and [pause] keeps the invitations within the rate of the mail service.
 */
class UserImportService(
    private val transaction: TenantTransaction,
    private val keys: KeyHierarchy,
    private val audit: AuditLog,
    private val outbox: OutboxPublisher,
    private val identity: IdentityService,
    private val groupService: GroupService,
    private val clock: Clock = Clock.systemUTC(),
    private val batchSize: Int = 100,
    private val pause: Duration = Duration.ofSeconds(10),
) {
    private val imports = UserImports()
    private val users = Users()
    private val groups = Groups()

    val cleanup: TenantCleanup = UserImportCleanup()

    fun upload(
        content: ByteArray,
        actor: Actor,
        ip: String? = null,
    ): UUID {
        if (content.isEmpty() || content.size > MAX_BYTES) throw UserImportTooLarge()
        val now = clock.stored()
        val import = UserImport(UUID.randomUUID(), now)
        transaction.execute { dsl ->
            val sealed = cipher().encrypt(content, FieldContext(CONTENT_FIELD, import.id))
            if (!imports.add(dsl, import, sealed, now.plus(STEP_TTL))) throw UserImportRunning()
            announce(dsl, import.id, import.version, UserImportEvents.CHECK_DUE)
            audit.recordChange(AuditRecord(actor, UPLOADED, AuditTarget.userImport(import.id), ip))
        }
        return import.id
    }

    fun latest(): UserImportView? =
        transaction.execute { dsl ->
            imports.latest(dsl)?.run { UserImportView(id, status, reason, createdAt, reportOf(dsl, id)) }
        }

    /** Counts again from zero: what the check found may have changed since. */
    fun start(
        id: UUID,
        admin: Actor.User,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            val import = lock(dsl, id).apply { start(admin.id) }
            val report = UserImportReport(checkNotNull(reportOf(dsl, id)).rows)
            announce(dsl, id, save(dsl, import, report), UserImportEvents.BATCH_DUE)
            audit.recordChange(AuditRecord(admin, STARTED, AuditTarget.userImport(id), ip, mapOf("rows" to report.rows.toString())))
        }
    }

    /** Ends a batch under way too: it finds the import changed and rolls back. The batches before it stay. */
    fun cancel(
        id: UUID,
        actor: Actor,
        ip: String? = null,
    ) = transaction.execute { dsl -> end(dsl, lock(dsl, id).apply { cancel() }, CANCELLED, actor, ip) }

    /** For a tenant that may not import any more. Does nothing when the import moved on from [version]. */
    fun stop(
        id: UUID,
        version: Long,
    ) {
        transaction.execute { dsl ->
            val import = imports.lock(dsl, id)?.takeIf { it.version == version && it.open } ?: return@execute
            end(dsl, import.apply { cancel(UserImportReason.UNAVAILABLE) }, STOPPED, Actor.System, ip = null)
        }
    }

    /** Finds out what the file would do, and changes nobody. */
    fun check(
        id: UUID,
        version: Long,
    ) {
        transaction.execute { dsl ->
            val import = current(dsl, id, version, UserImportStatus.CHECKING) ?: return@execute
            try {
                val report = foresee(dsl, rowsOf(dsl, id))
                save(dsl, import.apply { checked() }, report)
            } catch (e: ImportRefused) {
                save(dsl, import.apply { refuse(e.reason) }, report = null)
            }
        }
    }

    /**
     * Applies the next rows and announces the batch after them. Every address of the batch is locked before the user limit, in the order
     * all who create users keep. A row nobody can apply is reported, never thrown: that would take the whole batch back.
     */
    fun applyNext(
        id: UUID,
        version: Long,
    ) {
        transaction.execute { dsl ->
            val import = current(dsl, id, version, UserImportStatus.APPLYING) ?: return@execute
            val admin = Actor.User(checkNotNull(import.startedBy))
            val before = checkNotNull(reportOf(dsl, id))
            val batch = rowsOf(dsl, id).drop(before.done).take(batchSize)
            val after = Batch(dsl, admin, before).apply(batch)
            if (after.done < after.rows) {
                announce(dsl, id, save(dsl, import, after), UserImportEvents.BATCH_DUE, clock.instant().plus(pause))
            } else {
                import.finish()
                save(dsl, import, after)
                audit.recordChange(AuditRecord(admin, FINISHED, AuditTarget.userImport(id), details = after.counts()))
            }
        }
    }

    private inner class Batch(
        private val dsl: DSLContext,
        private val admin: Actor.User,
        private val before: UserImportReport,
    ) {
        private val issues = mutableListOf<UserImportIssue>()
        private val groupsByName = HashMap<String, Group?>()
        private val joinedGroups = mutableSetOf<UUID>()
        private var newUsers = 0
        private var refused = 0

        fun apply(rows: List<ImportRow>): UserImportReport {
            val indexes = rows.filter { it.problem == null }.associateWith { indexOf(it) }
            users.lockLogins(dsl, indexes.values)
            val known = users.findByEmailIndexes(dsl, indexes.values).associateBy { checkNotNull(it.email).index.toHexString() }
            val users = indexes.mapValues { (_, index) -> known[index.toHexString()] }
            var room = if (users.values.any { it == null }) identity.roomForUsers(dsl) else null
            rows.forEach { row ->
                val user = users[row]
                val problem = row.problem ?: if (user == null) ImportProblem.USER_LIMIT.takeIf { room == 0L } else problemOf(user)
                if (problem != null) {
                    issues += UserImportIssue(row.number, problem)
                    refused++
                } else {
                    val id = if (user == null) create(row).also { room = room?.dec() } else user.id.also { update(user, row) }
                    row.groups.forEach { join(id, row, it) }
                }
            }
            joinedGroups.forEach { groupService.announceMembers(dsl, it) }
            return before.copy(
                done = before.done + rows.size,
                newUsers = before.newUsers + newUsers,
                knownUsers = before.knownUsers + rows.size - newUsers - refused,
                refused = before.refused + refused,
                issueCount = before.issueCount + issues.size,
                issues = (before.issues + issues).take(MAX_ISSUES),
            )
        }

        private fun create(row: ImportRow): UUID {
            newUsers++
            return identity.create(dsl, Logins(checkNotNull(row.email)), UserRole.USER, row.name, admin, ip = null)
        }

        private fun update(
            user: User,
            row: ImportRow,
        ) {
            if (row.name != null && identity.rename(dsl, user.id, row.name)) {
                identity.announceChange(dsl, user.id, user.version)
                audit.recordChange(AuditRecord(admin, PROFILE_UPDATED, AuditTarget.user(user.id)))
            }
            identity.inviteAgainIfExpired(dsl, user, admin, ip = null)
        }

        private fun join(
            userId: UUID,
            row: ImportRow,
            name: String,
        ) {
            val group = groupsByName.getOrPut(name) { groupService.ensureNamed(dsl, name, admin) }
            when {
                group == null -> issues += UserImportIssue(row.number, ImportProblem.GROUP_LIMIT, name)
                group.managed -> issues += UserImportIssue(row.number, ImportProblem.MANAGED_GROUP, name)
                groupService.join(dsl, group.id, userId, admin) -> joinedGroups += group.id
            }
        }
    }

    private fun foresee(
        dsl: DSLContext,
        rows: List<ImportRow>,
    ): UserImportReport {
        val known =
            rows
                .filter { it.problem == null }
                .chunked(LOOKUP)
                .flatMap { chunk -> users.findByEmailIndexes(dsl, chunk.map(::indexOf)) }
                .associateBy { checkNotNull(it.email).index.toHexString() }
        val managed = groups.all(dsl).associate { (group, _) -> group.name.lowercase() to group.managed }
        val newGroups = LinkedHashMap<String, String>()
        val issues = mutableListOf<UserImportIssue>()
        var newUsers = 0
        var refused = 0
        rows.forEach { row ->
            val user = if (row.problem == null) known[indexOf(row).toHexString()] else null
            val problem = row.problem ?: user?.let(::problemOf)
            if (problem != null) {
                issues += UserImportIssue(row.number, problem)
                refused++
            } else {
                if (user == null) newUsers++
                row.groups.forEach { name ->
                    when (managed[name.lowercase()]) {
                        null -> newGroups.putIfAbsent(name.lowercase(), name)
                        true -> issues += UserImportIssue(row.number, ImportProblem.MANAGED_GROUP, name)
                        false -> Unit
                    }
                }
            }
        }
        val room = identity.roomForUsers(dsl)
        return UserImportReport(
            rows = rows.size,
            newUsers = newUsers,
            knownUsers = rows.size - newUsers - refused,
            refused = refused,
            overLimit = if (room == null) 0 else (newUsers - room).coerceAtLeast(0).toInt(),
            newGroups = newGroups.size,
            groupNames = newGroups.values.sorted().take(MAX_GROUP_NAMES),
            issueCount = issues.size,
            issues = issues.take(MAX_ISSUES),
        )
    }

    private fun problemOf(user: User): ImportProblem? = ImportProblem.MANAGED_USER.takeIf { user.managed }

    private fun indexOf(row: ImportRow): ByteArray = identity.emailIndex(checkNotNull(row.email).value)

    /** Read and judged again for each batch: 10,000 rows take a fraction of what writing 100 users does. */
    private fun rowsOf(
        dsl: DSLContext,
        id: UUID,
    ): List<ImportRow> {
        val content = cipher().decrypt(checkNotNull(imports.contentOf(dsl, id)), FieldContext(CONTENT_FIELD, id))
        return ImportFile.rows(content, identity::checkedName) { identity.emailIndex(it.value) }
    }

    /** Null for an event the import has moved on from, such as one of an import an admin cancelled. */
    private fun current(
        dsl: DSLContext,
        id: UUID,
        version: Long,
        status: UserImportStatus,
    ): UserImport? = imports.find(dsl, id)?.takeIf { it.version == version && it.status == status }

    private fun lock(
        dsl: DSLContext,
        id: UUID,
    ): UserImport = imports.lock(dsl, id) ?: throw UserImportNotFound(id)

    private fun end(
        dsl: DSLContext,
        import: UserImport,
        action: String,
        actor: Actor,
        ip: String?,
    ) {
        val report = reportOf(dsl, import.id)
        save(dsl, import, report)
        val counts = report?.takeIf { import.startedBy != null }?.counts().orEmpty()
        audit.recordChange(AuditRecord(actor, action, AuditTarget.userImport(import.id), ip, counts))
    }

    private fun save(
        dsl: DSLContext,
        import: UserImport,
        report: UserImportReport?,
    ): Long {
        val sealed = report?.let { cipher().encrypt(json.writeValueAsBytes(it), FieldContext(REPORT_FIELD, import.id)) }
        return imports.save(dsl, import, sealed, clock.instant().plus(if (import.open) STEP_TTL else IMPORT_KEPT))
    }

    private fun reportOf(
        dsl: DSLContext,
        id: UUID,
    ): UserImportReport? =
        imports.reportOf(dsl, id)?.let {
            json.readValue(cipher().decrypt(it, FieldContext(REPORT_FIELD, id)), UserImportReport::class.java)
        }

    private fun announce(
        dsl: DSLContext,
        id: UUID,
        version: Long,
        type: String,
        at: Instant? = null,
    ) = outbox.publish(dsl, NewEvent(UserImportEvents.AGGREGATE, id, version, type, availableAt = at))

    private fun cipher() = keys.derivedCipher(DerivedKey.USER_IMPORT)

    private fun UserImportReport.counts() =
        mapOf("rows" to rows, "done" to done, "created" to newUsers, "known" to knownUsers, "refused" to refused)
            .mapValues { it.value.toString() }
}

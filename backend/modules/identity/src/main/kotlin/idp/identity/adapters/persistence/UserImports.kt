package idp.identity.adapters.persistence

import idp.db.jooq.tenant.tables.UserImports.USER_IMPORTS
import idp.db.jooq.tenant.tables.records.UserImportsRecord
import idp.identity.application.UserImportReason
import idp.identity.application.UserImportStatus
import idp.identity.domain.UserImport
import idp.sharedkernel.persistence.VersionedUpdate
import idp.sharedkernel.scheduling.TenantCleanup
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

private val OPEN = USER_IMPORTS.STATUS.`in`(UserImport.OPEN.map { it.name })

/** How long the row of a closed import stays, with its report. */
internal val IMPORT_KEPT: Duration = Duration.ofDays(30)

private fun Instant.utc() = atOffset(ZoneOffset.UTC)

internal class UserImports {
    private val versioned = VersionedUpdate(USER_IMPORTS, USER_IMPORTS.ID, USER_IMPORTS.VERSION)

    /** False while another import is open. */
    fun add(
        dsl: DSLContext,
        import: UserImport,
        content: ByteArray,
        expiresAt: Instant,
    ): Boolean =
        dsl
            .insertInto(USER_IMPORTS)
            .set(USER_IMPORTS.ID, import.id)
            .set(USER_IMPORTS.STATUS, import.status.name)
            .set(USER_IMPORTS.CREATED_AT, import.createdAt.utc())
            .set(USER_IMPORTS.EXPIRES_AT, expiresAt.utc())
            .set(USER_IMPORTS.CONTENT_CIPHERTEXT, content)
            .onConflictDoNothing()
            .execute() == 1

    fun find(
        dsl: DSLContext,
        id: UUID,
    ): UserImport? = dsl.selectFrom(USER_IMPORTS).where(USER_IMPORTS.ID.eq(id)).fetchOne(::toImport)

    /** Waits for a change under way, so the caller decides on what it leaves. */
    fun lock(
        dsl: DSLContext,
        id: UUID,
    ): UserImport? =
        dsl
            .selectFrom(USER_IMPORTS)
            .where(USER_IMPORTS.ID.eq(id))
            .forUpdate()
            .fetchOne(::toImport)

    fun latest(dsl: DSLContext): UserImport? =
        dsl
            .selectFrom(USER_IMPORTS)
            .orderBy(USER_IMPORTS.CREATED_AT.desc(), USER_IMPORTS.ID)
            .limit(1)
            .fetchOne(::toImport)

    fun contentOf(
        dsl: DSLContext,
        id: UUID,
    ): ByteArray? = read(dsl, id, USER_IMPORTS.CONTENT_CIPHERTEXT)

    fun reportOf(
        dsl: DSLContext,
        id: UUID,
    ): ByteArray? = read(dsl, id, USER_IMPORTS.REPORT_CIPHERTEXT)

    /** The file goes with the end of the import. */
    fun save(
        dsl: DSLContext,
        import: UserImport,
        report: ByteArray?,
        expiresAt: Instant,
    ): Long {
        val changes =
            mapOf(
                USER_IMPORTS.STATUS to import.status.name,
                USER_IMPORTS.REASON to import.reason?.name,
                USER_IMPORTS.STARTED_BY to import.startedBy,
                USER_IMPORTS.REPORT_CIPHERTEXT to report,
                USER_IMPORTS.EXPIRES_AT to expiresAt.utc(),
            )
        val closed = if (import.open) emptyMap() else mapOf(USER_IMPORTS.CONTENT_CIPHERTEXT to null)
        return versioned.execute(dsl, import.id, import.version, changes + closed)
    }

    /** Ends whatever is open and meets [which], and takes its file away. */
    fun giveUp(
        dsl: DSLContext,
        now: OffsetDateTime,
        which: Condition,
    ) {
        dsl
            .update(USER_IMPORTS)
            .set(USER_IMPORTS.STATUS, UserImportStatus.CANCELLED.name)
            .set(USER_IMPORTS.REASON, UserImportReason.EXPIRED.name)
            .setNull(USER_IMPORTS.CONTENT_CIPHERTEXT)
            .set(USER_IMPORTS.VERSION, USER_IMPORTS.VERSION.plus(1))
            .set(USER_IMPORTS.EXPIRES_AT, now.plus(IMPORT_KEPT))
            .where(OPEN)
            .and(which)
            .execute()
    }

    private fun <T : Any> read(
        dsl: DSLContext,
        id: UUID,
        field: Field<T?>,
    ): T? =
        dsl
            .select(field)
            .from(USER_IMPORTS)
            .where(USER_IMPORTS.ID.eq(id))
            .fetchOne(field)

    private fun toImport(row: UserImportsRecord) =
        UserImport(
            row.id!!,
            row.createdAt!!.toInstant(),
            row.version!!,
            UserImportStatus.valueOf(row.status!!),
            row.reason?.let(UserImportReason::valueOf),
            row.startedBy,
        )
}

/** An import nobody started in time, or one whose events died, gives up its file and lets the next one in. */
internal class UserImportCleanup : TenantCleanup {
    override val name: String = "user-imports"

    override fun delete(
        dsl: DSLContext,
        now: OffsetDateTime,
    ) {
        dsl
            .deleteFrom(USER_IMPORTS)
            .where(USER_IMPORTS.EXPIRES_AT.le(now))
            .and(OPEN.not())
            .execute()
        UserImports().giveUp(dsl, now, USER_IMPORTS.EXPIRES_AT.le(now))
    }
}

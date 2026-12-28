package idp.outbound.adapters.persistence

import idp.db.jooq.tenant.tables.ScimConnections.SCIM_CONNECTIONS
import idp.db.jooq.tenant.tables.records.ScimConnectionsRecord
import idp.outbound.application.ProvisioningProblem
import idp.outbound.domain.Connection
import idp.sharedkernel.domain.ServiceUrl
import org.jooq.DSLContext
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

private fun Instant.utc(): OffsetDateTime = atOffset(ZoneOffset.UTC)

internal class Connections {
    fun find(
        dsl: DSLContext,
        spId: UUID,
    ): Connection? = dsl.selectFrom(SCIM_CONNECTIONS).where(SCIM_CONNECTIONS.SP_ID.eq(spId)).fetchOne(::toConnection)

    /** Every change of a connection goes through this, so an admin, a request and a turn never write over each other. */
    fun lock(
        dsl: DSLContext,
        spId: UUID,
    ): Connection? =
        dsl
            .selectFrom(SCIM_CONNECTIONS)
            .where(SCIM_CONNECTIONS.SP_ID.eq(spId))
            .forUpdate()
            .fetchOne(::toConnection)

    fun enabled(dsl: DSLContext): List<UUID> =
        dsl
            .select(SCIM_CONNECTIONS.SP_ID)
            .from(SCIM_CONNECTIONS)
            .where(SCIM_CONNECTIONS.ENABLED.isTrue)
            .orderBy(SCIM_CONNECTIONS.SP_ID)
            .fetch { it.value1()!! }

    /** Those that may have a [Connection.failure]. */
    fun failing(dsl: DSLContext): List<Connection> =
        dsl
            .selectFrom(SCIM_CONNECTIONS)
            .where(SCIM_CONNECTIONS.ENABLED.isTrue, SCIM_CONNECTIONS.PROBLEM.isNotNull.or(SCIM_CONNECTIONS.ERRING_SINCE.isNotNull))
            .orderBy(SCIM_CONNECTIONS.SP_ID)
            .fetch(::toConnection)

    /** An empty one, or the one another caller was faster with. Lock it after this. */
    fun ensure(
        dsl: DSLContext,
        spId: UUID,
    ) {
        val empty = Connection(spId)
        dsl
            .insertInto(SCIM_CONNECTIONS)
            .set(SCIM_CONNECTIONS.SP_ID, spId)
            .set(SCIM_CONNECTIONS.ENABLED, empty.enabled)
            .set(SCIM_CONNECTIONS.PATCHES, empty.patches)
            .set(SCIM_CONNECTIONS.FAILURES, empty.failures)
            .set(SCIM_CONNECTIONS.QUEUED, empty.queued)
            .set(SCIM_CONNECTIONS.DIRTY, empty.dirty)
            .set(SCIM_CONNECTIONS.TURN, empty.turn)
            .onConflictDoNothing()
            .execute()
    }

    /** Of a locked one. [byAdmin] moves the version, which is what a check of the address is about. Answers the version after it. */
    fun save(
        dsl: DSLContext,
        connection: Connection,
        byAdmin: Boolean = false,
    ): Long {
        val version = if (byAdmin) connection.version + 1 else connection.version
        dsl
            .update(SCIM_CONNECTIONS)
            .set(SCIM_CONNECTIONS.URL, connection.url?.value)
            .set(SCIM_CONNECTIONS.TOKEN_CIPHERTEXT, connection.tokenCiphertext)
            .set(SCIM_CONNECTIONS.ENABLED, connection.enabled)
            .set(SCIM_CONNECTIONS.PATCHES, connection.patches)
            .set(SCIM_CONNECTIONS.CHECKED_AT, connection.checkedAt?.utc())
            .set(SCIM_CONNECTIONS.PROBLEM, connection.problem?.name)
            .set(SCIM_CONNECTIONS.PROBLEM_SINCE, connection.problemSince?.utc())
            .set(SCIM_CONNECTIONS.WARNED_AT, connection.warnedAt?.utc())
            .set(SCIM_CONNECTIONS.ERRING_SINCE, connection.erringSince?.utc())
            .set(SCIM_CONNECTIONS.FAILURES, connection.failures)
            .set(SCIM_CONNECTIONS.SYNCED_AT, connection.syncedAt?.utc())
            .set(SCIM_CONNECTIONS.QUEUED, connection.queued)
            .set(SCIM_CONNECTIONS.DIRTY, connection.dirty)
            .set(SCIM_CONNECTIONS.TURN, connection.turn)
            .set(SCIM_CONNECTIONS.VERSION, version)
            .where(SCIM_CONNECTIONS.SP_ID.eq(connection.spId))
            .execute()
        return version
    }

    fun delete(
        dsl: DSLContext,
        spId: UUID,
    ) {
        dsl.deleteFrom(SCIM_CONNECTIONS).where(SCIM_CONNECTIONS.SP_ID.eq(spId)).execute()
    }

    private fun toConnection(row: ScimConnectionsRecord) =
        Connection(
            row.spId!!,
            // Checked when the admin gave it, by the rules of the environment they gave it in.
            row.url?.let { checkNotNull(ServiceUrl.parse(it, local = true)) },
            row.tokenCiphertext,
            row.enabled!!,
            row.patches!!,
            row.checkedAt?.toInstant(),
            row.problem?.let(ProvisioningProblem::valueOf),
            row.problemSince?.toInstant(),
            row.warnedAt?.toInstant(),
            row.failures!!,
            row.syncedAt?.toInstant(),
            row.queued!!,
            row.dirty!!,
            row.turn!!,
            row.version!!,
            row.erringSince?.toInstant(),
        )
}

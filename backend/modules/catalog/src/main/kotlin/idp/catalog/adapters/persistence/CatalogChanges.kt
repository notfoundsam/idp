package idp.catalog.adapters.persistence

import idp.catalog.application.ProductSettings
import idp.catalog.domain.CatalogChange
import idp.catalog.domain.CatalogChangeKind
import idp.db.jooq.platform.tables.CatalogChangeApprovals.CATALOG_CHANGE_APPROVALS
import idp.db.jooq.platform.tables.CatalogChanges.CATALOG_CHANGES
import idp.sharedkernel.approval.ChangeApproval
import idp.sharedkernel.approval.ChangeProgress
import idp.sharedkernel.approval.ChangeStatus
import idp.sharedkernel.persistence.VersionedUpdate
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.JSONB
import org.jooq.Record
import org.jooq.impl.DSL
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.kotlinModule
import java.time.ZoneOffset
import java.util.UUID

private const val MAX_LISTED = 100
private val WAITING = listOf(ChangeStatus.PENDING.name, ChangeStatus.SCHEDULED.name)

private val APPROVALS =
    DSL
        .multiset(
            DSL
                .select(CATALOG_CHANGE_APPROVALS.APPROVED_BY, CATALOG_CHANGE_APPROVALS.APPROVED_AT)
                .from(CATALOG_CHANGE_APPROVALS)
                .where(CATALOG_CHANGE_APPROVALS.CHANGE_ID.eq(CATALOG_CHANGES.ID))
                .orderBy(CATALOG_CHANGE_APPROVALS.APPROVED_AT, CATALOG_CHANGE_APPROVALS.APPROVED_BY),
        ).`as`("approvals")

/** Releases overlap, so a change may hold a setting this one does not know. */
private val json: JsonMapper =
    JsonMapper
        .builder()
        .addModule(kotlinModule())
        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .build()

private fun jsonOf(settings: ProductSettings) = JSONB.valueOf(json.writeValueAsString(settings))

private fun settingsOf(stored: JSONB) = json.readValue(stored.data(), ProductSettings::class.java)

internal class CatalogChanges {
    private val versioned = VersionedUpdate(CATALOG_CHANGES, CATALOG_CHANGES.ID, CATALOG_CHANGES.VERSION)

    /** False when a partial unique index refuses it: a change of this kind waits for the product, or one that registers the same name. */
    fun add(
        dsl: DSLContext,
        change: CatalogChange,
    ): Boolean =
        dsl
            .insertInto(CATALOG_CHANGES)
            .set(CATALOG_CHANGES.ID, change.id)
            .set(CATALOG_CHANGES.KIND, change.kind.name)
            .set(CATALOG_CHANGES.PRODUCT_ID, change.productId)
            .set(CATALOG_CHANGES.ENTITY_ID, change.entityId)
            .set(CATALOG_CHANGES.SEEN, change.seen?.let(::jsonOf))
            .set(CATALOG_CHANGES.SEEN_VERSION, change.seenVersion)
            .set(CATALOG_CHANGES.WANTED, change.wanted?.let(::jsonOf))
            .set(CATALOG_CHANGES.PUBLIC_KEY, change.key)
            .set(CATALOG_CHANGES.RESUME, change.resume)
            .set(CATALOG_CHANGES.STATUS, change.status.name)
            .set(CATALOG_CHANGES.SUBMITTED_BY, change.author.toString())
            .set(CATALOG_CHANGES.CREATED_AT, change.createdAt.atOffset(ZoneOffset.UTC))
            .onConflictDoNothing()
            .execute() == 1

    fun find(
        dsl: DSLContext,
        id: UUID,
    ): CatalogChange? = select(dsl, CATALOG_CHANGES.ID.eq(id)).singleOrNull()

    /** Holds the row to the end of the transaction, so a veto, a second delivery and an apply of one change run one after the other. */
    fun lock(
        dsl: DSLContext,
        id: UUID,
    ): CatalogChange? =
        dsl
            .select(*CATALOG_CHANGES.fields(), APPROVALS)
            .from(CATALOG_CHANGES)
            .where(CATALOG_CHANGES.ID.eq(id))
            .forUpdate()
            .of(CATALOG_CHANGES)
            .fetchOne(::toChange)

    /**
     * Newest first. A pending or scheduled change is never cut off by the cap: it holds its product or its name until somebody
     * decides it or it takes effect.
     */
    fun list(
        dsl: DSLContext,
        status: ChangeStatus?,
    ): List<CatalogChange> {
        val waiting = CATALOG_CHANGES.STATUS.`in`(WAITING)
        val decided =
            DSL
                .select(CATALOG_CHANGES.ID)
                .from(CATALOG_CHANGES)
                .where(status?.let { CATALOG_CHANGES.STATUS.eq(it.name) } ?: waiting.not())
                .orderBy(CATALOG_CHANGES.CREATED_AT.desc(), CATALOG_CHANGES.ID.desc())
                .limit(MAX_LISTED)
        return when (status) {
            ChangeStatus.PENDING, ChangeStatus.SCHEDULED -> select(dsl, CATALOG_CHANGES.STATUS.eq(status.name))
            null -> select(dsl, waiting.or(CATALOG_CHANGES.ID.`in`(decided)))
            else -> select(dsl, CATALOG_CHANGES.ID.`in`(decided))
        }
    }

    /** Whether a change of [kind] waits for the product. */
    fun hasWaiting(
        dsl: DSLContext,
        productId: UUID,
        kind: CatalogChangeKind,
    ): Boolean =
        dsl.fetchExists(
            CATALOG_CHANGES,
            CATALOG_CHANGES.PRODUCT_ID.eq(productId),
            CATALOG_CHANGES.KIND.eq(kind.name),
            CATALOG_CHANGES.STATUS.`in`(WAITING),
        )

    /**
     * Stores the change's newest approval, in place of a void earlier one by the same operator. The version moves first, so of two
     * operators approving at once the second fails before its approval is stored.
     */
    fun addApproval(
        dsl: DSLContext,
        change: CatalogChange,
    ) {
        val approval = change.approvals.last()
        saveDecision(dsl, change)
        dsl
            .insertInto(CATALOG_CHANGE_APPROVALS)
            .set(CATALOG_CHANGE_APPROVALS.CHANGE_ID, change.id)
            .set(CATALOG_CHANGE_APPROVALS.APPROVED_BY, approval.operatorId.toString())
            .set(CATALOG_CHANGE_APPROVALS.APPROVED_AT, approval.approvedAt.atOffset(ZoneOffset.UTC))
            .onConflict(CATALOG_CHANGE_APPROVALS.CHANGE_ID, CATALOG_CHANGE_APPROVALS.APPROVED_BY)
            .doUpdate()
            .set(CATALOG_CHANGE_APPROVALS.APPROVED_AT, approval.approvedAt.atOffset(ZoneOffset.UTC))
            .execute()
    }

    fun saveDecision(
        dsl: DSLContext,
        change: CatalogChange,
    ) {
        versioned.execute(
            dsl,
            change.id,
            change.version,
            mapOf(
                CATALOG_CHANGES.STATUS to change.status.name,
                CATALOG_CHANGES.DECIDED_BY to change.decidedBy?.toString(),
                CATALOG_CHANGES.DECIDED_AT to change.decidedAt?.atOffset(ZoneOffset.UTC),
                CATALOG_CHANGES.REASON to change.reason,
                CATALOG_CHANGES.EFFECTIVE_AT to change.effectiveAt?.atOffset(ZoneOffset.UTC),
            ),
        )
    }

    /** What `worker` writes once a scheduled change applied or failed: its status and why it failed, nothing of the decision. */
    fun saveOutcome(
        dsl: DSLContext,
        change: CatalogChange,
    ) {
        versioned.execute(
            dsl,
            change.id,
            change.version,
            mapOf(CATALOG_CHANGES.STATUS to change.status.name, CATALOG_CHANGES.FAILURE to change.failure),
        )
    }

    /** A veto leaves the decision as the last approval wrote it. The reason stays here alone. */
    fun saveVeto(
        dsl: DSLContext,
        change: CatalogChange,
    ) {
        versioned.execute(
            dsl,
            change.id,
            change.version,
            mapOf(
                CATALOG_CHANGES.STATUS to change.status.name,
                CATALOG_CHANGES.VETOED_BY to change.vetoedBy?.toString(),
                CATALOG_CHANGES.VETOED_AT to change.vetoedAt?.atOffset(ZoneOffset.UTC),
                CATALOG_CHANGES.VETO_REASON to change.vetoReason,
            ),
        )
    }

    private fun select(
        dsl: DSLContext,
        condition: Condition,
    ): List<CatalogChange> =
        dsl
            .select(*CATALOG_CHANGES.fields(), APPROVALS)
            .from(CATALOG_CHANGES)
            .where(condition)
            .orderBy(CATALOG_CHANGES.CREATED_AT.desc(), CATALOG_CHANGES.ID.desc())
            .fetch(::toChange)

    private fun toChange(record: Record): CatalogChange {
        val row = record.into(CATALOG_CHANGES)
        return CatalogChange(
            row.id!!,
            CatalogChangeKind.valueOf(row.kind!!),
            row.productId,
            row.entityId,
            row.seen?.let(::settingsOf),
            row.seenVersion,
            row.wanted?.let(::settingsOf),
            row.publicKey,
            row.resume!!,
            UUID.fromString(row.submittedBy!!),
            row.createdAt!!.toInstant(),
            row.version!!,
            ChangeProgress(
                ChangeStatus.valueOf(row.status!!),
                record.get(APPROVALS).map { ChangeApproval(UUID.fromString(it.value1()!!), it.value2()!!.toInstant()) },
                row.decidedBy?.let(UUID::fromString),
                row.decidedAt?.toInstant(),
                row.reason,
                row.effectiveAt?.toInstant(),
                row.failure,
                row.vetoedBy?.let(UUID::fromString),
                row.vetoedAt?.toInstant(),
                row.vetoReason,
            ),
        )
    }
}

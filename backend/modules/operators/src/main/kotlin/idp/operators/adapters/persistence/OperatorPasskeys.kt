package idp.operators.adapters.persistence

import idp.db.jooq.platform.tables.OperatorPasskeys.OPERATOR_PASSKEYS
import idp.db.jooq.platform.tables.records.OperatorPasskeysRecord
import idp.operators.domain.OperatorPasskey
import org.jooq.DSLContext
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

internal class OperatorPasskeys {
    /** False when the credential is already registered: an id can belong to one operator only. */
    fun add(
        dsl: DSLContext,
        passkey: OperatorPasskey,
    ): Boolean =
        dsl
            .insertInto(OPERATOR_PASSKEYS)
            .set(OPERATOR_PASSKEYS.ID, passkey.id)
            .set(OPERATOR_PASSKEYS.OPERATOR_ID, passkey.operatorId)
            .set(OPERATOR_PASSKEYS.CREDENTIAL_ID, passkey.credentialId)
            .set(OPERATOR_PASSKEYS.ATTESTED_DATA, passkey.attestedCredentialData)
            .set(OPERATOR_PASSKEYS.SIGN_COUNT, passkey.signCount)
            .set(OPERATOR_PASSKEYS.BACKUP_ELIGIBLE, passkey.backupEligible)
            .set(OPERATOR_PASSKEYS.BACKED_UP, passkey.backedUp)
            .set(OPERATOR_PASSKEYS.LABEL, passkey.label)
            .set(OPERATOR_PASSKEYS.CREATED_AT, passkey.createdAt.atOffset(ZoneOffset.UTC))
            .onConflict(OPERATOR_PASSKEYS.CREDENTIAL_ID)
            .doNothing()
            .execute() == 1

    fun find(
        dsl: DSLContext,
        credentialId: ByteArray,
    ): OperatorPasskey? = dsl.selectFrom(OPERATOR_PASSKEYS).where(OPERATOR_PASSKEYS.CREDENTIAL_ID.eq(credentialId)).fetchOne(::toPasskey)

    /** The oldest first. */
    fun ofOperator(
        dsl: DSLContext,
        operatorId: UUID,
    ): List<OperatorPasskey> =
        dsl
            .selectFrom(OPERATOR_PASSKEYS)
            .where(OPERATOR_PASSKEYS.OPERATOR_ID.eq(operatorId))
            .orderBy(OPERATOR_PASSKEYS.CREATED_AT, OPERATOR_PASSKEYS.ID)
            .fetch(::toPasskey)

    /** False when [operatorId] holds no passkey [id], so an id of someone else's passkey changes nothing. */
    fun delete(
        dsl: DSLContext,
        operatorId: UUID,
        id: UUID,
    ): Boolean =
        dsl
            .deleteFrom(OPERATOR_PASSKEYS)
            .where(OPERATOR_PASSKEYS.ID.eq(id), OPERATOR_PASSKEYS.OPERATOR_ID.eq(operatorId))
            .execute() == 1

    fun deleteOf(
        dsl: DSLContext,
        operatorId: UUID,
    ) {
        dsl.deleteFrom(OPERATOR_PASSKEYS).where(OPERATOR_PASSKEYS.OPERATOR_ID.eq(operatorId)).execute()
    }

    /** A counter of zero means the authenticator keeps none. Any other must grow, or two copies of the key are in use. */
    fun recordUse(
        dsl: DSLContext,
        passkey: OperatorPasskey,
        signCount: Long,
        backedUp: Boolean,
        now: Instant,
    ): Boolean {
        val stored = OPERATOR_PASSKEYS.SIGN_COUNT
        val allowed = if (signCount == 0L) stored.eq(0L) else stored.lt(signCount)
        return dsl
            .update(OPERATOR_PASSKEYS)
            .set(stored, signCount)
            .set(OPERATOR_PASSKEYS.BACKED_UP, backedUp)
            .set(OPERATOR_PASSKEYS.LAST_USED_AT, now.atOffset(ZoneOffset.UTC))
            .where(OPERATOR_PASSKEYS.ID.eq(passkey.id), allowed)
            .execute() == 1
    }

    private fun toPasskey(row: OperatorPasskeysRecord) =
        OperatorPasskey(
            row.id!!,
            row.operatorId!!,
            row.credentialId!!,
            row.attestedData!!,
            row.signCount!!,
            row.backupEligible!!,
            row.backedUp!!,
            row.label,
            row.createdAt!!.toInstant(),
            row.lastUsedAt?.toInstant(),
        )
}

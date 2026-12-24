package idp.authentication.adapters.persistence

import idp.authentication.domain.Assurance
import idp.authentication.domain.AuthFactor
import idp.authentication.domain.AuthFlow
import idp.authentication.domain.FlowUser
import idp.authentication.domain.SpRequirements
import idp.authentication.domain.TenantPolicy
import idp.db.jooq.tenant.tables.Flows.FLOWS
import idp.sharedkernel.persistence.VersionConflictException
import idp.sharedkernel.persistence.VersionedUpdate
import idp.sharedkernel.scheduling.TenantCleanup
import org.jooq.DSLContext
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

internal class Flows {
    private val versioned = VersionedUpdate(FLOWS, FLOWS.ID, FLOWS.VERSION)

    fun add(
        dsl: DSLContext,
        flow: AuthFlow,
        browserHash: ByteArray,
    ) {
        dsl
            .insertInto(FLOWS)
            .set(FLOWS.ID, flow.id)
            .set(FLOWS.BROWSER_HASH, browserHash)
            .set(FLOWS.USER_ID, flow.userId)
            .set(FLOWS.LOGIN_CIPHERTEXT, flow.login)
            .set(FLOWS.PROVED, flow.proved.names())
            .set(FLOWS.ENROLLED, flow.enrollments.names())
            .set(FLOWS.REQUIRED_ASSURANCE, flow.requirements.assurance.name)
            .set(FLOWS.FRESH_LOGIN, flow.requirements.freshLogin)
            .set(FLOWS.RETURN_URL, flow.returnUrl)
            .set(FLOWS.SESSION_ID, flow.sessionId)
            .set(FLOWS.EXPIRES_AT, flow.expiresAt.atOffset(ZoneOffset.UTC))
            .execute()
    }

    /**
     * The hash is part of the key, so another browser finds no flow at all. The role, the factors and the policy are not stored: they
     * come from the caller, so a change reaches a flow in progress.
     */
    fun find(
        dsl: DSLContext,
        id: UUID,
        browserHash: ByteArray,
        policy: TenantPolicy,
        userOf: (UUID) -> FlowUser?,
    ): AuthFlow? =
        dsl.selectFrom(FLOWS).where(FLOWS.ID.eq(id), FLOWS.BROWSER_HASH.eq(browserHash)).fetchOne()?.let { row ->
            AuthFlow(
                row.id!!,
                row.userId?.let(userOf),
                row.loginCiphertext,
                row.proved!!.factors(),
                row.enrolled!!.factors(),
                policy,
                SpRequirements(Assurance.valueOf(row.requiredAssurance!!), row.freshLogin!!),
                row.returnUrl,
                row.expiresAt!!.toInstant(),
                row.sessionId,
                row.version!!,
            )
        }

    fun save(
        dsl: DSLContext,
        flow: AuthFlow,
    ): Long =
        versioned.execute(
            dsl,
            flow.id,
            flow.version,
            mapOf(
                FLOWS.USER_ID to flow.userId,
                FLOWS.LOGIN_CIPHERTEXT to flow.login,
                FLOWS.PROVED to flow.proved.names(),
                FLOWS.ENROLLED to flow.enrollments.names(),
            ),
        )

    /** By version, so of two parallel completions only one opens a session. */
    fun delete(
        dsl: DSLContext,
        flow: AuthFlow,
    ) {
        val deleted = dsl.deleteFrom(FLOWS).where(FLOWS.ID.eq(flow.id), FLOWS.VERSION.eq(flow.version)).execute()
        if (deleted == 0) throw VersionConflictException(FLOWS.name, flow.id, flow.version)
    }

    fun deleteOfUser(
        dsl: DSLContext,
        userId: UUID,
    ) {
        dsl.deleteFrom(FLOWS).where(FLOWS.USER_ID.eq(userId)).execute()
    }

    /** One statement, so of two parallel checks only one goes on. A check that died gives the flow back when the lease ends. */
    fun lease(
        dsl: DSLContext,
        id: UUID,
        now: Instant,
        until: Instant,
    ): Boolean =
        dsl
            .update(FLOWS)
            .set(FLOWS.STEP_LEASE_UNTIL, until.atOffset(ZoneOffset.UTC))
            .where(FLOWS.ID.eq(id), FLOWS.STEP_LEASE_UNTIL.isNull.or(FLOWS.STEP_LEASE_UNTIL.le(now.atOffset(ZoneOffset.UTC))))
            .execute() == 1

    fun release(
        dsl: DSLContext,
        id: UUID,
    ) {
        dsl
            .update(FLOWS)
            .setNull(FLOWS.STEP_LEASE_UNTIL)
            .where(FLOWS.ID.eq(id))
            .execute()
    }

    /** Stops counting at [limit], so a tenant under attack does not pay for the rows it is being flooded with. */
    fun countOpen(
        dsl: DSLContext,
        now: Instant,
        limit: Int,
    ): Int =
        dsl.fetchCount(
            dsl
                .selectOne()
                .from(FLOWS)
                .where(FLOWS.EXPIRES_AT.gt(now.atOffset(ZoneOffset.UTC)))
                .limit(limit),
        )

    private fun Set<AuthFactor>.names(): Array<String> = map { it.name }.toTypedArray()

    private fun Array<String?>.factors(): Set<AuthFactor> = map { AuthFactor.valueOf(it!!) }.toSet()
}

internal class FlowCleanup : TenantCleanup {
    override val name: String = "flows"

    override fun delete(
        dsl: DSLContext,
        now: OffsetDateTime,
    ) {
        dsl.deleteFrom(FLOWS).where(FLOWS.EXPIRES_AT.le(now)).execute()
    }
}

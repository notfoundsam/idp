package idp.audit.application

import idp.audit.adapters.persistence.AuditEntries
import idp.audit.domain.AuditEntry
import idp.audit.domain.keyOwner
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.crypto.DerivedKey
import idp.sharedkernel.crypto.FieldCipher
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.tenant.TenantTransaction
import org.jooq.DSLContext
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

private const val LOGIN_FAILED = "login.failed"

/** `ip` is null without an address and once the actor's key is gone, `details` only in the second case. */
data class AuditEntryView(
    val id: UUID,
    val occurredAt: Instant,
    val action: String,
    val actor: Actor,
    val target: AuditTarget?,
    val reference: String?,
    val ip: String?,
    val details: Map<String, String>?,
)

/** [attempts] counts the failed logins, [accounts] the distinct users they named. A login that matched nobody counts only in [attempts]. */
data class FailedLogins(
    val attempts: Long,
    val accounts: Long,
)

data class AuditCursor(
    val occurredAt: Instant,
    val id: UUID,
)

/**
 * Null leaves a field open. [person] keeps what the user did and what was done to them. [from] is included and [until] is not.
 */
data class AuditFilter(
    val target: AuditTarget? = null,
    val person: UUID? = null,
    val actions: Set<String>? = null,
    val from: Instant? = null,
    val until: Instant? = null,
    val reference: String? = null,
)

class AuditService(
    private val transaction: TenantTransaction,
    private val keys: KeyHierarchy,
    private val clock: Clock = Clock.systemUTC(),
) : AuditLog {
    private val entries = AuditEntries()

    override fun recordChange(record: AuditRecord) {
        transaction.join { dsl -> add(dsl, record) }
    }

    override fun recordDenial(record: AuditRecord) {
        transaction.executeSeparately { dsl -> add(dsl, record) }
    }

    /**
     * For what a user does all the time and the journal needs to know only once in a while: leaves out a record that the user has one of
     * from within [window]. Two at the same moment may both stay.
     */
    fun recordOnceIn(
        window: Duration,
        record: AuditRecord,
    ) {
        val user = (record.actor as Actor.User).id
        transaction.join { dsl -> if (!entries.didSince(dsl, user, record.action, clock.instant() - window)) add(dsl, record) }
    }

    /** One erased actor must not fail the journal, so a row without its key reads as a bare fact. */
    fun read(
        limit: Int,
        before: AuditCursor? = null,
        filter: AuditFilter = AuditFilter(),
    ): List<AuditEntryView> =
        transaction.execute { dsl ->
            val page = entries.page(dsl, limit, before, filter)
            val derived = keys.derivedCipher(DerivedKey.AUDIT)
            val ciphers = keys.userCiphers(page.mapNotNull { it.keyOwner })
            page.map { entry ->
                val owner = entry.keyOwner
                val cipher = if (owner == null) derived else ciphers[owner]
                AuditEntryView(
                    entry.id,
                    entry.occurredAt,
                    entry.action,
                    entry.actor,
                    entry.target,
                    entry.reference,
                    entry.ip(cipher),
                    entry.details(cipher),
                )
            }
        }

    /** Counts only, read from columns kept in the clear: addresses are sealed per row, so they are not counted. */
    fun failedLogins(
        from: Instant,
        until: Instant,
    ): FailedLogins =
        transaction.execute { dsl ->
            val (attempts, accounts) = entries.countWithTargetUsers(dsl, LOGIN_FAILED, from, until)
            FailedLogins(attempts, accounts)
        }

    private fun add(
        dsl: DSLContext,
        record: AuditRecord,
    ) {
        entries.add(dsl, AuditEntry.sealed(record, UUID.randomUUID(), clock.instant(), cipherFor(record.actor)))
    }

    private fun cipherFor(actor: Actor): FieldCipher? =
        when (val owner = actor.keyOwner()) {
            null -> keys.derivedCipher(DerivedKey.AUDIT)
            else -> keys.userCiphers(listOf(owner))[owner]
        }
}

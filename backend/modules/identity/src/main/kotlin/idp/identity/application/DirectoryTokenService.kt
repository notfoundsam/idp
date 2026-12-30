package idp.identity.application

import idp.identity.adapters.persistence.DirectoryTokens
import idp.identity.domain.OneTimeToken
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.domain.DomainRuleViolation
import idp.sharedkernel.domain.NotFound
import idp.sharedkernel.outbox.NewEvent
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.tenant.TenantTransaction
import java.security.SecureRandom
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

private const val CREATED = "directory.token_created"
private const val REVOKED = "directory.token_revoked"
private const val MAX_TOKENS = 5
private const val MAX_NAME_LENGTH = 100
private const val MAX_DAYS = 365
private val WARNING: Duration = Duration.ofDays(14)
private val USE_NOTED_EVERY: Duration = Duration.ofMinutes(5)

object DirectoryEvents {
    const val TOKEN_AGGREGATE = "directory_token"
    const val TOKEN_EXPIRING = "directory_token.expiring"
}

class InvalidDirectoryToken : DomainRuleViolation("A token has a name of 1 to $MAX_NAME_LENGTH characters and lives 1 to $MAX_DAYS days")

class TooManyDirectoryTokens : DomainRuleViolation("A tenant has at most $MAX_TOKENS tokens for its directory")

class DirectoryTokenNotFound(
    id: UUID,
) : NotFound("No directory token $id")

data class DirectoryTokenView(
    val id: UUID,
    val name: String,
    val createdAt: Instant,
    val expiresAt: Instant,
    val lastUsedAt: Instant?,
)

/** [value] is shown once and stored nowhere. Not a data class: `toString` must not print it. */
class CreatedDirectoryToken(
    val token: DirectoryTokenView,
    val value: String,
)

/** The tokens the directory of the customer calls with. A bearer token, because the directories offer nothing better to every customer. */
class DirectoryTokenService(
    private val transaction: TenantTransaction,
    private val audit: AuditLog,
    private val outbox: OutboxPublisher,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val tokens = DirectoryTokens()
    private val random = SecureRandom()

    fun create(
        name: String,
        days: Int,
        actor: Actor,
        ip: String? = null,
    ): CreatedDirectoryToken {
        val shown = name.trim()
        if (shown.isEmpty() || shown.length > MAX_NAME_LENGTH || shown.any(Char::isISOControl) || days !in 1..MAX_DAYS) {
            throw InvalidDirectoryToken()
        }
        val value = OneTimeToken.generate(random)
        val now = clock.instant()
        val token = DirectoryTokenView(UUID.randomUUID(), shown, now, now.plus(Duration.ofDays(days.toLong())), lastUsedAt = null)
        transaction.execute { dsl ->
            if (tokens.notRevoked(dsl).size >= MAX_TOKENS) throw TooManyDirectoryTokens()
            tokens.add(dsl, token, value.hash())
            audit.recordChange(AuditRecord(actor, CREATED, AuditTarget.directoryToken(token.id), ip, mapOf("name" to shown)))
        }
        return CreatedDirectoryToken(token, value.value)
    }

    fun tokens(): List<DirectoryTokenView> = transaction.execute { dsl -> tokens.notRevoked(dsl) }

    fun token(id: UUID): DirectoryTokenView? = transaction.execute { dsl -> tokens.find(dsl, id) }

    /** The name of each token, revoked ones too, for the journal. */
    fun names(): Map<UUID, String> = transaction.execute { dsl -> tokens.names(dsl) }

    fun revoke(
        id: UUID,
        actor: Actor,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            if (!tokens.revoke(dsl, id, clock.instant())) throw DirectoryTokenNotFound(id)
            audit.recordChange(AuditRecord(actor, REVOKED, AuditTarget.directoryToken(id), ip))
        }
    }

    /** The token [value] is, while it lives. Its use is noted only every few minutes, so a call costs no write. */
    fun authenticate(value: String): UUID? {
        val now = clock.instant()
        return transaction.execute { dsl ->
            val token = tokens.findLive(dsl, OneTimeToken(value).hash(), now) ?: return@execute null
            val noted = token.lastUsedAt
            if (noted == null || noted.plus(USE_NOTED_EVERY).isBefore(now)) tokens.used(dsl, token.id, now)
            token.id
        }
    }

    /** Those an admin has to replace or revoke: the ones a mail warned of, and the ones that ended since. */
    fun expiring(): List<DirectoryTokenView> {
        val until = clock.instant().plus(WARNING)
        return tokens().filter { it.expiresAt <= until }
    }

    /** Tells once about each token that ends soon: when one runs out, leavers silently stop being blocked. */
    fun announceExpiring() {
        val now = clock.instant()
        transaction.execute { dsl ->
            tokens.claimExpiring(dsl, now, now.plus(WARNING)).forEach { id ->
                outbox.publish(dsl, NewEvent(DirectoryEvents.TOKEN_AGGREGATE, id, 0, DirectoryEvents.TOKEN_EXPIRING))
            }
        }
    }
}

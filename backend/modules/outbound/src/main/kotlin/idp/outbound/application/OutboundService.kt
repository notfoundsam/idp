package idp.outbound.application

import idp.federation.application.FederationService
import idp.federation.application.ServiceProviderNotFound
import idp.outbound.adapters.persistence.Accounts
import idp.outbound.adapters.persistence.Connections
import idp.outbound.adapters.persistence.ErasedAccountsCleanup
import idp.outbound.domain.Connection
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.crypto.DerivedKey
import idp.sharedkernel.crypto.FieldContext
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.domain.ServiceUrl
import idp.sharedkernel.outbox.NewEvent
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.scheduling.TenantCleanup
import idp.sharedkernel.tenant.TenantTransaction
import org.jooq.DSLContext
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

private const val CONNECTED = "provisioning.connected"
private const val ENABLED = "provisioning.enabled"
private const val PAUSED = "provisioning.paused"
private const val REMOVED = "provisioning.removed"
private const val SYNC_REQUESTED = "provisioning.sync_requested"

internal const val TOKEN_FIELD = "scim_connections.token_ciphertext"
private const val MAX_PROBLEMS = 100

/** Printable ASCII, as a header takes it. */
private val TOKEN = Regex("[\\x21-\\x7E]{1,$MAX_TOKEN_LENGTH}")

/**
 * The connections over which the IdP keeps accounts in the services of a tenant. Calls nobody: `worker` does, at the events this
 * publishes, through [OutboundSync].
 */
class OutboundService(
    private val transaction: TenantTransaction,
    private val keys: KeyHierarchy,
    private val audit: AuditLog,
    private val outbox: OutboxPublisher,
    private val federation: FederationService,
    private val egress: Egress,
    private val clock: Clock = Clock.systemUTC(),
    /** Changes that come together, as a file or a directory brings them, end in one sync. */
    private val gather: Duration = Duration.ofSeconds(2),
) {
    private val connections = Connections()
    private val accounts = Accounts()

    val cleanup: TenantCleanup = ErasedAccountsCleanup()

    /**
     * Always with the token: whoever could change the address alone could have the token sent to a server of theirs. Another address
     * stops the sync and forgets the accounts, whose IDs were those of the old one.
     */
    fun connect(
        spId: UUID,
        url: String,
        token: String,
        actor: Actor,
        ip: String? = null,
    ) {
        val address = ServiceUrl.parse(url, egress.allowLocal) ?: throw InvalidServiceAddress()
        if (!TOKEN.matches(token)) throw InvalidServiceToken()
        val sealed = keys.derivedCipher(DerivedKey.OUTBOUND).encrypt(token.toByteArray(), FieldContext(TOKEN_FIELD, spId))
        transaction.execute { dsl ->
            val sp = federation.serviceProvider(spId) ?: throw ServiceProviderNotFound(spId)
            if (sp.productId != null) throw ConnectedByProduct(spId)
            connections.ensure(dsl, spId)
            val connection = lock(dsl, spId)
            if (connection.connect(address, sealed)) accounts.deleteAll(dsl, spId)
            announceCheck(dsl, connection)
            record(actor, CONNECTED, spId, ip, mapOf("host" to address.host))
        }
    }

    /** Tries the address and the token once more, for an admin who changed something at the service. */
    fun checkAgain(spId: UUID) =
        change(spId) { dsl, connection ->
            if (isProduct(spId)) throw ConnectedByProduct(spId)
            announceCheck(dsl, connection.apply { recheck() })
        }

    /** A product needs no [connect] before. */
    fun enable(
        spId: UUID,
        actor: Actor,
        ip: String? = null,
    ) {
        transaction.execute { dsl ->
            val product = isProduct(spId)
            if (product) connections.ensure(dsl, spId)
            val connection = lock(dsl, spId)
            if (connection.enabled) return@execute
            connection.enable(product)
            connection.requestNow()
            connections.save(dsl, connection, byAdmin = true)
            announceTurn(dsl, connection, clock.instant())
            record(actor, ENABLED, spId, ip)
        }
    }

    /** Whoever leaves meanwhile keeps their account until the sync is on again. */
    fun pause(
        spId: UUID,
        actor: Actor,
        ip: String? = null,
    ) = change(spId) { dsl, connection ->
        if (!connection.enabled) return@change
        connections.save(dsl, connection.apply { pause() }, byAdmin = true)
        record(actor, PAUSED, spId, ip)
    }

    /** Sends every account again. */
    fun syncAgain(
        spId: UUID,
        actor: Actor,
        ip: String? = null,
    ) = change(spId) { dsl, connection ->
        if (!connection.enabled) throw ConnectionPaused(spId)
        accounts.forgetRevisions(dsl, spId)
        connections.save(dsl, connection.apply { requestNow() })
        announceTurn(dsl, connection, clock.instant())
        record(actor, SYNC_REQUESTED, spId, ip)
    }

    /** The accounts stay in the service as they are, and the IdP forgets them. */
    fun remove(
        spId: UUID,
        actor: Actor,
        ip: String? = null,
    ) = change(spId) { dsl, _ ->
        connections.delete(dsl, spId)
        record(actor, REMOVED, spId, ip)
    }

    fun connection(spId: UUID): ConnectionView? =
        transaction.execute { dsl ->
            connections.find(dsl, spId)?.run {
                ConnectionView(
                    spId,
                    url?.value,
                    enabled,
                    checkedAt,
                    problem,
                    problemSince,
                    syncedAt,
                    working = queued,
                    accounts.countActive(dsl, spId),
                    accounts.countProblems(dsl, spId),
                    accounts.withProblems(dsl, spId, MAX_PROBLEMS).map { AccountProblem(it.userId, checkNotNull(it.problem)) },
                )
            }
        }

    /**
     * The products that fail and are tried again, also those that answer too few accounts with an error to count as down for the admins:
     * a product of ours has no reason to. One that is paused, stopped or not held any more is none of them.
     */
    fun failingProducts(): List<ProductFailure> =
        transaction.execute { dsl ->
            connections.failing(dsl).mapNotNull { connection ->
                val failure = connection.failure() ?: return@mapNotNull null
                federation.serviceProvider(connection.spId)?.productId?.let { ProductFailure(it, failure.problem, failure.since) }
            }
        }

    /** The services whose accounts fail now and are tried again. */
    fun failing(): List<UUID> = transaction.execute { dsl -> connections.failing(dsl).filter { it.failure() != null }.map { it.spId } }

    /** Something changed that a service may have to learn of. What it was, the sync finds out. */
    fun request(spId: UUID) {
        transaction.execute { dsl ->
            val connection = connections.lock(dsl, spId) ?: return@execute
            val due = connection.request()
            connections.save(dsl, connection)
            if (due) announceTurn(dsl, connection, clock.instant().plus(gather))
        }
    }

    fun requestAll() = transaction.execute { dsl -> connections.enabled(dsl).forEach(::request) }

    /** Once a night: tries what was refused again, and frees a connection whose event got lost. */
    fun requestNightly() {
        transaction.execute { dsl ->
            connections.enabled(dsl).forEach { spId ->
                val connection = connections.lock(dsl, spId)?.takeIf { it.enabled } ?: return@forEach
                accounts.forgetProblems(dsl, spId)
                connections.save(dsl, connection.apply { requestNow() })
                announceTurn(dsl, connection, clock.instant())
            }
        }
    }

    internal fun announceTurn(
        dsl: DSLContext,
        connection: Connection,
        at: Instant,
    ) = outbox.publish(
        dsl,
        NewEvent(OutboundEvents.AGGREGATE, connection.spId, connection.turn, OutboundEvents.SYNC_DUE, availableAt = at),
    )

    internal fun announceProblem(
        dsl: DSLContext,
        connection: Connection,
    ) = outbox.publish(dsl, NewEvent(OutboundEvents.AGGREGATE, connection.spId, connection.turn, OutboundEvents.BROKEN))

    private fun announceCheck(
        dsl: DSLContext,
        connection: Connection,
    ) {
        val version = connections.save(dsl, connection, byAdmin = true)
        outbox.publish(dsl, NewEvent(OutboundEvents.AGGREGATE, connection.spId, version, OutboundEvents.CHECK_DUE))
    }

    private fun isProduct(spId: UUID): Boolean = federation.serviceProvider(spId)?.productId != null

    private fun change(
        spId: UUID,
        block: (DSLContext, Connection) -> Unit,
    ) = transaction.execute { dsl -> block(dsl, lock(dsl, spId)) }

    private fun lock(
        dsl: DSLContext,
        spId: UUID,
    ): Connection = connections.lock(dsl, spId) ?: throw ConnectionNotFound(spId)

    private fun record(
        actor: Actor,
        action: String,
        spId: UUID,
        ip: String?,
        details: Map<String, String> = emptyMap(),
    ) = audit.recordChange(AuditRecord(actor, action, AuditTarget.serviceProvider(spId), ip, details))
}

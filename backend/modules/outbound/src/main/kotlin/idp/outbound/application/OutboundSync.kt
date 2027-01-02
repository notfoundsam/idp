package idp.outbound.application

import idp.federation.application.FederationService
import idp.identity.application.IdentityService
import idp.identity.application.UserClaim
import idp.identity.application.UserStanding
import idp.outbound.adapters.http.GuardedHttp
import idp.outbound.adapters.http.ScimClient
import idp.outbound.adapters.http.ScimService
import idp.outbound.adapters.http.ScimUser
import idp.outbound.adapters.http.ServiceFailure
import idp.outbound.adapters.persistence.Accounts
import idp.outbound.adapters.persistence.Connections
import idp.outbound.domain.Account
import idp.outbound.domain.Connection
import idp.outbound.domain.Step
import idp.outbound.domain.Work
import idp.outbound.domain.stepFor
import idp.outbound.domain.workOf
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.crypto.DerivedKey
import idp.sharedkernel.crypto.FieldContext
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.domain.ServiceUrl
import idp.sharedkernel.tenant.TenantTransaction
import org.slf4j.LoggerFactory
import java.time.Clock
import java.time.Duration
import java.util.UUID

private val log = LoggerFactory.getLogger(OutboundSync::class.java)

private const val CREATED = "provisioning.account_created"
private const val LINKED = "provisioning.account_linked"
private const val ACTIVATED = "provisioning.account_activated"
private const val DEACTIVATED = "provisioning.account_deactivated"
private const val DELETED = "provisioning.account_deleted"

internal const val REMOTE_ID_FIELD = "scim_accounts.remote_id_ciphertext"

/** So many accounts refused in a row are a fault of the service, whatever it says about each. */
private const val FAILURES_IN_A_ROW = 10

/**
 * Brings the accounts of a service to what the IdP wants of them. Reads the wanted state at every turn, so it does not matter which event
 * asked, how often or in which order. Never call it inside a transaction: each call of a service stands between two.
 */
class OutboundSync(
    private val transaction: TenantTransaction,
    private val keys: KeyHierarchy,
    private val audit: AuditLog,
    private val identity: IdentityService,
    private val federation: FederationService,
    private val outbound: OutboundService,
    private val products: ProductServices,
    egress: Egress,
    private val clock: Clock = Clock.systemUTC(),
    private val turnSize: Int = 50,
    private val turnTime: Duration = Duration.ofMinutes(1),
) : AutoCloseable {
    private val connections = Connections()
    private val accounts = Accounts()
    private val http = GuardedHttp(egress)
    private val client = ScimClient(http)

    @Volatile
    private var stopping = false

    /** Ends every turn under way after the call it waits for, so a worker that stops leaves the rest to another. */
    fun stopSoon() {
        stopping = true
    }

    override fun close() = http.close()

    /** Tells an admin whether the address answers to the token. Does nothing once they gave another one than at [version]. */
    fun check(
        spId: UUID,
        version: Long,
    ) {
        val service =
            transaction.execute { dsl ->
                connections.find(dsl, spId)?.takeIf { it.version == version }?.let { serviceOf(it, product = null) }
            }
                ?: return
        val outcome =
            try {
                Result.success(client.check(service))
            } catch (failure: ServiceFailure) {
                Result.failure(failure)
            }
        transaction.execute { dsl ->
            val connection = connections.lock(dsl, spId)?.takeIf { it.version == version } ?: return@execute
            outcome.fold(
                { patches -> connection.checked(patches, clock.instant()) },
                { failure -> connection.checkFailed((failure as ServiceFailure).problem, clock.instant()) },
            )
            if (outcome.isSuccess && connection.enabled) {
                connection.requestNow()
                outbound.announceTurn(dsl, connection, clock.instant())
            }
            connections.save(dsl, connection)
        }
    }

    /** Leaves the service alone, for a tenant that may not be served now. */
    fun skip(
        spId: UUID,
        turn: Long,
    ) {
        transaction.execute { dsl ->
            connections.lock(dsl, spId)?.takeIf { it.awaits(turn) }?.let { connections.save(dsl, it.apply { rest() }) }
        }
    }

    /** Up to [turnSize] accounts or [turnTime], and then the event of the next turn, unless all is as wanted. */
    fun turn(
        spId: UUID,
        turn: Long,
    ) {
        val sp = federation.serviceProvider(spId)?.takeIf { it.enabled } ?: return skip(spId, turn)
        val product = sp.productId?.let { products.of(it) ?: return skip(spId, turn) }
        val start = begin(spId, turn, product) ?: return
        val progress = Progress(left = start.work.size > turnSize)
        val service = if (start.unchecked) probe(start.service, spId, turn, progress) else start.service
        val end = clock.instant().plus(turnTime)
        for (item in start.work.take(turnSize)) {
            if (progress.stopped != null) break
            if (stopping || clock.instant() >= end) {
                progress.left = true
                break
            }
            if (!take(service, spId, turn, item, progress)) return
        }
        if (start.troubled && !progress.asked && !progress.left) probe(service, spId, turn, progress)
        finish(spId, turn, progress)
    }

    private class Start(
        val service: ScimService,
        val work: List<Work>,
        val unchecked: Boolean,
        /** The service failed before. When no account to send tells whether it works again, it is asked. */
        val troubled: Boolean,
    )

    private fun probe(
        service: ScimService,
        spId: UUID,
        turn: Long,
        progress: Progress,
    ): ScimService {
        try {
            val patches = client.check(service)
            progress.done()
            transaction.execute { dsl ->
                val connection = connections.lock(dsl, spId)?.takeIf { it.awaits(turn) } ?: return@execute
                connections.save(dsl, connection.apply { checked(patches, clock.instant()) })
            }
            return service.patching(patches)
        } catch (failure: ServiceFailure) {
            progress.refused(failure)
            return service
        }
    }

    private class Progress(
        var left: Boolean,
    ) {
        var asked = false
            private set
        var worked = false
        var stopped: ServiceFailure? = null
        var retry = false
        var erred = false
        private var inARow = 0

        fun done() {
            asked = true
            worked = true
            inARow = 0
        }

        fun refused(failure: ServiceFailure) {
            asked = true
            stopped = failure
        }

        fun failed(failure: ServiceFailure) {
            asked = true
            if (failure.stops || ++inARow == FAILURES_IN_A_ROW) stopped = failure
            if (failure.problem.passes) retry = true
            if (failure.problem == ProvisioningProblem.SERVER_ERROR) erred = true
        }
    }

    /** Null when this turn is not awaited any more. */
    private fun begin(
        spId: UUID,
        turn: Long,
        product: ProductService?,
    ): Start? =
        transaction.execute { dsl ->
            val connection = connections.lock(dsl, spId)?.takeIf { it.awaits(turn) } ?: return@execute null
            // Checked when it came into the catalog, by the rules of the environment it came in.
            if (product != null &&
                connection.follow(checkNotNull(ServiceUrl.parse(product.url, local = true)))
            ) {
                accounts.deleteAll(dsl, spId)
            }
            connections.save(dsl, connection.apply { begin() })
            val known = accounts.of(dsl, spId)
            val access = federation.peopleOf(spId)
            val standings = identity.standings(access + known.map { it.userId })
            accounts.markErased(dsl, spId, known.map { it.userId }.filterNot(standings::containsKey), clock.instant())
            val work = workOf(known, standings, access)
            Start(serviceOf(connection, product), work, unchecked = connection.checkedAt == null, troubled = connection.problem != null)
        }

    /** False when another turn or the admin took over. */
    private fun take(
        service: ScimService,
        spId: UUID,
        turn: Long,
        item: Work,
        progress: Progress,
    ): Boolean {
        val task =
            transaction.execute { dsl ->
                val current = connections.find(dsl, spId)?.awaits(turn) == true
                if (current) prepare(service, accounts.find(dsl, spId, item.userId), spId, item.userId) else Superseded
            }
        when (task) {
            Superseded -> return false
            NothingToDo -> return true
            is Withheld -> {
                record(service, spId, task.task, Outcome.Failed(ProvisioningProblem.NO_EMAIL))
                return true
            }
            is Task -> Unit
        }
        try {
            val outcome = perform(service, spId, task)
            record(service, spId, task, outcome)
            if (outcome is Outcome.Vanished) progress.left = true
            progress.done()
        } catch (failure: ServiceFailure) {
            record(service, spId, task, Outcome.Failed(failure.problem))
            progress.failed(failure)
        }
        return true
    }

    private sealed interface Prepared

    private data object Superseded : Prepared

    private data object NothingToDo : Prepared

    /** Not sent, and no failure of the service, so it does not count against it. */
    private class Withheld(
        val task: Task,
    ) : Prepared

    private class Task(
        val userId: UUID,
        val step: Step,
        val account: Account?,
        val remoteId: String?,
        val revision: Long,
        val user: ScimUser?,
    ) : Prepared

    private sealed interface Outcome {
        class Kept(
            val remoteId: String,
            val linked: Boolean = false,
        ) : Outcome

        data object Deactivated : Outcome

        /** The account is gone, and nobody wants it back. */
        data object Gone : Outcome

        /** The account is gone and should not be: the next turn creates it. */
        data object Vanished : Outcome

        class Failed(
            val problem: ProvisioningProblem,
        ) : Outcome
    }

    /** Decides again for the one user, with what holds right before the call. */
    private fun prepare(
        service: ScimService,
        account: Account?,
        spId: UUID,
        userId: UUID,
    ): Prepared {
        val standing: UserStanding? = identity.standings(listOf(userId))[userId]
        val step = stepFor(account, standing, federation.isAssigned(spId, userId)) ?: return NothingToDo
        val sends = step == Step.CREATE || step == Step.UPDATE
        val user = if (sends) userOf(service, spId, userId) else null
        val task = Task(userId, step, account, account?.let(::remoteIdOf), standing?.revision ?: account?.revision ?: 0, user)
        return if (sends && user == null) Withheld(task) else task
    }

    /** Null for a user whom the service cannot know. Only our own products take one without an email, by the username. */
    private fun userOf(
        service: ScimService,
        spId: UUID,
        userId: UUID,
    ): ScimUser? {
        val claims = identity.claims(userId, setOf(UserClaim.EMAIL, UserClaim.NAME))
        val email = claims[UserClaim.EMAIL]
        val userName = email ?: if (service.product) identity.loginsOf(userId)?.username else null
        return userName?.let { ScimUser(federation.subjectOf(spId, userId), it, email, claims[UserClaim.NAME]) }
    }

    private fun perform(
        service: ScimService,
        spId: UUID,
        task: Task,
    ): Outcome =
        when (task.step) {
            Step.FORGET -> Outcome.Gone
            Step.CREATE -> create(service, spId, task.userId, checkNotNull(task.user))
            Step.UPDATE -> {
                val id = checkNotNull(task.remoteId)
                if (client.update(service, id, checkNotNull(task.user))) Outcome.Kept(id) else Outcome.Vanished
            }
            Step.DEACTIVATE ->
                if (client.deactivate(service, checkNotNull(task.remoteId))) Outcome.Deactivated else Outcome.Gone
            Step.DELETE -> delete(service, checkNotNull(task.remoteId), wasActive = task.account?.active == true)
        }

    /**
     * An account that is there already is taken over: from here on it follows the user, also when they leave. Never one that is another
     * user's here, whose address this one has now and whose account did not learn of it yet. A username proves no person as a mailbox
     * does, so without an email only the subject tells whose account it is.
     */
    private fun create(
        service: ScimService,
        spId: UUID,
        userId: UUID,
        user: ScimUser,
    ): Outcome {
        client.create(service, user)?.let { return Outcome.Kept(it) }
        val known = if (service.product) client.findBySubject(service, user.externalId) else null
        val id = (known ?: user.email?.let { client.find(service, it) })?.takeUnless { holdsAnother(spId, userId, it) }
        if (id == null) throw ServiceFailure(ProvisioningProblem.CONFLICT, stops = false)
        return if (client.update(service, id, user)) Outcome.Kept(id, linked = true) else Outcome.Vanished
    }

    private fun holdsAnother(
        spId: UUID,
        userId: UUID,
        remoteId: String,
    ): Boolean = transaction.execute { dsl -> accounts.of(dsl, spId).any { it.userId != userId && remoteIdOf(it) == remoteId } }

    private fun delete(
        service: ScimService,
        id: String,
        wasActive: Boolean,
    ): Outcome {
        if (client.delete(service, id)) return Outcome.Gone
        if (wasActive && !client.deactivate(service, id)) return Outcome.Gone
        return Outcome.Failed(ProvisioningProblem.NOT_DELETED)
    }

    /** What happened is noted also when the turn is over meanwhile, unless the address is another one by now. */
    private fun record(
        service: ScimService,
        spId: UUID,
        task: Task,
        outcome: Outcome,
    ) {
        transaction.execute { dsl ->
            val connection = connections.lock(dsl, spId)
            if (connection == null || connection.url != service.url) return@execute
            when (outcome) {
                is Outcome.Kept -> accounts.save(dsl, spId, task.account(outcome.remoteId, active = true))
                Outcome.Deactivated -> accounts.save(dsl, spId, task.account(task.remoteId, active = false))
                Outcome.Vanished -> accounts.save(dsl, spId, task.account(remoteId = null, active = false))
                Outcome.Gone -> accounts.delete(dsl, spId, task.userId)
                is Outcome.Failed -> {
                    val active = task.account?.active == true && outcome.problem != ProvisioningProblem.NOT_DELETED
                    accounts.save(dsl, spId, task.account(task.remoteId, active, outcome.problem))
                    log.info("Step {} of an account failed with {}", task.step, outcome.problem)
                }
            }
            actionOf(task, outcome)?.let {
                audit.recordChange(AuditRecord(Actor.System, it, AuditTarget.user(task.userId), details = mapOf("sp_id" to "$spId")))
            }
        }
    }

    private fun actionOf(
        task: Task,
        outcome: Outcome,
    ): String? =
        when {
            outcome is Outcome.Kept && outcome.linked -> LINKED
            outcome is Outcome.Kept && task.step == Step.CREATE -> CREATED
            outcome is Outcome.Kept && task.account?.active == false -> ACTIVATED
            outcome == Outcome.Deactivated -> DEACTIVATED
            outcome == Outcome.Gone && task.step == Step.DELETE -> DELETED
            outcome is Outcome.Failed && outcome.problem == ProvisioningProblem.NOT_DELETED && task.account?.active == true -> DEACTIVATED
            else -> null
        }

    private fun finish(
        spId: UUID,
        turn: Long,
        progress: Progress,
    ) {
        transaction.execute { dsl ->
            val connection = connections.lock(dsl, spId)?.takeIf { it.awaits(turn) } ?: return@execute
            val now = clock.instant()
            val stopped = progress.stopped
            if (progress.worked) {
                connection.worked()
            } else if (progress.erred) {
                connection.erred(now)
            }
            val next =
                when {
                    stopped != null ->
                        now.plus(connection.failed(stopped.problem, stopped.retryAfter, now)).also {
                            connection.next()
                            if (connection.warn(now)) outbound.announceProblem(dsl, connection)
                            log.info("The sync of {} stops for now with {}", spId, stopped.problem)
                        }
                    progress.left || connection.dirty -> now.also { connection.next() }
                    progress.retry -> now.plus(connection.failed(problem = null, retryAfter = null, now)).also { connection.retry() }
                    else -> {
                        connection.worked()
                        connection.settled(now)
                        null
                    }
                }
            connections.save(dsl, connection)
            next?.let { outbound.announceTurn(dsl, connection, it) }
        }
    }

    private fun serviceOf(
        connection: Connection,
        product: ProductService?,
    ): ScimService {
        val url = checkNotNull(connection.url)
        if (product != null) return ScimService(url, product.token, connection.patches, product = true)
        val sealed = checkNotNull(connection.tokenCiphertext) { "The connection of ${connection.spId} has no token" }
        val token = cipher().decrypt(sealed, FieldContext(TOKEN_FIELD, connection.spId)).decodeToString()
        return ScimService(url, token, connection.patches)
    }

    private fun remoteIdOf(account: Account): String? =
        account.remoteIdCiphertext?.let { cipher().decrypt(it, FieldContext(REMOTE_ID_FIELD, account.userId)).decodeToString() }

    private fun Task.account(
        remoteId: String?,
        active: Boolean,
        problem: ProvisioningProblem? = null,
    ) = Account(
        userId,
        remoteId?.let { cipher().encrypt(it.toByteArray(), FieldContext(REMOTE_ID_FIELD, userId)) },
        active,
        revision,
        problem,
        step.takeIf { problem != null },
        account?.erasedAt,
    )

    private fun cipher() = keys.derivedCipher(DerivedKey.OUTBOUND)
}

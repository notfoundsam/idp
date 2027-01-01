package idp.outbound

import idp.federation.application.FederationService
import idp.federation.application.ProductSp
import idp.federation.application.SpSettings
import idp.identity.application.AccessLinkService
import idp.identity.application.DirectoryService
import idp.identity.application.GroupService
import idp.identity.application.IdentityService
import idp.outbound.application.ConnectionView
import idp.outbound.application.Egress
import idp.outbound.application.OutboundEvents
import idp.outbound.application.OutboundService
import idp.outbound.application.OutboundSync
import idp.outbound.application.ProductService
import idp.outbound.testing.FakeScimServer
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.crypto.KeyHierarchy
import idp.sharedkernel.crypto.adapter.OpenBaoKeyManagementService
import idp.sharedkernel.migration.TenantSchema
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.security.UserRole
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.tenant.TenantTransaction
import idp.sharedkernel.testing.MovableClock
import idp.sharedkernel.testing.TestDatabase
import idp.sharedkernel.testing.TestOpenBao
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Duration
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

val ADMIN = Actor.User(UUID.randomUUID())
const val TOKEN = "service-token"

class RecordingAudit : AuditLog {
    val changes = CopyOnWriteArrayList<AuditRecord>()

    override fun recordChange(record: AuditRecord) {
        changes += record
    }

    override fun recordDenial(record: AuditRecord) = Unit
}

class Due(
    val type: String,
    val spId: UUID,
    val version: Long,
    val at: OffsetDateTime,
)

/** A tenant whose events [run] takes as `worker` would, one after another. */
class Outbound(
    turnSize: Int = 50,
    turnTime: Duration = Duration.ofMinutes(1),
) {
    val database = TestDatabase.migrated()
    val sql = JdbcTemplate(database.owner())
    private val kms = OpenBaoKeyManagementService(TestOpenBao.address, TestOpenBao.TOKEN)
    private val runtime = database.role("worker_runtime")
    private val transaction = TenantTransaction(runtime)
    private val keys = KeyHierarchy(kms, transaction, PlatformTransaction(runtime), Duration.ofMinutes(1))
    private val egress = Egress(proxy = null, allowLocal = true, deployed = false)
    val clock = MovableClock()
    val audit = RecordingAudit()
    val identity = IdentityService(transaction, keys, audit, OutboxPublisher(clock), clock)
    val links = AccessLinkService(transaction, identity, audit, clock)
    val directory = DirectoryService(transaction, keys, audit, OutboxPublisher(clock), identity, clock)
    val groups = GroupService(transaction, audit, clock)
    val federation = FederationService(transaction, keys, audit, identity, clock)
    val service = OutboundService(transaction, keys, audit, OutboxPublisher(clock), federation, egress, clock)

    /** What `worker` answers for each product, by its ID. */
    val products = ConcurrentHashMap<UUID, ProductService>()
    val sync = OutboundSync(transaction, keys, audit, identity, federation, service, products::get, egress, clock, turnSize, turnTime)
    val tenant = database.tenantSchema().let { TenantContext(it, kms.createKey("tenant-${UUID.randomUUID()}")) }

    init {
        sql.update("INSERT INTO platform.tenants (id, name, status) VALUES (?, 'tenant', 'ACTIVE')", tenant.tenantId)
        acting { keys.createTenantKey() }
    }

    fun <T> acting(block: () -> T): T = TenantContext.with(tenant, block)

    fun user(
        email: String,
        name: String? = null,
    ): UUID = acting { identity.invite(email, UserRole.USER, ADMIN).also { id -> name?.let { rename(id, it) } } }

    fun nameless(username: String): UUID = acting { identity.invite(null, UserRole.USER, ADMIN, username = username) }

    fun rename(
        userId: UUID,
        name: String,
    ) = acting { identity.updateProfile(userId, idp.identity.application.ProfileChange(name, null), ADMIN) }

    /** A Service Provider without metadata of its own, so no module but this one is needed for it. */
    fun serviceProvider(): UUID =
        UUID.randomUUID().also {
            sql.update(
                "INSERT INTO ${table("service_providers")} (id, entity_id, name, signing_certificates, authn_requests_signed, " +
                    "name_id_format, signed_part, signature_algorithm, created_at) " +
                    "VALUES (?, ?, 'Wiki', '{}', false, 'PERSISTENT', 'ASSERTION', 'RSA_PSS_SHA256', now())",
                it,
                "https://sp-$it.test/saml",
            )
        }

    fun product(running: Boolean = true): UUID {
        val id = UUID.randomUUID()
        val product = ProductSp(id, "https://$id.test", "Board", "https://$id.test/acs", emptyList(), false, SpSettings(), running)
        acting { federation.syncProducts({ listOf(product) }) { _, _ -> } }
        return acting { federation.serviceProviders() }.single { it.productId == id }.id
    }

    /** The product behind [spId] takes its accounts at [server] from now on. */
    fun takesAccounts(
        spId: UUID,
        server: FakeScimServer,
        token: String = TOKEN,
    ) {
        val id = checkNotNull(acting { federation.serviceProvider(spId) }?.productId)
        products[id] = ProductService(server.url, token)
    }

    fun connect(
        spId: UUID,
        server: FakeScimServer,
        token: String = TOKEN,
    ) = acting { service.connect(spId, server.url, token, ADMIN) }

    /** Connected, checked, on, and in step with [server]. */
    fun connected(
        server: FakeScimServer,
        vararg users: UUID,
    ): UUID {
        val sp = serviceProvider()
        assign(sp, *users)
        connect(sp, server)
        run()
        acting { service.enable(sp, ADMIN) }
        run()
        return sp
    }

    fun assign(
        spId: UUID,
        vararg users: UUID,
    ) = acting { federation.assign(spId, users.toList(), ADMIN) }

    fun unassign(
        spId: UUID,
        vararg users: UUID,
    ) = acting { federation.unassign(spId, users.toList(), ADMIN) }

    fun view(spId: UUID): ConnectionView = acting { checkNotNull(service.connection(spId)) }

    /** The events for `outbound` that wait, whenever they are due. */
    fun due(): List<Due> =
        sql
            .query(
                "SELECT event_type, aggregate_id, aggregate_version, available_at FROM platform.outbox WHERE status = 'PENDING' ORDER BY available_at",
            ) { row, _ ->
                Due(row.getString(1), row.getObject(2, UUID::class.java), row.getLong(3), row.getObject(4, OffsetDateTime::class.java))
            }.filter { it.type in OutboundEvents.CALLING }

    /** Everything that is due now, and what that brings along. */
    fun run(limit: Int = 100) {
        repeat(limit) {
            val event = due().firstOrNull { it.at.toInstant() <= clock.instant().plusSeconds(3) } ?: return
            take(event)
        }
        error("The events do not end")
    }

    fun take(event: Due) {
        sql.update(
            "DELETE FROM platform.outbox WHERE event_type = ? AND aggregate_id = ? AND aggregate_version = ?",
            event.type,
            event.spId,
            event.version,
        )
        deliver(event)
    }

    fun deliver(event: Due) =
        acting {
            if (event.type == OutboundEvents.CHECK_DUE) sync.check(event.spId, event.version) else sync.turn(event.spId, event.version)
        }

    /** What `worker` does at every event of a change. */
    fun changed() {
        acting { service.requestAll() }
        run()
    }

    fun cleanUp() = acting { transaction.execute { dsl -> service.cleanup.delete(dsl, clock.instant().atOffset(ZoneOffset.UTC)) } }

    fun table(name: String) = "\"${TenantSchema(tenant.tenantId).name}\".$name"

    fun provisioned(): List<String> =
        audit.changes
            .map { it.action }
            .filter { it.startsWith("provisioning.account_") }
            .map { it.removePrefix("provisioning.account_") }
}

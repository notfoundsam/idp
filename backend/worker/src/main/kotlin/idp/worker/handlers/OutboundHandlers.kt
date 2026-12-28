package idp.worker.handlers

import idp.outbound.application.OutboundService
import idp.sharedkernel.outbox.EventHandler
import idp.sharedkernel.outbox.EventScope
import idp.sharedkernel.outbox.OutboxEvent
import idp.sharedkernel.tenant.Feature
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.tenant.TenantStatus
import idp.tenancy.application.TenancyService
import java.util.UUID

private val WITH_SCHEMA = setOf(TenantStatus.ACTIVE, TenantStatus.SUSPENDED, TenantStatus.OFFBOARDING)

/** Somebody changed, came, went or was let in, so the services may have to learn of it. Which of them do, the sync finds out. */
class OutboundRequestHandler(
    override val eventType: String,
    private val request: (OutboxEvent) -> Unit,
) : EventHandler {
    override val name: String = "outbound-request:$eventType"
    override val scope: EventScope = EventScope.TENANT

    constructor(eventType: String, outbound: OutboundService) : this(eventType, { outbound.requestAll() })

    override fun handle(event: OutboxEvent) = request(event)
}

/**
 * Calls a service of the tenant, outside any transaction: it answers when it likes. A repeated event does nothing, as the number it
 * carries is gone. A tenant that may not be served now is left alone, and whoever serves it again asks for a sync.
 */
class OutboundCallHandler(
    override val eventType: String,
    private val tenancy: TenancyService,
    private val call: (UUID, Long) -> Unit,
    private val skip: (UUID, Long) -> Unit = { _, _ -> },
) : EventHandler {
    override val name: String = "outbound-call:$eventType"
    override val scope: EventScope = EventScope.PLATFORM

    override fun handle(event: OutboxEvent) {
        val tenant = tenancy.standing(checkNotNull(event.tenantId))
        if (tenant.status !in WITH_SCHEMA) return
        val served = tenant.status == TenantStatus.ACTIVE && tenant.entitlements.has(Feature.OUTBOUND_SCIM)
        TenantContext.with(TenantContext(tenant.id, tenant.kekUri, tenant.entitlements)) {
            (if (served) call else skip)(event.aggregateId, event.aggregateVersion)
        }
    }
}

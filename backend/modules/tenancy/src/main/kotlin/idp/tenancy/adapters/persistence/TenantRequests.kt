package idp.tenancy.adapters.persistence

import idp.db.jooq.platform.tables.TenantRequestApprovals.TENANT_REQUEST_APPROVALS
import idp.db.jooq.platform.tables.TenantRequests.TENANT_REQUESTS
import idp.db.jooq.platform.tables.records.TenantRequestsRecord
import idp.sharedkernel.persistence.VersionedUpdate
import idp.sharedkernel.tenant.Entitlements
import idp.sharedkernel.tenant.Feature
import idp.tenancy.application.ListedCursor
import idp.tenancy.domain.Approval
import idp.tenancy.domain.Creation
import idp.tenancy.domain.EntitlementChange
import idp.tenancy.domain.PendingRequestExists
import idp.tenancy.domain.Reinvite
import idp.tenancy.domain.RequestContact
import idp.tenancy.domain.RequestKind
import idp.tenancy.domain.RequestPayload
import idp.tenancy.domain.RequestStatus
import idp.tenancy.domain.SealedContact
import idp.tenancy.domain.Subdomain
import idp.tenancy.domain.SubdomainTaken
import idp.tenancy.domain.TenantRequest
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.JSONB
import org.jooq.Record
import org.jooq.impl.DSL
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.json.JsonMapper
import java.time.ZoneOffset
import java.util.UUID

private val APPROVALS =
    DSL
        .multiset(
            DSL
                .select(TENANT_REQUEST_APPROVALS.OPERATOR, TENANT_REQUEST_APPROVALS.APPROVED_AT)
                .from(TENANT_REQUEST_APPROVALS)
                .where(TENANT_REQUEST_APPROVALS.REQUEST_ID.eq(TENANT_REQUESTS.ID))
                .orderBy(TENANT_REQUEST_APPROVALS.APPROVED_AT, TENANT_REQUEST_APPROVALS.OPERATOR),
        ).`as`("approvals")

/** `ops_runtime` has no right to the ciphertext, so its reads name every other column. */
private val WITHOUT_CIPHERTEXT: List<Field<*>> =
    TENANT_REQUESTS.fields().filterNot { it == TENANT_REQUESTS.CONTACT_CIPHERTEXT } + APPROVALS

private val OVERRIDES = object : TypeReference<Map<String, Long>>() {}

internal class TenantRequests {
    private val versioned = VersionedUpdate(TENANT_REQUESTS, TENANT_REQUESTS.ID, TENANT_REQUESTS.VERSION)
    private val json = JsonMapper()

    /** A pending request of the same subdomain or the same tenant's entitlements is refused by a partial unique index. */
    fun add(
        dsl: DSLContext,
        request: TenantRequest,
    ) {
        val inserted =
            dsl
                .insertInto(TENANT_REQUESTS)
                .set(TENANT_REQUESTS.ID, request.id)
                .set(TENANT_REQUESTS.KIND, request.kind.name)
                .set(TENANT_REQUESTS.STATUS, request.status.name)
                .set(TENANT_REQUESTS.AUTHOR, request.author)
                .set(TENANT_REQUESTS.VIA_CLI, request.viaCli)
                .set(TENANT_REQUESTS.TENANT_ID, request.tenantId)
                .set(TENANT_REQUESTS.CREATED_AT, request.createdAt.atOffset(ZoneOffset.UTC))
                .set(payloadColumns(request.payload))
                .onConflictDoNothing()
                .execute()
        if (inserted == 1) return
        when (val payload = request.payload) {
            is Creation -> throw SubdomainTaken(payload.subdomain.value)
            is EntitlementChange -> throw PendingRequestExists(checkNotNull(request.tenantId))
            is Reinvite -> error("Request ${request.id} exists already")
        }
    }

    fun find(
        dsl: DSLContext,
        id: UUID,
    ): TenantRequest? = select(dsl, TENANT_REQUESTS.ID.eq(id)).singleOrNull()

    /** Holds the row to the end of the transaction, so a veto, a second delivery and an apply of one request run one after the other. */
    fun lock(
        dsl: DSLContext,
        id: UUID,
    ): TenantRequest? =
        dsl
            .select(WITHOUT_CIPHERTEXT)
            .from(TENANT_REQUESTS)
            .where(TENANT_REQUESTS.ID.eq(id))
            .forUpdate()
            .of(TENANT_REQUESTS)
            .fetchOne(::toRequest)

    fun pendingCreationExists(
        dsl: DSLContext,
        subdomain: Subdomain,
    ): Boolean =
        dsl.fetchExists(
            DSL
                .selectOne()
                .from(TENANT_REQUESTS)
                .where(
                    TENANT_REQUESTS.KIND.eq(RequestKind.CREATE.name),
                    TENANT_REQUESTS.STATUS.eq(RequestStatus.PENDING.name),
                    TENANT_REQUESTS.SUBDOMAIN.eq(subdomain.value),
                ),
        )

    /** Every request in one of [statuses], the newest first. */
    fun list(
        dsl: DSLContext,
        statuses: Collection<RequestStatus>,
    ): List<TenantRequest> = select(dsl, TENANT_REQUESTS.STATUS.`in`(statuses.map { it.name }))

    /** Up to [limit] requests in one of [statuses], the newest first. */
    fun page(
        dsl: DSLContext,
        statuses: Collection<RequestStatus>,
        limit: Int,
        before: ListedCursor?,
    ): List<TenantRequest> {
        val newest =
            DSL
                .select(TENANT_REQUESTS.ID)
                .from(TENANT_REQUESTS)
                .where(
                    listOfNotNull(
                        TENANT_REQUESTS.STATUS.`in`(statuses.map { it.name }),
                        before?.let {
                            DSL
                                .row(TENANT_REQUESTS.CREATED_AT, TENANT_REQUESTS.ID)
                                .lessThan(it.createdAt.atOffset(ZoneOffset.UTC), it.id)
                        },
                    ),
                ).orderBy(TENANT_REQUESTS.CREATED_AT.desc(), TENANT_REQUESTS.ID.desc())
                .limit(limit)
        return select(dsl, TENANT_REQUESTS.ID.`in`(newest))
    }

    /**
     * Stores the request's newest approval, in place of a void earlier one by the same operator. The version moves first, so of two
     * operators approving at once the second fails before its approval is stored.
     */
    fun addApproval(
        dsl: DSLContext,
        request: TenantRequest,
    ): Long {
        val approval = request.approvals.last()
        val version = saveDecision(dsl, request)
        dsl
            .insertInto(TENANT_REQUEST_APPROVALS)
            .set(TENANT_REQUEST_APPROVALS.REQUEST_ID, request.id)
            .set(TENANT_REQUEST_APPROVALS.OPERATOR, approval.operator)
            .set(TENANT_REQUEST_APPROVALS.APPROVED_AT, approval.approvedAt.atOffset(ZoneOffset.UTC))
            .onConflict(TENANT_REQUEST_APPROVALS.REQUEST_ID, TENANT_REQUEST_APPROVALS.OPERATOR)
            .doUpdate()
            .set(TENANT_REQUEST_APPROVALS.APPROVED_AT, approval.approvedAt.atOffset(ZoneOffset.UTC))
            .execute()
        return version
    }

    fun saveDecision(
        dsl: DSLContext,
        request: TenantRequest,
        version: Long = request.version,
    ): Long =
        versioned.execute(
            dsl,
            request.id,
            version,
            mapOf(
                TENANT_REQUESTS.STATUS to request.status.name,
                TENANT_REQUESTS.DECIDED_BY to request.decidedBy,
                TENANT_REQUESTS.DECIDED_AT to request.decidedAt?.atOffset(ZoneOffset.UTC),
                TENANT_REQUESTS.REASON to request.reason,
                TENANT_REQUESTS.TENANT_ID to request.tenantId,
                TENANT_REQUESTS.EFFECTIVE_AT to request.effectiveAt?.atOffset(ZoneOffset.UTC),
            ),
        )

    /** What `worker` writes once a scheduled request applied or failed: its status and why it failed, nothing of the decision. */
    fun saveOutcome(
        dsl: DSLContext,
        request: TenantRequest,
    ): Long =
        versioned.execute(
            dsl,
            request.id,
            request.version,
            mapOf(TENANT_REQUESTS.STATUS to request.status.name, TENANT_REQUESTS.FAILURE to request.failure),
        )

    /** A veto leaves the decision as the last approval wrote it. The reason stays here alone. */
    fun saveVeto(
        dsl: DSLContext,
        request: TenantRequest,
    ): Long =
        versioned.execute(
            dsl,
            request.id,
            request.version,
            mapOf(
                TENANT_REQUESTS.STATUS to request.status.name,
                TENANT_REQUESTS.VETOED_BY to request.vetoedBy,
                TENANT_REQUESTS.VETOED_AT to request.vetoedAt?.atOffset(ZoneOffset.UTC),
                TENANT_REQUESTS.VETO_REASON to request.vetoReason,
            ),
        )

    /** For `worker`, whose grants reach only these columns. */
    fun findContact(
        dsl: DSLContext,
        id: UUID,
    ): RequestContact? = contacts(dsl, TENANT_REQUESTS.ID.eq(id)).singleOrNull()

    fun findCreationContact(
        dsl: DSLContext,
        tenantId: UUID,
    ): RequestContact? =
        contacts(
            dsl,
            TENANT_REQUESTS.TENANT_ID.eq(tenantId),
            TENANT_REQUESTS.KIND.eq(RequestKind.CREATE.name),
            TENANT_REQUESTS.STATUS.eq(RequestStatus.APPROVED.name),
        ).singleOrNull()

    /** Without the version, which `worker` may not move: erasing twice is harmless, and the row stays as history. */
    fun eraseContact(
        dsl: DSLContext,
        id: UUID,
    ) {
        dsl
            .update(TENANT_REQUESTS)
            .setNull(TENANT_REQUESTS.CONTACT_CIPHERTEXT)
            .setNull(TENANT_REQUESTS.CONTACT_DOMAIN)
            .where(TENANT_REQUESTS.ID.eq(id))
            .execute()
    }

    private fun select(
        dsl: DSLContext,
        condition: Condition,
    ): List<TenantRequest> =
        dsl
            .select(WITHOUT_CIPHERTEXT)
            .from(TENANT_REQUESTS)
            .where(condition)
            .orderBy(TENANT_REQUESTS.CREATED_AT.desc(), TENANT_REQUESTS.ID.desc())
            .fetch(::toRequest)

    private fun contacts(
        dsl: DSLContext,
        vararg conditions: Condition,
    ): List<RequestContact> =
        dsl
            .select(
                TENANT_REQUESTS.ID,
                TENANT_REQUESTS.KIND,
                TENANT_REQUESTS.TENANT_ID,
                TENANT_REQUESTS.STATUS,
                TENANT_REQUESTS.CONTACT_CIPHERTEXT,
            ).from(TENANT_REQUESTS)
            .where(*conditions)
            .fetch { row ->
                RequestContact(
                    row.value1()!!,
                    RequestKind.valueOf(row.value2()!!),
                    row.value3(),
                    RequestStatus.valueOf(row.value4()!!),
                    row.value5(),
                )
            }

    private fun payloadColumns(payload: RequestPayload): Map<Field<*>, Any?> =
        when (payload) {
            is Creation ->
                mapOf(
                    TENANT_REQUESTS.COMPANY_NAME to payload.companyName,
                    TENANT_REQUESTS.CUSTOMER_REF to payload.customerRef,
                    TENANT_REQUESTS.SUBDOMAIN to payload.subdomain.value,
                    TENANT_REQUESTS.PLAN to payload.target.plan.name,
                    TENANT_REQUESTS.GRANTS to grants(payload.target),
                    TENANT_REQUESTS.OVERRIDES to overrides(payload.target),
                    TENANT_REQUESTS.PRODUCTS to payload.products.sorted().toTypedArray(),
                ) + contactColumns(payload.contact)
            is EntitlementChange ->
                mapOf(
                    TENANT_REQUESTS.PLAN to payload.to.plan.name,
                    TENANT_REQUESTS.GRANTS to grants(payload.to),
                    TENANT_REQUESTS.OVERRIDES to overrides(payload.to),
                    TENANT_REQUESTS.FROM_PLAN to payload.from.plan.name,
                    TENANT_REQUESTS.FROM_GRANTS to grants(payload.from),
                    TENANT_REQUESTS.FROM_OVERRIDES to overrides(payload.from),
                    TENANT_REQUESTS.PRODUCTS to payload.products.sorted().toTypedArray(),
                    TENANT_REQUESTS.FROM_PRODUCTS to payload.fromProducts.sorted().toTypedArray(),
                )
            is Reinvite -> contactColumns(payload.contact)
        }

    private fun contactColumns(contact: SealedContact): Map<Field<*>, Any?> =
        mapOf(TENANT_REQUESTS.CONTACT_CIPHERTEXT to contact.ciphertext, TENANT_REQUESTS.CONTACT_DOMAIN to contact.domain)

    private fun grants(entitlements: Entitlements): Array<String> =
        entitlements.grants
            .sorted()
            .map(Feature::name)
            .toTypedArray()

    private fun overrides(entitlements: Entitlements): JSONB =
        JSONB.valueOf(json.writeValueAsString(entitlements.overrides.toSortedMap().mapKeys { it.key.name }))

    private fun toRequest(record: Record): TenantRequest {
        val row = record.into(TENANT_REQUESTS)
        val id = row.id!!
        return TenantRequest(
            id,
            row.author!!,
            row.viaCli!!,
            row.tenantId,
            payloadOf(id, row),
            RequestStatus.valueOf(row.status!!),
            row.decidedBy,
            row.decidedAt?.toInstant(),
            row.reason,
            record.get(APPROVALS).map { Approval(it.value1()!!, it.value2()!!.toInstant()) },
            row.createdAt!!.toInstant(),
            row.version!!,
            row.effectiveAt?.toInstant(),
            row.failure,
            row.vetoedBy,
            row.vetoedAt?.toInstant(),
            row.vetoReason,
        )
    }

    /** Only `worker` reads the ciphertext, so the contact read here carries the domain alone. */
    private fun payloadOf(
        id: UUID,
        row: TenantRequestsRecord,
    ): RequestPayload =
        when (RequestKind.valueOf(row.kind!!)) {
            RequestKind.CREATE ->
                Creation(
                    row.companyName!!,
                    row.customerRef,
                    Subdomain.stored(row.subdomain!!),
                    SealedContact(null, row.contactDomain),
                    entitlements(id, row.plan!!, row.grants, row.overrides),
                    products(row.products),
                )
            RequestKind.ENTITLEMENTS ->
                EntitlementChange(
                    entitlements(id, row.fromPlan!!, row.fromGrants, row.fromOverrides),
                    entitlements(id, row.plan!!, row.grants, row.overrides),
                    products(row.fromProducts),
                    products(row.products),
                )
            RequestKind.REINVITE -> Reinvite(SealedContact(null, row.contactDomain))
        }

    private fun products(ids: Array<UUID?>?): Set<UUID> = ids.orEmpty().filterNotNull().toSet()

    private fun entitlements(
        id: UUID,
        plan: String,
        grants: Array<String?>?,
        overrides: JSONB?,
    ): Entitlements =
        Entitlements.stored(
            id,
            plan,
            grants.orEmpty().filterNotNull(),
            overrides?.let { json.readValue(it.data(), OVERRIDES) }.orEmpty(),
        )
}

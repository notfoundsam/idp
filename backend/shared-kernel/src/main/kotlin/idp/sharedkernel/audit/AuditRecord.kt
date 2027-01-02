package idp.sharedkernel.audit

import java.util.UUID

/** [tenantId] files a target that is not a tenant under one in the operator journal. */
data class AuditTarget(
    val type: String,
    val id: UUID,
    val tenantId: UUID? = null,
) {
    companion object {
        const val USER = "user"
        const val TENANT = "tenant"
        const val SERVICE_PROVIDER = "service_provider"
        const val SIGNING_KEY = "signing_key"
        const val GROUP = "group"
        const val DIRECTORY_TOKEN = "directory_token"
        const val USER_IMPORT = "user_import"
        const val TENANT_REQUEST = "tenant_request"
        const val OPERATOR = "operator"
        const val OPERATOR_CHANGE = "operator_change"
        const val CATALOG_PRODUCT = "catalog_product"
        const val CATALOG_CHANGE = "catalog_change"

        fun user(id: UUID) = AuditTarget(USER, id)

        fun tenant(id: UUID) = AuditTarget(TENANT, id)

        fun serviceProvider(id: UUID) = AuditTarget(SERVICE_PROVIDER, id)

        fun directoryToken(id: UUID) = AuditTarget(DIRECTORY_TOKEN, id)

        fun userImport(id: UUID) = AuditTarget(USER_IMPORT, id)

        fun group(id: UUID) = AuditTarget(GROUP, id)

        fun signingKey(id: UUID) = AuditTarget(SIGNING_KEY, id)

        /** A creation request has no tenant until it is approved. */
        fun tenantRequest(
            id: UUID,
            tenantId: UUID?,
        ) = AuditTarget(TENANT_REQUEST, id, tenantId)

        fun operator(id: UUID) = AuditTarget(OPERATOR, id)

        fun operatorChange(id: UUID) = AuditTarget(OPERATOR_CHANGE, id)

        fun catalogProduct(id: UUID) = AuditTarget(CATALOG_PRODUCT, id)

        fun catalogChange(id: UUID) = AuditTarget(CATALOG_CHANGE, id)
    }
}

/**
 * `ip` and `details` outlive the target, so `details` must not carry personal data of anyone but the actor. [reference] is the random one
 * that the page of a refused or failed login showed the user.
 */
data class AuditRecord(
    val actor: Actor,
    val action: String,
    val target: AuditTarget? = null,
    val ip: String? = null,
    val details: Map<String, String> = emptyMap(),
    val reference: String? = null,
)

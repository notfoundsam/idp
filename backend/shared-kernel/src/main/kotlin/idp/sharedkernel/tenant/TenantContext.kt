package idp.sharedkernel.tenant

import idp.sharedkernel.observability.LogFields
import java.util.UUID

class TenantContextRequired : IllegalStateException("No tenant in the current scope")

/**
 * The URI travels here because a tenant role cannot read `platform.tenants`.
 * [entitlements] are bound for a request of `app` and for an import of users in `worker`. Without them a feature check fails closed and a limit check does not run.
 */
data class TenantContext(
    val tenantId: UUID,
    val kekUri: String?,
    val entitlements: Entitlements? = null,
) {
    companion object {
        // A scoped value ends with its block, so a tenant cannot leak into the next request on a pooled thread.
        private val current: ScopedValue<TenantContext> = ScopedValue.newInstance()

        fun currentOrNull(): TenantContext? = if (current.isBound) current.get() else null

        fun current(): TenantContext = currentOrNull() ?: throw TenantContextRequired()

        fun <T> with(
            context: TenantContext,
            block: () -> T,
        ): T =
            LogFields.with(LogFields.TENANT_ID, context.tenantId.toString()) {
                ScopedValue.where(current, context).call(ScopedValue.CallableOp<T, Exception> { block() })
            }
    }
}

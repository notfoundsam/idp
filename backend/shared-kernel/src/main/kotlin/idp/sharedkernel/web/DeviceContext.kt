package idp.sharedkernel.web

import java.util.UUID

/**
 * The device cookie of the request. Its rows are read on the first question and kept for the request, so a request that never
 * asks costs no query. [token] is kept only so that a full login can send the cookie again when it renews the trust. Not a data
 * class: `toString` must not print it.
 */
class DeviceContext(
    val token: String?,
    val tokenHash: ByteArray?,
    lookup: (ByteArray) -> Set<UUID>,
) {
    private val trusted: Set<UUID> by lazy { tokenHash?.let(lookup).orEmpty() }

    /** At least one live row in this tenant. Decides the budget. */
    val knownToTenant: Boolean get() = trusted.isNotEmpty()

    /** The users with a live row. Decides whose counter a guess counts against. */
    val trustedUserIds: Set<UUID> get() = trusted

    fun trustedFor(userId: UUID): Boolean = userId in trusted

    override fun toString(): String = "DeviceContext(${if (tokenHash == null) "unknown" else "***"})"

    companion object {
        /** No cookie, or one we never issued. */
        val UNKNOWN = DeviceContext(null, null) { emptySet() }

        private val current: ScopedValue<DeviceContext> = ScopedValue.newInstance()

        fun currentOrNull(): DeviceContext? = if (current.isBound) current.get() else null

        /** Outside a request, as in `worker`, every device is unknown. */
        fun current(): DeviceContext = currentOrNull() ?: UNKNOWN

        fun <T> with(
            device: DeviceContext,
            block: () -> T,
        ): T = ScopedValue.where(current, device).call(ScopedValue.CallableOp<T, Exception> { block() })
    }
}

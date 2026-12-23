package idp.operators.domain

import java.time.Instant
import java.util.UUID

/** The public key is no secret, so nothing here is encrypted. [attestedCredentialData] is kept as the authenticator sent it. */
internal class OperatorPasskey(
    val id: UUID,
    val operatorId: UUID,
    val credentialId: ByteArray,
    val attestedCredentialData: ByteArray,
    val signCount: Long,
    val backupEligible: Boolean,
    val backedUp: Boolean,
    val label: String?,
    val createdAt: Instant,
    val lastUsedAt: Instant?,
) {
    /** A discoverable credential always sends its handle, so a missing one is a refusal. */
    fun isOwnedBy(handle: ByteArray?): Boolean = handle != null && handle.contentEquals(Operator.userHandle(operatorId))
}

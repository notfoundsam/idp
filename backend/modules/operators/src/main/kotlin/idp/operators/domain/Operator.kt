package idp.operators.domain

import idp.sharedkernel.domain.DomainRuleViolation
import java.nio.ByteBuffer
import java.time.Instant
import java.util.Locale
import java.util.UUID

private const val MAX_NAME_LENGTH = 80
private const val MAX_EMAIL_LENGTH = 254
private const val UUID_BYTES = 16
private val EMAIL = Regex("""[^@\s]+@[^@\s]+""")

/** Approvers read these names beside each other, so a character that hides, reorders or fakes text is refused. */
private val UNPRINTABLE =
    setOf(
        Character.CONTROL,
        Character.FORMAT,
        Character.PRIVATE_USE,
        Character.SURROGATE,
        Character.UNASSIGNED,
        Character.LINE_SEPARATOR,
        Character.PARAGRAPH_SEPARATOR,
    )

class InvalidOperator(
    message: String,
) : DomainRuleViolation(message)

enum class OperatorStatus {
    INVITED,
    ACTIVE,
    REMOVED,
}

enum class AddedVia {
    BREAK_GLASS,
    REQUEST,
}

/** Staff data, not customer data: the address stays readable, so approvers see where an enrolment link goes. */
internal class Operator(
    val id: UUID,
    val displayName: String,
    val email: String,
    val status: OperatorStatus,
    val invitedUntil: Instant?,
    val sessionsValidAfter: Instant,
    val addedBy: String,
    val addedVia: AddedVia,
    val createdAt: Instant,
    val version: Long,
    val approverSince: Instant? = null,
) {
    /** Kept through a re-enrolment, so the cap still counts an approver who enrols again. A removal takes it. */
    val approver: Boolean get() = approverSince != null

    fun hasLiveInvitation(now: Instant): Boolean = status == OperatorStatus.INVITED && invitedUntil!! > now

    /**
     * A session started at [sessionsValidAfter] or before ended when a passkey went, the operator was re-enrolled or removed, or it
     * enrolled.
     */
    fun acceptsSessionFrom(authenticatedAt: Instant): Boolean = status == OperatorStatus.ACTIVE && authenticatedAt > sessionsValidAfter

    /**
     * An approval counts while the session it was made in could still be live, so one made before a re-enrolment, a removal or a
     * removed passkey stays void, even once the operator enrols again. It also counts only while the operator is an approver who
     * became one before it, so one made before the flag was taken stays void once the flag comes back.
     */
    fun countsApprovalAt(approvedAt: Instant): Boolean = acceptsSessionFrom(approvedAt) && approverSince?.let { approvedAt > it } == true

    override fun toString(): String = "Operator($id, $status)"

    companion object {
        fun invited(
            displayName: String,
            email: String,
            addedBy: String,
            addedVia: AddedVia,
            now: Instant,
            invitedUntil: Instant,
        ) = Operator(
            UUID.randomUUID(),
            displayName(displayName),
            email(email),
            OperatorStatus.INVITED,
            invitedUntil,
            now,
            addedBy,
            addedVia,
            now,
            version = 0,
        )

        fun displayName(raw: String): String = printable(raw, "A display name")

        fun label(raw: String): String = printable(raw, "A passkey label")

        /** Lowercased, so one address cannot name two operators by its case. */
        fun email(raw: String): String {
            val value = raw.trim().lowercase(Locale.ROOT)
            if (value.length > MAX_EMAIL_LENGTH || !EMAIL.matches(value) || hasUnprintable(value)) {
                throw InvalidOperator("An email must be a valid address")
            }
            return value
        }

        /** The part after the last `@`, matched exactly, so a subdomain of an allowed domain is another domain. */
        fun emailIn(
            raw: String,
            domains: Set<String>,
        ): Boolean = email(raw).substringAfterLast('@') in domains

        /** WebAuthn forbids personal data here, and a random id has none. */
        fun userHandle(operatorId: UUID): ByteArray =
            ByteBuffer
                .allocate(UUID_BYTES)
                .putLong(operatorId.mostSignificantBits)
                .putLong(operatorId.leastSignificantBits)
                .array()

        private fun printable(
            raw: String,
            what: String,
        ): String {
            val value = raw.trim()
            val length = value.codePointCount(0, value.length)
            if (length == 0 || length > MAX_NAME_LENGTH || hasUnprintable(value)) {
                throw InvalidOperator("$what needs 1 to $MAX_NAME_LENGTH printable characters")
            }
            return value
        }

        private fun hasUnprintable(value: String): Boolean = value.codePoints().anyMatch { Character.getType(it).toByte() in UNPRINTABLE }
    }
}

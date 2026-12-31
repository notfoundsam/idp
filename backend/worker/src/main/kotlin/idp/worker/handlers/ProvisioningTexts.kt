package idp.worker.handlers

import idp.outbound.application.ProvisioningProblem
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

private val MINUTE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

internal fun minuteOf(instant: Instant): String = MINUTE.format(instant.atOffset(ZoneOffset.UTC))

/** Ends the sentence that a mail begins with "it cannot". */
internal fun ProvisioningProblem.reason(): String =
    when (this) {
        ProvisioningProblem.UNREACHABLE -> "it does not answer"
        ProvisioningProblem.TLS -> "its certificate does not hold"
        ProvisioningProblem.NOT_ALLOWED -> "its address lies in a private network"
        ProvisioningProblem.UNAUTHORIZED -> "it does not accept the token"
        ProvisioningProblem.NOT_FOUND -> "nothing answers at the address of its SCIM API"
        ProvisioningProblem.THROTTLED -> "it asks to be called less often"
        ProvisioningProblem.SERVER_ERROR -> "it answers with an error of its own"
        ProvisioningProblem.NOT_SCIM -> "what it answers is not SCIM"
        ProvisioningProblem.REFUSED,
        ProvisioningProblem.CONFLICT,
        ProvisioningProblem.NOT_DELETED,
        -> "it refuses the accounts"
        ProvisioningProblem.NO_EMAIL -> "it knows its users by an email, which one of them lacks"
    }

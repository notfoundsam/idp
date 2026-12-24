package idp.audience.login.application.command

import idp.authentication.application.AuthenticationService
import idp.authentication.application.FlowAccess
import idp.authentication.application.FlowAttempt
import idp.authentication.application.LoginFactor
import idp.authentication.application.TrustedDeviceService
import idp.identity.application.AttemptCounter
import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.domain.DomainRuleViolation
import idp.sharedkernel.web.ClientIp
import idp.sharedkernel.web.DeviceContext
import io.micrometer.core.instrument.MeterRegistry
import java.util.UUID

private const val LOGIN_FAILED = "login.failed"
private const val FACTOR = "factor"

/** No tenant tag: hundreds of tenants would make a series each, and the journal of each tenant already tells them apart. */
private const val FAILURES = "idp.login.failures"

/** The one refusal for a wrong credential, a running delay, an unknown login and a user who may not log in. */
class LoginRejected : DomainRuleViolation("The login data is not valid, or the next attempt has to wait")

internal fun clientIp(): String? = ClientIp.currentOrNull()?.address

/** Commands here run without a transaction: a refusal must keep the attempt it counted, and a hash must hold no connection. */
class LoginAttempts(
    private val authentication: AuthenticationService,
    private val devices: TrustedDeviceService,
    private val audit: AuditLog,
    private val registry: MeterRegistry,
) {
    /** [check] answers null to refuse. */
    fun <T : Any> step(
        flow: FlowAccess,
        factor: LoginFactor,
        check: (FlowAttempt) -> T?,
    ): T {
        val attempt = authentication.claimStep(flow, factor)
        return checked(flow, factor, attempt.userId) { check(attempt) }
    }

    /**
     * The counter of [factor] on the browser's device when that device is trusted for [userId], so that the guesses of others at the
     * user do not delay it. Null for any other device, which counts on the credential as before.
     */
    fun deviceCounter(
        userId: UUID?,
        factor: LoginFactor,
    ): AttemptCounter? {
        val device = DeviceContext.current()
        val hash = device.tokenHash ?: return null
        return userId?.takeIf(device::trustedFor)?.let { devices.attempts(hash, it, factor) }
    }

    /** [check] answers null to refuse. */
    fun <T : Any> enrollment(
        flow: FlowAccess,
        factor: LoginFactor,
        check: (UUID) -> T?,
    ): T {
        val userId = authentication.claimEnrollment(flow, factor)
        return checked(flow, factor, userId) { check(userId) }
    }

    private fun <T : Any> checked(
        flow: FlowAccess,
        factor: LoginFactor,
        userId: UUID?,
        check: () -> T?,
    ): T =
        try {
            check() ?: refuse(factor, userId)
        } finally {
            authentication.releaseStep(flow)
        }

    private fun refuse(
        factor: LoginFactor,
        userId: UUID?,
    ): Nothing {
        audit.recordDenial(
            AuditRecord(Actor.Anonymous, LOGIN_FAILED, userId?.let(AuditTarget::user), clientIp(), mapOf(FACTOR to factor.name)),
        )
        registry.counter(FAILURES, FACTOR, factor.name).increment()
        throw LoginRejected()
    }
}

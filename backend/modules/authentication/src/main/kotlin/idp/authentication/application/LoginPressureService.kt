package idp.authentication.application

import idp.sharedkernel.audit.Actor
import idp.sharedkernel.audit.AuditLog
import idp.sharedkernel.audit.AuditRecord
import idp.sharedkernel.audit.AuditTarget
import idp.sharedkernel.outbox.NewEvent
import idp.sharedkernel.outbox.OutboxPublisher
import idp.sharedkernel.tenant.TenantContext
import idp.sharedkernel.tenant.TenantTransaction
import idp.sharedkernel.throttle.ThrottleBudget
import idp.sharedkernel.throttle.ThrottleSteps
import java.time.Clock

private const val BUDGET = "budget"
private const val STEPS = "steps"

class LoginPressureService(
    private val transaction: TenantTransaction,
    private val audit: AuditLog,
    private val outbox: OutboxPublisher,
    private val clock: Clock = Clock.systemUTC(),
) {
    /**
     * Records that a login budget of the tenant refused, and publishes it for the mail to its admins. Commits on its own, because the
     * refused request has no transaction, and the caller has already made sure this runs once an hour for the tenant.
     */
    fun report(
        budget: ThrottleBudget,
        steps: ThrottleSteps,
    ) {
        val tenantId = TenantContext.current().tenantId
        val alert =
            LoginPressureAlert(
                when (budget) {
                    ThrottleBudget.KNOWN -> LoginPressureAlert.Budget.KNOWN
                    ThrottleBudget.UNKNOWN -> LoginPressureAlert.Budget.UNKNOWN
                },
                when (steps) {
                    ThrottleSteps.NAVIGATION -> LoginPressureAlert.Steps.NAVIGATION
                    ThrottleSteps.CREDENTIAL -> LoginPressureAlert.Steps.CREDENTIAL
                    ThrottleSteps.MAIL -> LoginPressureAlert.Steps.MAIL
                },
                clock.instant(),
            )
        val details = mapOf(BUDGET to budget.wire, STEPS to steps.wire)
        val record = AuditRecord(Actor.System, AuthenticationEvents.LOGIN_PRESSURE, AuditTarget.tenant(tenantId), details = details)
        transaction.executeSeparately { dsl ->
            audit.recordChange(record)
            outbox.publish(dsl, NewEvent(AuthenticationEvents.LOGIN_AGGREGATE, tenantId, 0, AuthenticationEvents.LOGIN_PRESSURE, alert))
        }
    }
}

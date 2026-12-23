package idp.worker.handlers

import idp.operators.application.OperatorEvents
import idp.operators.application.OperatorsService
import idp.sharedkernel.outbox.EventHandler
import idp.sharedkernel.outbox.EventScope
import idp.sharedkernel.outbox.OutboxEvent
import idp.sharedkernel.tenant.PlatformTransaction
import idp.worker.mail.AddressedMail
import idp.worker.mail.MailDispatcher
import idp.worker.mail.MailTemplate
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger(OperatorEnrolmentMailHandler::class.java)
private val securityEvents = LoggerFactory.getLogger("idp.security")

/**
 * The token is issued in the transaction that sends the mail, so a failed send rolls it back and the retry issues a new one. A platform
 * event has no `processed_events`, so a redelivery mails a second link of the same invitation, and enrolling spends both. The operator
 * journal takes no `Actor.System`, so the mail is a security event instead. The token goes in the fragment, as in an invitation.
 */
class OperatorEnrolmentMailHandler(
    private val operators: OperatorsService,
    private val platform: PlatformTransaction,
    private val mail: MailDispatcher,
    private val opsHost: String,
) : EventHandler {
    override val name: String = "operator-enrolment-mail"
    override val eventType: String = OperatorEvents.ENROLMENT_REQUESTED
    override val scope: EventScope = EventScope.PLATFORM

    override fun handle(event: OutboxEvent) {
        platform.execute {
            val enrolment = operators.issueEnrolment(event.aggregateId)
            if (enrolment == null) {
                log.info("Operator {} is not invited any more, no enrolment mail", event.aggregateId)
                return@execute
            }
            val link = "https://$opsHost/enrol#token=${enrolment.token}"
            val variables = mapOf("host" to opsHost, "link" to link)
            mail.send(AddressedMail(enrolment.email, event.aggregateId, MailTemplate.OPERATOR_ENROLMENT, variables))
            securityEvents.info("event=operator.enrolment_mailed operator={}", event.aggregateId)
        }
    }
}

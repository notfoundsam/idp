package idp.worker.mail

import org.slf4j.LoggerFactory
import org.springframework.mail.MailException
import org.springframework.mail.javamail.JavaMailSender
import org.springframework.mail.javamail.MimeMessageHelper
import java.util.UUID

private val log = LoggerFactory.getLogger(MailDispatcher::class.java)

/** Not a data class: variables hold one-time tokens, and a generated `toString` would print them. */
class Mail(
    val userId: UUID,
    val template: MailTemplate,
    val variables: Map<String, String>,
    val address: MailAddress = MailAddress.CURRENT,
)

/**
 * A mail to someone outside every tenant, such as an operator of `ops`, whose address the caller already holds. [recipient] names the
 * recipient in the log, which never holds an address: an operator's id, or `security` for the security address of the environment.
 * Not a data class, for the same reason as [Mail].
 */
class AddressedMail private constructor(
    val address: String,
    val recipient: String,
    val template: MailTemplate,
    val variables: Map<String, String>,
) {
    constructor(
        address: String,
        recipientId: UUID,
        template: MailTemplate,
        variables: Map<String, String>,
    ) : this(address, recipientId.toString(), template, variables)

    companion object {
        const val SECURITY = "security"

        /** To the security address, which belongs to no operator, so it has no id. */
        fun toSecurity(
            address: String,
            template: MailTemplate,
            variables: Map<String, String>,
        ) = AddressedMail(address, SECURITY, template, variables)
    }
}

/** Names only the type of the cause: SMTP errors quote the address, and `OutboxDispatcher` logs what it catches in full. */
class MailNotSent(
    template: MailTemplate,
    recipient: String,
    failure: MailException,
) : RuntimeException("Mail $template for $recipient failed: ${failure.mostSpecificCause.javaClass.simpleName}")

/**
 * Call it from an [idp.sharedkernel.outbox.EventHandler] with `EventScope.TENANT`. A failure rolls back
 * `processed_events`, so the retry sends the mail, and a finished delivery never sends it again. A handler with
 * `EventScope.PLATFORM` sends inside a transaction of its own, which a failure rolls back the same way.
 */
class MailDispatcher(
    private val sender: JavaMailSender,
    private val recipients: MailRecipients,
    private val templates: MailTemplates,
    private val from: String,
) {
    fun send(mail: Mail) {
        val address = recipients.addressOf(mail.userId, mail.address)
        if (address == null) {
            log.info("Mail {} dropped: user {} has no address", mail.template, mail.userId)
            return
        }
        deliver(address, mail.template, mail.variables, "user ${mail.userId}")
    }

    fun send(mail: AddressedMail) {
        deliver(mail.address, mail.template, mail.variables, "recipient ${mail.recipient}")
    }

    private fun deliver(
        address: String,
        template: MailTemplate,
        variables: Map<String, String>,
        recipient: String,
    ) {
        val content = templates.render(template, variables)
        try {
            sender.send { message ->
                MimeMessageHelper(message, true, Charsets.UTF_8.name()).run {
                    setFrom(from)
                    setTo(address)
                    setSubject(content.subject)
                    setText(content.text, content.html)
                }
            }
        } catch (failure: MailException) {
            throw MailNotSent(template, recipient, failure)
        }
        log.info("Mail {} sent to {}", template, recipient)
    }
}

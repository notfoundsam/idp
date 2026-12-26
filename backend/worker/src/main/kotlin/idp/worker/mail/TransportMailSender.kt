package idp.worker.mail

import idp.sharedkernel.mail.MailTransport
import jakarta.mail.Address
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeMessage
import org.springframework.mail.MailSendException
import org.springframework.mail.javamail.JavaMailSenderImpl
import java.io.ByteArrayOutputStream
import java.util.Date

/** Builds messages as the SMTP sender does and hands them to a [MailTransport] instead of a server. */
class TransportMailSender(
    private val transport: MailTransport,
) : JavaMailSenderImpl() {
    override fun doSend(
        mimeMessages: Array<out MimeMessage>,
        originalMessages: Array<out Any>?,
    ) {
        mimeMessages.forEach { message ->
            val bytes = ByteArrayOutputStream()
            message.sentDate = message.sentDate ?: Date()
            message.saveChanges()
            message.writeTo(bytes)
            try {
                transport.send(addresses(message.from).single(), addresses(message.allRecipients), bytes.toByteArray())
            } catch (failure: RuntimeException) {
                throw MailSendException("The mail transport did not take the message", failure)
            }
        }
    }

    private fun addresses(headers: Array<Address>) = headers.map { (it as InternetAddress).address }
}

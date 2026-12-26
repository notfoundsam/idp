package idp.worker.mail

import idp.sharedkernel.mail.MailTransport
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import jakarta.mail.Session
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeMultipart
import java.util.Properties
import java.util.UUID

private const val ADDRESS = "ada@acme.test"
private const val FROM = "no-reply@idp.test"
private const val LINK = "https://acme.idp.test/invite?token=secret-token"

private fun dispatcher(transport: MailTransport) =
    MailDispatcher(TransportMailSender(transport), { _, _ -> ADDRESS }, MailTemplates(), FROM)

private fun invitation(tenant: String = "Acme") =
    Mail(UUID.randomUUID(), MailTemplate.INVITATION, mapOf("tenant" to tenant, "link" to LINK))

private fun parsed(message: ByteArray) = MimeMessage(Session.getInstance(Properties()), message.inputStream())

private fun bodies(content: Any): List<String> =
    when (content) {
        is MimeMultipart -> (0 until content.count).flatMap { bodies(content.getBodyPart(it).content) }
        else -> listOf(content.toString())
    }

class TransportMailSenderTest :
    StringSpec({
        "a mail reaches the transport as one complete message with both bodies" {
            val sent = mutableListOf<ByteArray>()

            dispatcher { _, _, message -> sent += message }.send(invitation("Zoë & 株式会社"))

            val message = parsed(sent.single())
            message.from.map { it.toString() } shouldBe listOf(FROM)
            message.allRecipients.map { it.toString() } shouldBe listOf(ADDRESS)
            message.subject shouldBe "You are invited to Zoë & 株式会社"
            message.sentDate.shouldNotBeNull()
            message.messageID.shouldNotBeNull()
            val (text, html) = bodies(message.content)
            text shouldContain LINK
            html shouldContain "href=\"$LINK\""
        }

        "every byte is ASCII, which any server takes" {
            val sent = mutableListOf<ByteArray>()

            dispatcher { _, _, message -> sent += message }.send(invitation("Zoë & 株式会社"))

            sent.single().filter { it < 0 }.shouldBeEmpty()
        }

        "a value cannot add a recipient through the subject" {
            val sent = mutableListOf<ByteArray>()

            dispatcher { from, to, message ->
                from shouldBe FROM
                to shouldBe listOf(ADDRESS)
                sent += message
            }.send(invitation("Acme\r\nBcc: mallory@evil.test"))

            val message = parsed(sent.single())
            message.allRecipients.map { it.toString() } shouldBe listOf(ADDRESS)
            message.getHeader("Bcc") shouldBe null
        }

        "a failure names the type of its cause and never the address the transport quotes" {
            val failure =
                shouldThrow<MailNotSent> {
                    dispatcher { _, _, _ -> throw IllegalStateException("Address is not verified: $ADDRESS") }.send(invitation())
                }

            failure.message shouldContain "IllegalStateException"
            failure.stackTraceToString() shouldNotContain ADDRESS
        }
    })

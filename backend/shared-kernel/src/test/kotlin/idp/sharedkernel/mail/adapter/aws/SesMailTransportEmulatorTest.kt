package idp.sharedkernel.mail.adapter.aws

import idp.sharedkernel.testing.TestAwsEmulator
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.string.shouldContain
import software.amazon.awssdk.services.sesv2.model.MessageRejectedException

private const val FROM = "no-reply@idp.test"
private const val TO = "ada@acme.test"

/** The emulator verifies no identity, so it takes no message. The refusal shows that it understood the request up to the sender. */
class SesMailTransportEmulatorTest :
    StringSpec({
        "SES refuses a message from an address it has not verified" {
            val transport = SesMailTransport.create("eu-central-1", TestAwsEmulator.endpoint, TestAwsEmulator.credentials)

            val refusal =
                shouldThrow<MessageRejectedException> {
                    transport.send(FROM, listOf(TO), "From: $FROM\r\nTo: $TO\r\nSubject: Hello\r\n\r\nHi\r\n".toByteArray())
                }

            refusal.message shouldContain FROM
        }
    })

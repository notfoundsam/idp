package idp.sharedkernel.mail.adapter.aws

import com.sun.net.httpserver.HttpServer
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import software.amazon.awssdk.core.exception.ApiCallTimeoutException
import software.amazon.awssdk.services.sesv2.model.MessageRejectedException
import tools.jackson.databind.json.JsonMapper
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URI
import java.time.Duration
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

private const val REGION = "eu-central-1"
private const val FROM = "no-reply@idp.test"
private const val TO = "ada@acme.test"
private const val MESSAGE = "From: $FROM\r\nTo: $TO\r\nSubject: Hello\r\n\r\nHi\r\n"

private class Request(
    val method: String,
    val path: String,
    val authorization: String,
    val body: String,
)

/** The endpoint of SES over HTTP, which answers every call with [status] and [answer]. */
private class SesStub(
    private val status: Int = 200,
    private val answer: String = """{"MessageId":"1"}""",
    private val error: String? = null,
) : AutoCloseable {
    val requests = CopyOnWriteArrayList<Request>()

    private val server =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                requests +=
                    Request(
                        exchange.requestMethod,
                        exchange.requestURI.path,
                        exchange.requestHeaders.getFirst("Authorization"),
                        exchange.requestBody.readAllBytes().decodeToString(),
                    )
                error?.let { exchange.responseHeaders.add("x-amzn-ErrorType", it) }
                exchange.responseHeaders.add("Content-Type", "application/json")
                val bytes = answer.toByteArray()
                exchange.sendResponseHeaders(status, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
            start()
        }

    val endpoint = URI("http://127.0.0.1:${server.address.port}")

    override fun close() = server.stop(0)
}

private fun transport(
    endpoint: URI,
    timeout: Duration = Duration.ofSeconds(10),
) = SesMailTransport.create(REGION, endpoint, StaticCredentialsProvider.create(AwsBasicCredentials.create("key", "secret")), timeout)

private fun SesMailTransport.sendHello() = send(FROM, listOf(TO), MESSAGE.toByteArray())

class SesMailTransportTest :
    StringSpec({
        "the message reaches SES byte for byte, signed for the region, from the one address and to the other" {
            SesStub().use { ses ->
                transport(ses.endpoint).sendHello()

                val request = ses.requests.single()
                request.method shouldBe "POST"
                request.path shouldBe "/v2/email/outbound-emails"
                request.authorization shouldContain "/$REGION/ses/aws4_request"
                val body = JsonMapper().readTree(request.body)
                body.at("/FromEmailAddress").asString() shouldBe FROM
                body.at("/Destination/ToAddresses").values().map { it.asString() } shouldBe listOf(TO)
                Base64.getDecoder().decode(body.at("/Content/Raw/Data").asString()).decodeToString() shouldBe MESSAGE
            }
        }

        "a refusal fails after one call" {
            SesStub(400, """{"message":"Email address is not verified."}""", "MessageRejected").use { ses ->
                shouldThrow<MessageRejectedException> { transport(ses.endpoint).sendHello() }

                ses.requests.size shouldBe 1
            }
        }

        "a failure of SES is left to the outbox to retry" {
            SesStub(503, "{}").use { ses ->
                runCatching { transport(ses.endpoint).sendHello() }.isFailure shouldBe true

                ses.requests.size shouldBe 1
            }
        }

        "an endpoint that accepts the connection and stays silent ends the call at the timeout" {
            ServerSocket(0).use { silent ->
                shouldThrow<ApiCallTimeoutException> {
                    transport(URI("http://127.0.0.1:${silent.localPort}"), Duration.ofMillis(500)).sendHello()
                }
            }
        }

        "nothing is sent before a message" {
            SesStub().use { ses ->
                transport(ses.endpoint)

                ses.requests.shouldBeEmpty()
            }
        }
    })

package idp.healthcheck

import com.sun.net.httpserver.HttpServer
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.ServerSocket

class HealthCheckTest :
    FunSpec({
        fun answering(
            status: Int,
            block: (String) -> Unit,
        ) {
            val server = HttpServer.create(InetSocketAddress("localhost", 0), 0)
            server.createContext("/") { exchange ->
                exchange.responseHeaders.add("Location", "/elsewhere")
                exchange.sendResponseHeaders(status, -1)
                exchange.close()
            }
            server.start()
            try {
                block("http://localhost:${server.address.port}/actuator/health/readiness")
            } finally {
                server.stop(0)
            }
        }

        test("only a 200 is healthy") {
            answering(200) { HealthCheck.answersOk(it) shouldBe true }
            listOf(204, 302, 404, 500, 503).forEach { status -> answering(status) { HealthCheck.answersOk(it) shouldBe false } }
        }

        test("a service that does not listen fails the check") {
            val port = ServerSocket(0).use { it.localPort }

            shouldThrow<ConnectException> { HealthCheck.main(arrayOf("http://localhost:$port/")) }
        }
    })

package idp.outbound.adapters.http

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import idp.outbound.application.Egress
import idp.outbound.application.ProvisioningProblem
import idp.sharedkernel.testing.TestCa
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URI
import java.net.UnknownHostException
import java.security.KeyFactory
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Duration
import java.util.Base64
import java.util.concurrent.Executors
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import kotlin.concurrent.thread
import kotlin.time.measureTime
import kotlin.time.toKotlinDuration

private val LOCAL = Egress(proxy = null, allowLocal = true, deployed = false)
private val GUARDED = Egress(proxy = null, allowLocal = false, deployed = false)

private fun HttpServer.serving(handler: (HttpExchange) -> Unit): HttpServer =
    apply {
        executor = Executors.newCachedThreadPool()
        createContext("/") { exchange ->
            handler(exchange)
            exchange.close()
        }
        start()
    }

private fun plainServer(handler: (HttpExchange) -> Unit): HttpServer =
    HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).serving(handler)

private fun tlsServer(
    ca: TestCa,
    name: String,
): HttpServer {
    val (certificate, key) = ca.issue(name)
    val der = Base64.getMimeDecoder().decode(key.lines().filterNot { it.startsWith("-----") }.joinToString(""))
    val store =
        KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setKeyEntry(
                "server",
                KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(der)),
                charArrayOf(),
                arrayOf(CertificateFactory.getInstance("X.509").generateCertificate(certificate.byteInputStream())),
            )
        }
    val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(store, charArrayOf()) }
    val context = SSLContext.getInstance("TLS").apply { init(managers.keyManagers, null, null) }
    return HttpsServer
        .create(InetSocketAddress("127.0.0.1", 0), 0)
        .apply { httpsConfigurator = HttpsConfigurator(context) }
        .serving { it.sendResponseHeaders(204, -1) }
}

class GuardedHttpTest :
    FunSpec({
        fun problemOf(call: () -> Unit) = shouldThrow<ServiceFailure>(call).also { it.stops shouldBe true }.problem

        fun GuardedHttp.get(uri: String) = send("GET", URI(uri), emptyMap(), body = null)

        fun resolving(vararg addresses: String) =
            GuardedHttp(GUARDED, resolve = { addresses.map { address -> InetAddress.getByName(address) } })

        test("a name with a private address among public ones is refused before any connection") {
            val asked = mutableListOf<String>()
            GuardedHttp(GUARDED, resolve = {
                asked += it
                listOf("1.1.1.1", "10.0.0.1").map(InetAddress::getByName)
            }).use { http ->
                problemOf { http.get("https://service.example.com/") } shouldBe ProvisioningProblem.NOT_ALLOWED
            }
            asked shouldContainExactly listOf("service.example.com")
            resolving("169.254.169.254").use {
                problemOf { it.get("https://metadata.example.com/") } shouldBe ProvisioningProblem.NOT_ALLOWED
            }
        }

        test("a name nobody knows is unreachable") {
            GuardedHttp(GUARDED, resolve = { throw UnknownHostException(it) }).use {
                problemOf { it.get("https://missing.example.com/") } shouldBe ProvisioningProblem.UNREACHABLE
            }
        }

        test("a redirect comes back as it is, and nobody follows it") {
            val paths = mutableListOf<String>()
            val server =
                plainServer {
                    paths += it.requestURI.path
                    it.responseHeaders.add("Location", "/elsewhere")
                    it.sendResponseHeaders(302, -1)
                }
            GuardedHttp(LOCAL).use { it.get("http://127.0.0.1:${server.address.port}/start").status shouldBe 302 }
            paths shouldContainExactly listOf("/start")
            server.stop(0)
        }

        test("a body that trickles and one without an end are cut off") {
            val trickling =
                plainServer {
                    it.sendResponseHeaders(200, 0)
                    runCatching {
                        repeat(100) { _ ->
                            it.responseBody.write(1)
                            it.responseBody.flush()
                            Thread.sleep(100)
                        }
                    }
                }
            GuardedHttp(LOCAL, timeout = Duration.ofMillis(500)).use {
                measureTime {
                    problemOf { it.get("http://127.0.0.1:${trickling.address.port}/") } shouldBe ProvisioningProblem.UNREACHABLE
                } shouldBeLessThan Duration.ofSeconds(5).toKotlinDuration()
            }
            trickling.stop(0)

            val endless =
                plainServer {
                    it.sendResponseHeaders(200, 0)
                    runCatching { while (true) it.responseBody.write(ByteArray(8192)) }
                }
            GuardedHttp(LOCAL).use {
                problemOf { it.get("http://127.0.0.1:${endless.address.port}/") } shouldBe ProvisioningProblem.UNREACHABLE
            }
            endless.stop(0)
        }

        test("nobody listening is unreachable") {
            val port = ServerSocket(0).use { it.localPort }
            GuardedHttp(LOCAL).use { problemOf { it.get("http://127.0.0.1:$port/") } shouldBe ProvisioningProblem.UNREACHABLE }
        }

        test("a certificate has to be of a trusted CA and of the name") {
            val ca = TestCa("services")
            val right = tlsServer(ca, "localhost")
            val wrong = tlsServer(ca, "other.example.com")

            GuardedHttp(LOCAL, tls = ca.trust()).use {
                it.get("https://localhost:${right.address.port}/").status shouldBe 204
                problemOf { it.get("https://localhost:${wrong.address.port}/") } shouldBe ProvisioningProblem.TLS
            }
            GuardedHttp(LOCAL, tls = TestCa("others").trust()).use {
                problemOf { it.get("https://localhost:${right.address.port}/") } shouldBe ProvisioningProblem.TLS
            }
            listOf(right, wrong).forEach { it.stop(0) }
        }

        context("through the proxy") {
            /** Answers one `CONNECT` with [status] and keeps its first line. */
            fun proxyAnswering(
                status: String,
                lines: MutableList<String>,
            ): ServerSocket {
                val socket = ServerSocket(0, 0, InetAddress.getByName("127.0.0.1"))
                thread(isDaemon = true) {
                    runCatching {
                        while (true) {
                            socket.accept().use {
                                val reader = it.getInputStream().bufferedReader()
                                lines += reader.readLine()
                                reader.lineSequence().takeWhile(String::isNotEmpty).count()
                                it.getOutputStream().write(
                                    "HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(),
                                )
                                it.getOutputStream().flush()
                            }
                        }
                    }
                }
                return socket
            }

            fun through(proxy: ServerSocket) =
                GuardedHttp(
                    Egress("http://localhost:${proxy.localPort}", allowLocal = false, deployed = true),
                    resolve = { error("the proxy resolves $it") },
                )

            test("the proxy gets the name and not an address, and its refusal is one of the address") {
                val lines = mutableListOf<String>()
                proxyAnswering("407 Proxy Authentication Required", lines).use { proxy ->
                    through(proxy).use {
                        problemOf { it.get("https://service.example.com/scim") } shouldBe ProvisioningProblem.NOT_ALLOWED
                    }
                }
                lines.first() shouldBe "CONNECT service.example.com:443 HTTP/1.1"
            }

            test("a proxy that finds nobody behind the name says unreachable") {
                proxyAnswering("502 Bad Gateway", mutableListOf()).use { proxy ->
                    through(proxy).use { problemOf { it.get("https://service.example.com/scim") } shouldBe ProvisioningProblem.UNREACHABLE }
                }
            }
        }

        test("a deployed profile takes no local addresses, and a proxy needs a host and a port") {
            shouldThrow<IllegalStateException> { Egress(proxy = null, allowLocal = true, deployed = true) }
            shouldThrow<IllegalArgumentException> { Egress("http://proxy", allowLocal = false, deployed = true) }
            Egress(" ", allowLocal = false, deployed = false).proxy shouldBe null
        }
    })

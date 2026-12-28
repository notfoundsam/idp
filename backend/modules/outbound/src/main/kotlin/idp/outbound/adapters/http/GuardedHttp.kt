package idp.outbound.adapters.http

import idp.outbound.application.Egress
import idp.outbound.application.ProvisioningProblem
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.net.UnknownHostException
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpRequest.BodyPublishers
import java.net.http.HttpResponse
import java.net.http.HttpResponse.BodyHandlers
import java.time.Duration
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException

private const val PROXY_REFUSED = 407

/** [stops] tells a fault of the whole service from one of a single account. The message holds nothing of the answer. */
internal class ServiceFailure(
    val problem: ProvisioningProblem,
    val stops: Boolean,
    val retryAfter: Duration? = null,
) : Exception(problem.name)

internal class HttpAnswer(
    val status: Int,
    val body: ByteArray,
    private val headers: Map<String, List<String>>,
) {
    fun header(name: String): String? =
        headers.entries
            .firstOrNull { it.key.equals(name, ignoreCase = true) }
            ?.value
            ?.firstOrNull()
}

/**
 * The only way this system calls an address a user gave. No redirect is followed, since it would lead past the check of the address, and
 * neither a slow nor an endless answer holds the caller longer than [timeout].
 */
internal class GuardedHttp(
    private val egress: Egress,
    private val timeout: Duration = Duration.ofSeconds(15),
    connectTimeout: Duration = Duration.ofSeconds(5),
    private val maxAnswer: Long = 256 * 1024,
    tls: SSLContext? = null,
    private val resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
) : AutoCloseable {
    private val client =
        HttpClient
            .newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(connectTimeout)
            .proxy(Way(egress.proxy))
            .apply { tls?.let(::sslContext) }
            .build()

    /** Never inside a transaction: a service answers when it likes. */
    fun send(
        method: String,
        uri: URI,
        headers: Map<String, String>,
        body: ByteArray?,
    ): HttpAnswer {
        checkAddress(uri.host)
        val request =
            HttpRequest
                .newBuilder(uri)
                .method(method, body?.let(BodyPublishers::ofByteArray) ?: BodyPublishers.noBody())
                .apply { headers.forEach { (name, value) -> header(name, value) } }
                .build()
        val response = exchange(request)
        if (egress.proxy != null && response.statusCode() == PROXY_REFUSED) throw stopping(ProvisioningProblem.NOT_ALLOWED)
        return HttpAnswer(response.statusCode(), response.body(), response.headers().map())
    }

    override fun close() = client.shutdownNow()

    private fun exchange(request: HttpRequest): HttpResponse<ByteArray> {
        val exchange = client.sendAsync(request, BodyHandlers.limiting(BodyHandlers.ofByteArray(), maxAnswer))
        try {
            return exchange.get(timeout.toMillis(), TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            throw stopping(ProvisioningProblem.UNREACHABLE)
        } catch (e: ExecutionException) {
            throw stopping(problemOf(e))
        } finally {
            exchange.cancel(true)
        }
    }

    private fun problemOf(failure: ExecutionException): ProvisioningProblem {
        val causes = generateSequence<Throwable>(failure) { it.cause }.toList()
        return when {
            causes.any { it is SSLException } -> ProvisioningProblem.TLS
            causes.any { it is IOException } -> ProvisioningProblem.UNREACHABLE
            else -> throw failure
        }
    }

    /** Every address, or a name could hide a private one behind a public one. With a proxy the check is the proxy's. */
    private fun checkAddress(host: String) {
        if (egress.proxy != null || egress.allowLocal) return
        val addresses =
            try {
                resolve(host)
            } catch (_: UnknownHostException) {
                throw stopping(ProvisioningProblem.UNREACHABLE)
            }
        if (!addresses.all(InetAddress::isPublic)) throw stopping(ProvisioningProblem.NOT_ALLOWED)
    }

    private fun stopping(problem: ProvisioningProblem) = ServiceFailure(problem, stops = true)

    /** Fixed, so no `https.proxyHost` of the JVM leads around it. The name of the proxy is looked up for each connection. */
    private class Way(
        proxy: URI?,
    ) : ProxySelector() {
        private val proxies =
            listOf(proxy?.let { Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(it.host, it.port)) } ?: Proxy.NO_PROXY)

        override fun select(uri: URI): List<Proxy> = proxies

        override fun connectFailed(
            uri: URI,
            address: SocketAddress,
            failure: IOException,
        ) = Unit
    }
}

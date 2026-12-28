package idp.outbound.adapters.http

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import idp.sharedkernel.testing.TestCa
import java.net.InetSocketAddress
import java.security.KeyFactory
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import java.util.concurrent.Executors
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

internal fun HttpServer.serving(handler: (HttpExchange) -> Unit): HttpServer =
    apply {
        executor = Executors.newCachedThreadPool()
        createContext("/") { exchange ->
            handler(exchange)
            exchange.close()
        }
        start()
    }

internal fun plainServer(handler: (HttpExchange) -> Unit): HttpServer =
    HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).serving(handler)

/** Serves a certificate of [ca] for [name]. On every address where a container has to reach it. */
internal fun tlsServer(
    ca: TestCa,
    name: String,
    address: String = "127.0.0.1",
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
        .create(InetSocketAddress(address, 0), 0)
        .apply { httpsConfigurator = HttpsConfigurator(context) }
        .serving { it.sendResponseHeaders(204, -1) }
}

package idp.sharedkernel.testing

import com.sun.net.httpserver.HttpServer
import io.opentelemetry.proto.collector.metrics.v1.ExportMetricsServiceRequest
import io.opentelemetry.proto.metrics.v1.Metric
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

/** The metrics endpoint of a collector on the host, keeping what the services export. */
class OtlpMetricsReceiver : AutoCloseable {
    private val received = CopyOnWriteArrayList<Metric>()

    private val server =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/v1/metrics") { exchange ->
                ExportMetricsServiceRequest
                    .parseFrom(exchange.requestBody.readAllBytes())
                    .resourceMetricsList
                    .flatMap { it.scopeMetricsList }
                    .flatMap { it.metricsList }
                    .let(received::addAll)
                exchange.sendResponseHeaders(200, -1)
                exchange.close()
            }
            start()
        }

    /** Points a service at this receiver and exports every second. */
    val arguments =
        OTLP_EXPORT.filterNot { it.startsWith("--management.otlp.metrics.export.url=") }.toTypedArray() +
            arrayOf(
                "--management.otlp.metrics.export.url=http://127.0.0.1:${server.address.port}/v1/metrics",
                "--management.otlp.metrics.export.step=1s",
            )

    fun metrics(): List<Metric> = received.toList()

    override fun close() = server.stop(0)
}

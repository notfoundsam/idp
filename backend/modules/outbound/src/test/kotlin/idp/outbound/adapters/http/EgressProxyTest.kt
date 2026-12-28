package idp.outbound.adapters.http

import idp.outbound.application.Egress
import idp.outbound.application.ProvisioningProblem
import idp.sharedkernel.testing.TestCa
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.images.builder.ImageFromDockerfile
import java.net.URI
import java.nio.file.Path

private const val PORT = 4750
private const val SERVICE = "service.example.com"

/** Names for addresses that a URL of a service may not spell out. */
private val SIX = mapOf("loop.example.com" to "::1", "local.example.com" to "fd00::1", "mapped.example.com" to "::ffff:10.0.0.1")

/** `infra/egress-proxy` with a read-only root as in ECS, where [SERVICE] is a private address, that of the host of the test. */
private fun proxy(vararg command: String): GenericContainer<*> =
    GenericContainer(ImageFromDockerfile().withFileFromPath(".", Path.of(System.getProperty("idp.egressProxy.dir"))))
        .withExposedPorts(PORT)
        .withExtraHost(SERVICE, "host-gateway")
        .apply { SIX.forEach { (name, address) -> withExtraHost(name, address) } }
        .withCreateContainerCmdModifier { it.hostConfig?.withReadonlyRootfs(true) }
        .waitingFor(Wait.forLogMessage(".*Self-connection detection initialized.*", 1))
        .apply { if (command.isNotEmpty()) withCommand(*command) }
        .also { it.start() }

private fun GenericContainer<*>.egress() = Egress("http://$host:${getMappedPort(PORT)}", allowLocal = false, deployed = true)

class EgressProxyTest :
    FunSpec({
        fun GuardedHttp.get(uri: String) = send("GET", URI(uri), mapOf("Authorization" to "Bearer secret-token"), body = null)

        fun GuardedHttp.problem(uri: String) = shouldThrow<ServiceFailure> { get(uri) }.problem

        test("the proxy of the environments refuses every address that is not public, however it is written, and logs the host alone") {
            proxy().use { proxy ->
                GuardedHttp(proxy.egress()).use { http ->
                    listOf(
                        SERVICE,
                        "10.0.0.1",
                        "169.254.169.254",
                        "169.254.170.2",
                        "100.64.0.1",
                        "127.0.0.1",
                        "localhost",
                        *SIX.keys.toTypedArray(),
                    ).forEach { http.problem("https://$it/scim/v2/Users?filter=ada") shouldBe ProvisioningProblem.NOT_ALLOWED }
                    http.problem("https://missing.invalid/scim") shouldBe ProvisioningProblem.UNREACHABLE
                }
                proxy.logs shouldContain "\"requested_host\":\"$SERVICE:443\""
                listOf("secret-token", "filter", "/scim").forEach { proxy.logs shouldNotContain it }
            }
        }

        test("through the proxy the certificate is still checked by worker, end to end") {
            val ca = TestCa("services")
            val service = tlsServer(ca, SERVICE, address = "0.0.0.0")
            val url = "https://$SERVICE:${service.address.port}/scim"
            // The service of the test is on a private address, which only this flag lets through.
            proxy("--listen-ip", "0.0.0.0", "--listen-port", "$PORT", "--unsafe-allow-private-ranges").use { proxy ->
                GuardedHttp(proxy.egress(), tls = ca.trust()).use { it.get(url).status shouldBe 204 }
                GuardedHttp(proxy.egress(), tls = TestCa("others").trust()).use { it.problem(url) shouldBe ProvisioningProblem.TLS }
            }
            service.stop(0)
        }
    })

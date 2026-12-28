package idp.outbound.application

import java.net.URI

/**
 * The way out of the network. [proxy] resolves every name itself and connects to public addresses alone. Without one the address is
 * checked here, and the name could answer otherwise a moment later, so only a local environment goes without. [allowLocal] takes plain
 * HTTP and private addresses, for the services of a local environment and of the tests.
 */
class Egress(
    proxy: String?,
    val allowLocal: Boolean,
    deployed: Boolean,
) {
    internal val proxy: URI? = proxy?.takeIf { it.isNotBlank() }?.let(URI::create)

    init {
        require(this.proxy == null || (this.proxy.host != null && this.proxy.port > 0)) { "The egress proxy needs a host and a port" }
        check(!(deployed && allowLocal)) { "Local addresses are refused as services in a deployed profile" }
    }
}

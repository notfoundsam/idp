package idp.outbound.adapters.http

import java.net.Inet4Address
import java.net.InetAddress

/** The special-purpose registries of IANA: private, shared, loopback, link-local with the metadata service, documentation, reserved. */
private val NOT_PUBLIC =
    listOf(
        "0.0.0.0/8",
        "10.0.0.0/8",
        "100.64.0.0/10",
        "127.0.0.0/8",
        "169.254.0.0/16",
        "172.16.0.0/12",
        "192.0.0.0/24",
        "192.0.2.0/24",
        "192.88.99.0/24",
        "192.168.0.0/16",
        "198.18.0.0/15",
        "198.51.100.0/24",
        "203.0.113.0/24",
        "224.0.0.0/3",
        // Of the one block of global unicast: Teredo and the other special ones, documentation, and 6to4, which holds an IPv4 address.
        "2001::/23",
        "2001:db8::/32",
        "2002::/16",
        "3fff::/20",
    ).map(::Range)

private val GLOBAL_UNICAST = Range("2000::/3")

private class Range(
    cidr: String,
) {
    private val network = InetAddress.getByName(cidr.substringBefore('/')).address
    private val bits = cidr.substringAfter('/').toInt()

    operator fun contains(address: ByteArray): Boolean =
        address.size == network.size &&
            (0 until bits).all { bit ->
                val mask = 0x80 shr (bit % Byte.SIZE_BITS)
                val index = bit / Byte.SIZE_BITS
                (address[index].toInt() and mask) == (network[index].toInt() and mask)
            }
}

/** Java reads an IPv4 address mapped into IPv6 as the IPv4 one, so it needs no rule. */
internal fun InetAddress.isPublic(): Boolean = (this is Inet4Address || address in GLOBAL_UNICAST) && NOT_PUBLIC.none { address in it }

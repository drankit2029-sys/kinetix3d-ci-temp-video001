// Kinetix3D Studio - ui-studio - TASK-062B WS-1: strict local-network address guard for P2P sockets.

package com.kinetix3d.ui.sync

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * TASK-062B WS-1: strict local-network address policy shared by TCP sockets and NSD discovery.
 *
 * Allowed: loopback, RFC 1918 IPv4 site-local, link-local (169.254/16 and fe80::/10) and IPv6
 * unique-local fc00::/7. Rejected: unspecified, multicast, public internet addresses and the
 * deprecated IPv6 site-local fec0::/10 range. IPv4-mapped IPv6 values are judged by their IPv4 part.
 */
object LanAddressPolicy {
    private const val IPV6_BYTES = 16
    private const val IPV4_MAPPED_PREFIX_BYTES = 12
    private const val IPV6_UNIQUE_LOCAL_MASK = 0xFE
    private const val IPV6_UNIQUE_LOCAL_PREFIX = 0xFC
    private const val IPV4_OCTETS = 4
    private const val IPV4_MAX_OCTET = 255

    /** True only for loopback, RFC 1918, link-local and IPv6 unique-local addresses. */
    fun isAllowedLanAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isMulticastAddress) return false
        if (address is Inet6Address && isIpv4Mapped(address.address)) {
            val ipv4 = InetAddress.getByAddress(address.address.copyOfRange(IPV4_MAPPED_PREFIX_BYTES, IPV6_BYTES))
            return isAllowedLanAddress(ipv4)
        }
        if (address.isLoopbackAddress) return true
        if (address is Inet4Address) return address.isSiteLocalAddress || address.isLinkLocalAddress
        if (address is Inet6Address) return address.isLinkLocalAddress || isIpv6UniqueLocal(address)
        return false
    }

    /** True when [address] is an IPv6 unique-local address in fc00::/7. */
    fun isIpv6UniqueLocal(address: InetAddress): Boolean {
        if (address !is Inet6Address) return false
        val bytes = address.address
        return bytes.size == IPV6_BYTES &&
            (bytes[0].toInt() and IPV6_UNIQUE_LOCAL_MASK) == IPV6_UNIQUE_LOCAL_PREFIX
    }

    /** Returns [address] when it passes [isAllowedLanAddress], else throws [SecurityException]. */
    fun requireAllowedLanAddress(
        address: InetAddress,
        context: String = "LAN socket",
    ): InetAddress {
        if (!isAllowedLanAddress(address)) {
            throw SecurityException("$context rejected non-LAN address: ${address.hostAddress}")
        }
        return address
    }

    /** Parses a strictly numeric IPv4/IPv6 literal without DNS and applies [isAllowedLanAddress]. */
    fun isAllowedLanHostLiteral(host: String): Boolean {
        val literal = host.trim().removeSurrounding("[", "]")
        if (literal.isEmpty()) return false
        val address =
            if (isStrictIpv4Literal(literal)) {
                parseIpv4Literal(literal)
            } else if (':' in literal) {
                runCatching { InetAddress.getByName(literal) }.getOrNull()
            } else {
                null
            }
        return address != null && isAllowedLanAddress(address)
    }

    private fun isIpv4Mapped(bytes: ByteArray): Boolean {
        if (bytes.size != IPV6_BYTES) return false
        if (bytes.take(IPV4_MAPPED_PREFIX_BYTES - 2).any { it != 0.toByte() }) return false
        return bytes[10] == 0xFF.toByte() && bytes[11] == 0xFF.toByte()
    }

    private fun isStrictIpv4Literal(value: String): Boolean {
        val parts = value.split('.')
        if (parts.size != IPV4_OCTETS) return false
        return parts.all { part -> part.isNotEmpty() && part.all { char -> char in '0'..'9' } }
    }

    private fun parseIpv4Literal(value: String): InetAddress? {
        val octets = value.split('.').map { part -> part.toIntOrNull() ?: return null }
        if (octets.any { octet -> octet !in 0..IPV4_MAX_OCTET }) return null
        return InetAddress.getByAddress(octets.map { octet -> octet.toByte() }.toByteArray())
    }
}

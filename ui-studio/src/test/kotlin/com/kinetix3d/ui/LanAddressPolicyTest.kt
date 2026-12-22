package com.kinetix3d.ui

import com.kinetix3d.ui.sync.LanAddressPolicy
import org.junit.Test
import java.net.InetAddress
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** TASK-062B WS-2: LanAddressPolicy local-network guard tests (contract from WS-1). */
class LanAddressPolicyTest {
    private fun address(literal: String): InetAddress = InetAddress.getByName(literal)

    @Test
    fun `loopback ipv4 and ipv6 are allowed`() {
        assertTrue(LanAddressPolicy.isAllowedLanAddress(address("127.0.0.1")))
        assertTrue(LanAddressPolicy.isAllowedLanAddress(address("::1")))
    }

    @Test
    fun `rfc1918 ipv4 ranges are allowed`() {
        listOf("10.0.0.1", "172.16.5.4", "192.168.1.42").forEach { literal ->
            assertTrue(LanAddressPolicy.isAllowedLanAddress(address(literal)), literal)
        }
    }

    @Test
    fun `link local ipv4 and ipv6 are allowed`() {
        assertTrue(LanAddressPolicy.isAllowedLanAddress(address("169.254.1.2")))
        assertTrue(LanAddressPolicy.isAllowedLanAddress(address("fe80::1")))
    }

    @Test
    fun `ipv6 unique local addresses are allowed`() {
        assertTrue(LanAddressPolicy.isAllowedLanAddress(address("fc00::1")))
        assertTrue(LanAddressPolicy.isAllowedLanAddress(address("fd12:3456:789a::1")))
        assertTrue(LanAddressPolicy.isIpv6UniqueLocal(address("fd12:3456:789a::1")))
    }

    @Test
    fun `public ipv4 addresses are rejected`() {
        listOf("8.8.8.8", "1.1.1.1", "93.184.216.34").forEach { literal ->
            assertFalse(LanAddressPolicy.isAllowedLanAddress(address(literal)), literal)
        }
    }

    @Test
    fun `public ipv6 and deprecated site local are rejected`() {
        listOf("2001:4860:4860::8888", "2606:4700:4700::1111", "fec0::1").forEach { literal ->
            assertFalse(LanAddressPolicy.isAllowedLanAddress(address(literal)), literal)
        }
    }

    @Test
    fun `unspecified and multicast addresses are rejected`() {
        listOf("0.0.0.0", "::", "224.0.0.1", "ff02::1").forEach { literal ->
            assertFalse(LanAddressPolicy.isAllowedLanAddress(address(literal)), literal)
        }
    }

    @Test
    fun `ipv4 mapped ipv6 follows the embedded ipv4 rules`() {
        assertFalse(LanAddressPolicy.isAllowedLanAddress(address("::ffff:8.8.8.8")))
        assertTrue(LanAddressPolicy.isAllowedLanAddress(address("::ffff:192.168.1.5")))
    }

    @Test
    fun `require allowed lan address throws security exception for public hosts`() {
        val failure =
            assertFailsWith<SecurityException> {
                LanAddressPolicy.requireAllowedLanAddress(address("8.8.8.8"), "unit test")
            }
        assertTrue(failure.message.orEmpty().contains("8.8.8.8"))
        assertEquals(
            address("192.168.1.5"),
            LanAddressPolicy.requireAllowedLanAddress(address("192.168.1.5")),
        )
    }

    @Test
    fun `host literals reject hostnames and public addresses without dns lookup`() {
        assertFalse(LanAddressPolicy.isAllowedLanHostLiteral("example.com"))
        assertFalse(LanAddressPolicy.isAllowedLanHostLiteral("8.8.8.8"))
        assertFalse(LanAddressPolicy.isAllowedLanHostLiteral("2001:4860:4860::8888"))
        assertTrue(LanAddressPolicy.isAllowedLanHostLiteral("192.168.1.5"))
        assertTrue(LanAddressPolicy.isAllowedLanHostLiteral("::1"))
    }
}

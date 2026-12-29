package dev.mailflow.m3

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException

class LocalServerAccessTest {
    private fun origin(host: String) = serverOrigin("https://$host", debug = false)
    private fun ip(value: String) = InetAddress.getByName(value)

    @Test fun oldSdkAndExistingPermissionSkipLookup() = runBlocking {
        val calls = mutableListOf<String>()
        val lookup: (String) -> List<InetAddress> = { host ->
            calls += host
            listOf(ip("192.168.1.10"))
        }

        assertFalse(needsLocalServerPermission(origin("nas.example"), 36, false, lookup))
        assertFalse(needsLocalServerPermission(origin("printer.local"), 36, false, lookup))
        assertFalse(needsLocalServerPermission(origin("nas.example"), 37, true, lookup))
        assertFalse(needsLocalServerPermission(origin("printer.local"), 37, true, lookup))
        assertTrue(calls.isEmpty())
    }

    @Test fun localSuffixesShortCircuitBeforeLookup() = runBlocking {
        val calls = mutableListOf<String>()
        val lookup: (String) -> List<InetAddress> = { host ->
            calls += host
            listOf(ip("192.168.1.10"))
        }

        for (url in listOf(
            "https://printer.local",
            "https://printer.local:8443",
            "https://printer.local.",
            "https://PRINTER.LOCAL.:8443"
        )) {
            val server = serverOrigin(url, debug = false)
            assertTrue(server, needsLocalServerPermission(server, 37, false, lookup))
        }
        assertTrue(calls.isEmpty())
    }

    @Test fun similarSuffixIsResolvedNormally() = runBlocking {
        val host = "device.local.example"
        val calls = mutableListOf<String>()
        val required = needsLocalServerPermission(origin(host), 37, false) {
            calls += it
            listOf(ip("192.168.1.30"))
        }

        assertTrue(required)
        assertEquals(listOf(host), calls)
    }

    @Test fun privateAndLinkLocalRangesNeedPermission() = runBlocking {
        val addresses = listOf(
            "10.0.0.1",
            "172.16.0.1",
            "172.31.255.255",
            "192.168.0.1",
            "169.254.0.1",
            "169.254.255.254",
            "fe80::1",
            "febf:ffff:ffff:ffff:ffff:ffff:ffff:ffff",
            "fc00::1",
            "fdff:ffff:ffff:ffff:ffff:ffff:ffff:ffff"
        )

        for (address in addresses) {
            var seen: String? = null
            val required = needsLocalServerPermission(origin("nas.example"), 37, false) {
                seen = it
                listOf(ip(address))
            }

            assertTrue("$address must require local permission", required)
            assertEquals("nas.example", seen)
        }
    }

    @Test fun loopbackAndPublicAddressesDoNotNeedPermission() = runBlocking {
        val addresses = listOf(
            "127.0.0.1",
            "127.255.255.254",
            "::1",
            "8.8.8.8",
            "1.1.1.1",
            "100.64.0.1",
            "169.253.255.255",
            "169.255.0.1",
            "172.15.255.255",
            "172.32.0.1",
            "192.167.255.255",
            "192.169.0.1",
            "2001:4860:4860::8888"
        )

        for (address in addresses) {
            var seen: String? = null
            val required = needsLocalServerPermission(origin("nas.example"), 37, false) {
                seen = it
                listOf(ip(address))
            }

            assertFalse("$address must not require local permission", required)
            assertEquals("nas.example", seen)
        }
    }

    @Test fun mixedAnswersNeedPermissionIfAnyAddressIsLocal() = runBlocking {
        val mixedV4 = listOf(ip("8.8.8.8"), ip("192.168.1.20"))
        assertTrue(needsLocalServerPermission(origin("mixed.example"), 37, false) { mixedV4 })

        val mixedV6 = listOf(ip("2001:4860:4860::8888"), ip("fd12:3456::1"))
        assertTrue(needsLocalServerPermission(origin("mixed.example"), 37, false) { mixedV6 })

        val loopbackAndPublic = listOf(ip("127.0.0.1"), ip("8.8.8.8"), ip("::1"))
        assertFalse(needsLocalServerPermission(origin("mixed.example"), 37, false) { loopbackAndPublic })
    }

    @Test fun splitDnsIsReevaluatedOnEveryCall() = runBlocking {
        val calls = mutableListOf<String>()
        val answers = listOf(
            listOf(ip("8.8.8.8")),
            listOf(ip("10.20.30.40")),
            listOf(ip("2001:4860:4860::8888"))
        )
        var next = 0
        val lookup: (String) -> List<InetAddress> = {
            calls += it
            answers[next++]
        }
        val server = serverOrigin("https://mail.example:8443/api", debug = false)

        assertFalse(needsLocalServerPermission(server, 37, false, lookup))
        assertTrue(needsLocalServerPermission(server, 37, false, lookup))
        assertFalse(needsLocalServerPermission(server, 37, false, lookup))
        assertEquals(listOf("mail.example", "mail.example", "mail.example"), calls)
    }

    @Test fun lookupReceivesCanonicalIpv6HostnameWithoutBrackets() = runBlocking {
        val calls = mutableListOf<String>()
        val server = serverOrigin("https://[fd00::10]:8443", debug = false)
        val required = needsLocalServerPermission(server, 37, false) {
            calls += it
            listOf(ip("fd00::10"))
        }

        assertTrue(required)
        assertEquals(listOf("fd00::10"), calls)
    }

    @Test fun lookupFailurePropagatesUnknownHostException() = runBlocking {
        val calls = mutableListOf<String>()
        try {
            needsLocalServerPermission(origin("missing.example"), 37, false) {
                calls += it
                throw UnknownHostException("missing.example")
            }
            fail("UnknownHostException must propagate")
        } catch (e: UnknownHostException) {
            assertEquals("missing.example", e.message)
        }
        assertEquals(listOf("missing.example"), calls)
    }
}

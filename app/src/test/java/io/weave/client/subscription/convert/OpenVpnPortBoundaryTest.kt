package io.weave.client.subscription.convert

import org.junit.Assert.*
import org.junit.Test

class OpenVpnPortBoundaryTest {
    private val certs = "<ca>\n-----BEGIN CERTIFICATE-----\nQUJD\n-----END CERTIFICATE-----\n</ca>\n" +
        "<cert>\n-----BEGIN CERTIFICATE-----\nQUJD\n-----END CERTIFICATE-----\n</cert>\n" +
        "<key>\n-----BEGIN PRIVATE KEY-----\nQUJD\n-----END PRIVATE KEY-----\n</key>\n"
    private fun read(lines: String) = OpenVpnReader.read("client\ndev tun\n$lines\n$certs")
    @Test fun explicitUnreadableRemotePortNeverUsesAnotherPort() {
        for (bad in listOf("not-a-port", "2147483648", "https", "\"\"", "65536", "0", "-1")) {
            val e = assertThrows(bad, NodeRejected::class.java) { read("port 443\nremote vpn.example $bad udp") }
            assertEquals(SkipReason.INCOMPLETE, e.reason)
        }
    }
    @Test fun missingOrUnreadableDefaultDirectiveDoesNotBecome1194() {
        for (bad in listOf("port bogus", "port", "rport https", "rport", "port 2147483648")) {
            val e = assertThrows(bad, NodeRejected::class.java) { read("$bad\nremote vpn.example") }
            assertEquals(SkipReason.INCOMPLETE, e.reason)
        }
    }
    @Test fun laterRemotePortDirectiveIsTheEffectiveDefault() {
        assertEquals(443, read("port 1234\nrport 443\nremote vpn.example").nodes.single()["port"])
        assertEquals(1234, read("rport 443\nport 1234\nremote vpn.example").nodes.single()["port"])
        assertEquals(9443, read("port 1\nrport 2\nport 9443\nremote vpn.example").nodes.single()["port"])
    }
    @Test fun malformedRemoteDoesNotConsumeTheOtherwiseValidSameHost() {
        val result = read("remote vpn.example bogus\nremote vpn.example\nremote other.example 443 tcp-client")
        assertEquals(listOf(1194,443), result.nodes.map{it["port"]})
        assertEquals(listOf("vpn.example","other.example"), result.nodes.map{it["server"]})
        assertEquals(listOf(SkipReason.INCOMPLETE), result.skipped.map{it.reason})
    }
    @Test fun ordinaryDefaultAndExplicitNumericDeduplicationRemain() {
        assertEquals(1194, read("remote vpn.example").nodes.single()["port"])
        assertEquals(443, read("port 1194\nremote vpn.example 443").nodes.single()["port"])
        assertEquals(443, read("remote vpn.example 00443\nremote vpn.example 443").nodes.single()["port"])
        assertEquals(443, read("rport 443\nremote vpn.example").nodes.single()["port"])
    }
}

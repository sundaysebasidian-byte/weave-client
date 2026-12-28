package io.weave.client.subscription.convert

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenVpnReaderTest {
    private val certificates = "<ca>\nreadable dump\n-----BEGIN CERTIFICATE-----\nQUJD\n-----END CERTIFICATE-----\n</ca>\n" +
        "<cert>\n-----BEGIN CERTIFICATE-----\nQUJD\n-----END CERTIFICATE-----\n</cert>\n<key>\n-----BEGIN PRIVATE KEY-----\nQUJD\n-----END PRIVATE KEY-----\n</key>\n"
    private fun profile(options: String, blocks: String = certificates) = "client\ndev tun\nremote vpn.example 1194 udp\n$options\n$blocks"
    private fun node(options: String, blocks: String = certificates) = OpenVpnReader.read(profile(options, blocks)).nodes.single()
    private fun refusedText(text: String) = assertThrows(text, NodeRejected::class.java) { OpenVpnReader.read(text) }.reason
    private fun refused(options: String, blocks: String = certificates) = refusedText(profile(options, blocks))

    @Test fun onlyClientProfilesAreRecognized() {
        assertTrue(OpenVpnReader.matches(profile("")))
        assertFalse(OpenVpnReader.matches("port 1194\nserver 10.8.0.0 255.255.255.0\ndev tun"))
        assertFalse(OpenVpnReader.matches("proxies:\n  - {name: remote a}"))
    }

    @Test fun defaultsAreThoseOfOpenVpn() {
        val node = node("")
        assertEquals("SHA1", node["auth"])
        assertEquals(listOf("AES-256-GCM", "AES-128-GCM", "CHACHA20-POLY1305"), node["data-ciphers"])
        assertTrue(node["ca"].toString().startsWith("-----BEGIN CERTIFICATE-----\nQUJD"))
        assertFalse("comp-lzo" in node)
        assertEquals("AES-128-CBC", node("cipher AES-128-CBC")["cipher"])
        assertEquals(listOf("AES-256-GCM"), node("data-ciphers ?AES-256-GCM:BF-CBC")["data-ciphers"])
    }

    @Test fun everyRemoteBecomesANode() {
        val text = "client\ndev tun\nproto udp\nport 1200\nremote a.example\nremote b.example 443 tcp-client\nremote a.example\n$certificates"
        val nodes = OpenVpnReader.read(text).nodes
        assertEquals(listOf("OpenVPN 1", "OpenVPN 2"), nodes.map { it["name"] })
        assertEquals(listOf("udp" to 1200, "tcp" to 443), nodes.map { it["proto"] to it["port"] })
    }

    @Test fun whatTheCoreLacksIsRefused() {
        for (options in listOf("dev tap", "scramble obfuscate x", "http-proxy proxy.example 8080", "auth whirlpool", "cipher BF-CBC\nncp-ciphers BF-CBC", "compress lz4"))
            assertEquals(options, SkipReason.OPTION, refused(options))
        assertEquals(SkipReason.OPTION, refusedText("client\ndev tun\nremote a.example 1 sctp\n$certificates"))
        assertEquals(SkipReason.INCOMPLETE, refused("ca ca.crt", ""))
        assertEquals(SkipReason.INCOMPLETE, refused("", certificates.substringBefore("<cert>")))
    }

    @Test fun aMissingAccountIsAskedForAndThenUsed() {
        val text = profile("auth-user-pass", certificates.substringBefore("<cert>"))
        assertThrows(OpenVpnCredentialsNeeded::class.java) { OpenVpnReader.read(text) }
        val node = OpenVpnReader.read(OpenVpnReader.withAccount(text, OpenVpnAccount("fixture user", " made up #1"))).nodes.single()
        assertEquals("fixture user", node["username"])
        assertEquals(" made up #1", node["password"])
        assertFalse(OpenVpnAccount("", "x").valid)
        assertFalse(OpenVpnAccount("a\nb", "x").valid)
        assertEquals("proxies: []", OpenVpnReader.withAccount("proxies: []", OpenVpnAccount("a", "b")))
    }
    @Test fun unterminatedInlineBlocksNeverBecomeUsableProfiles() {
        val truncatedKey = certificates.substringBefore("</key>")
        assertEquals(SkipReason.MALFORMED, refused("", truncatedKey))

        val credentials = "<auth-user-pass>\nfixture-user\nfixture-password\n</auth-user-pass>\n"
        val truncatedCa = certificates.substringBefore("</ca>")
        assertEquals(SkipReason.MALFORMED, refused("", credentials + truncatedCa))

        // Even an ignored optional tag must not absorb the rest of a truncated document.
        assertEquals(SkipReason.MALFORMED, refused("", certificates + "<fixture>\ntext"))
        assertEquals(SkipReason.MALFORMED, refused("", truncatedKey + "</cert>\n"))
    }

    @Test fun properlyClosedInlineBlocksRetainExistingWindowsWhitespaceAndCredentialValues() {
        val text = profile("", certificates.replace("</key>", "  </key>  ")).replace("\n", "\r\n")
        val actual = OpenVpnReader.read(text).nodes.single()
        assertEquals(node(""), actual)
        val ca = certificates.substringBefore("<cert>")
        val withAccount = OpenVpnReader.read(profile("", ca + "<auth-user-pass>\nfixture-user\nfixture-password\n</auth-user-pass>\n")).nodes.single()
        assertEquals("fixture-user", withAccount["username"])
        assertEquals("fixture-password", withAccount["password"])
    }

}

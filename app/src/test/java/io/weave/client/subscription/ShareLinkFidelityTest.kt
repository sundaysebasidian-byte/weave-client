package io.weave.client.subscription

import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every setting a provider writes in a link must still be there in the node the core receives. */
class ShareLinkFidelityTest {
    private val parser = SubscriptionPayloadParser()
    private val pipeline = SubscriptionPreparation(ClashProviderResolver(fetch = { error("No network") }), parser)

    private fun nodes(input: String) = runBlocking { parser.runtimeNodes(pipeline.prepareOffline(input).first) }
    private fun node(input: String) = nodes(input).single()
    private fun base64(value: String) = Base64.getEncoder().encodeToString(value.toByteArray())
    private fun base64Url(value: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray())

    @Test fun convertedNodesRelayUdpLikeTheCoreConverterDoes() {
        val vmess = "vmess://" + base64("""{"add":"edge.example","port":443,"id":"fixture"}""")
        val ssr = "ssr://" + base64Url("edge.example:443:origin:aes-256-cfb:plain:${base64Url("pw")}/?remarks=${base64Url("ssr")}")
        val links = listOf(
            "ss://${base64("aes-256-gcm:pw")}@edge.example:443#ss", ssr, vmess,
            "vless://fixture@edge.example:443?security=tls#vless", "trojan://pw@edge.example:443#trojan",
            "anytls://pw@edge.example:443#anytls",
        )
        for (link in links) assertEquals(link.substringBefore(':'), true, node(link)["udp"])
        val singBox = node("""{"outbounds":[{"type":"shadowsocks","server":"edge.example","server_port":443,"method":"aes-256-gcm","password":"pw"}]}""")
        assertEquals(true, singBox["udp"])
        // These core adapters have no such switch.
        for (link in listOf("hy2://pw@edge.example:443", "tuic://id:pw@edge.example:443", "http://edge.example:443")) {
            assertFalse(link, node(link).containsKey("udp"))
        }
    }

    @Test fun insecureSpellingsUsedByRealPanelsAreKept() {
        for (link in listOf(
            "anytls://pw@edge.example:443?insecure=1", "trojan://pw@edge.example:443?allowInsecure=1",
            "vless://id@edge.example:443?security=tls&allowInsecure=true", "tuic://id:pw@edge.example:443?allow_insecure=1",
            "hy2://pw@edge.example:443?allowInsecure=1", "hy2://pw@edge.example:443?insecure=1",
            "vmess://" + base64("""{"add":"edge.example","port":443,"id":"fixture","tls":"tls","allowInsecure":"1"}"""),
        )) assertEquals(link, true, node(link)["skip-cert-verify"])
        assertFalse(node("trojan://pw@edge.example:443?allowInsecure=0").containsKey("skip-cert-verify"))
    }

    @Test fun realityNodesAlwaysCarryAFingerprint() {
        val link = "vless://id@edge.example:443?security=reality&pbk=key&sid=01&sni=cert.example"
        assertEquals("chrome", node(link)["client-fingerprint"])
        assertEquals("chrome", node("$link&fp=")["client-fingerprint"])
        assertEquals("firefox", node("$link&fp=firefox")["client-fingerprint"])
        fun singBox(utls: String) = node(
            """{"outbounds":[{"type":"vless","server":"edge.example","server_port":443,"uuid":"id","tls":{"enabled":true,$utls"reality":{"enabled":true,"public_key":"key"}}}]}""",
        )
        assertEquals("safari", singBox(""""utls":{"enabled":true,"fingerprint":"safari"},""")["client-fingerprint"])
        assertEquals("chrome", singBox("")["client-fingerprint"])
        assertFalse(node("vless://id@edge.example:443?security=tls").containsKey("client-fingerprint"))
    }

    @Test fun vlessLinkKeepsPostQuantumEncryption() {
        val key = "mlkem768x25519plus.native.0rtt.fixture"
        assertEquals(key, node("vless://id@edge.example:443?encryption=$key")["encryption"])
        assertFalse(node("vless://id@edge.example:443?encryption=none").containsKey("encryption"))
    }

    @Test fun ssrQueryValuesAreDecoded() {
        val fields = node("ssr://" + base64Url(
            "edge.example:443:auth_aes128_md5:chacha20:tls1.2_ticket_auth:${base64("p/w+?>~~")}/?" +
                "obfsparam=${base64Url("www.example.com")}&protoparam=${base64Url("123:abc")}&remarks=${base64Url("香港 01")}",
        ))
        assertEquals("香港 01", fields["name"])
        assertEquals("www.example.com", fields["obfs-param"])
        assertEquals("123:abc", fields["protocol-param"])
        assertEquals("p/w+?>~~", fields["password"])
    }

    @Test fun socksLinkAcceptsEncodedAndPlainLogin() {
        for (login in listOf(base64("user:pass"), "user:pass")) {
            val fields = node("socks://$login@edge.example:1080")
            assertEquals("user", fields["username"])
            assertEquals("pass", fields["password"])
        }
        assertEquals("user", node("socks5://user@edge.example:1080")["username"])
    }

    @Test fun oneUnusualButValidLinkDoesNotRejectTheWholeList() {
        val good = "trojan://pw@edge.example:443#good"
        val padded = "ss://${base64("aes-256-gcm:12345").replace("=", "%3D")}@edge.example:8388#padded"
        assertTrue("%3D" in padded)
        val underscore = "trojan://secret@node_1.example.com:8443?sni=cert.example#underscore"
        val hopping = "hysteria2://auth@edge.example:443,20000-50000/?insecure=1#hopping"
        val result = nodes(listOf(good, padded, underscore, hopping).joinToString("\n")).associateBy { it["name"] }
        assertEquals("12345", result.getValue("padded")["password"])
        assertEquals("node_1.example.com", result.getValue("underscore")["server"])
        assertEquals(8443, result.getValue("underscore")["port"])
        assertEquals("secret", result.getValue("underscore")["password"])
        assertEquals("auth", result.getValue("hopping")["password"])
        assertEquals(443, result.getValue("hopping")["port"])
        assertEquals("443,20000-50000", result.getValue("hopping")["ports"])
        assertEquals("20000-30000", node("hy2://auth@edge.example:443?mport=20000-30000")["ports"])
        // A link without any port is still an error, not a guess.
        assertThrows(SubscriptionImportException::class.java) { node("trojan://secret@node_1.example.com") }
    }

    @Test fun explicitYamlStringTagKeepsNumericSecrets() {
        val document = "proxies:\n  - {name: a, type: ss, server: edge.example, port: 443, cipher: aes-256-gcm, password: !<str> 0123456}\n"
        assertEquals("0123456", node(document)["password"])
        assertThrows(SubscriptionImportException::class.java) {
            ClashYamlCodec.read("proxies:\n  - !<tag:yaml.org,2002:java.lang.Object> {}\n")
        }
    }
}

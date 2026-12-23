package io.weave.client.subscription

import io.weave.client.subscription.convert.SkipReason
import io.weave.client.subscription.convert.SkippedNode
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class SubscriptionCompatibilityTest {
    private val parser = SubscriptionPayloadParser()
    private fun node(raw: String) = parser.runtimeNodes(raw).single()

    @Test fun legacyNameMatcherDoesNotAllocateForPlainNamesOrAcceptSignedHex() {
        val plain = "London East".toCharArray().concatToString()
        org.junit.Assert.assertSame(plain, YamlNodeName.legacyEquivalent(plain))
        assertEquals("\\u+041", YamlNodeName.legacyEquivalent("\\u+041"))
        assertEquals("🚀", YamlNodeName.legacyEquivalent("\\U0001F680"))
    }

    @Test fun literalIpv6AuthorityIsStoredWithoutUriBrackets() {
        assertEquals("2001:db8::1", node("socks5://[2001:db8::1]:1080")["server"])
    }
    @Test fun hysteria2DefaultsTo443WithoutAcceptingInvalidPorts() {
        assertEquals(443, node("hy2://sample@example.invalid")["port"])
        for (port in listOf(":0", ":65536", ":"))
            assertThrows(SubscriptionImportException::class.java) { node("hy2://sample@example.invalid$port") }
    }
    @Test fun preservesCompleteHysteria2Authentication() {
        assertEquals("account:sample:key", node("hysteria2://account:sample%3Akey@example.invalid:8443")["password"])
    }
    @Test fun onlyLiteralColonSeparatesUserFromPassword() {
        val fields = node("socks5://team%3Auser:p%3Aword@example.invalid:1080")
        assertEquals("team:user", fields["username"])
        assertEquals("p:word", fields["password"])
    }
    @Test fun missingProtocolAuthenticationFailsAtImport() {
        for (uri in listOf("tuic://id@example.invalid:443", "tuic://:secret@example.invalid:443", "anytls://example.invalid:443"))
            assertThrows(SubscriptionImportException::class.java) { node(uri) }
    }
    @Test fun malformedUtf8InEncodedVmessDocumentIsNotSilentlyReplaced() {
        val raw = """{"id":"sample","port":443,"add":"example.invalid","ps":"""".toByteArray() + byteArrayOf(0xff.toByte()) + "\"}".toByteArray()
        val link = "vmess://" + Base64.getEncoder().encodeToString(raw)
        assertThrows(SubscriptionImportException::class.java) { node(link) }
    }
    @Test fun previewMatchesNormalizedUnicodeUriNames() {
        val uri = "http://example.invalid:80#%E6%9D%B1%E4%BA%AC+A"
        assertEquals(node(uri)["name"], parser.parse(uri).nodes.single().name)
        val json = """{"outbounds":[{"type":"direct"},{"type":"http","server":"example.invalid","server_port":80,"tag":"Paris"},{"type":"http","server":"example.invalid","server_port":80}]}"""
        assertEquals(listOf("Paris", "http 节点 3"), parser.parse(json).nodes.map { it.name })
    }
    @Test fun malformedMemberCannotDisappearFromMetadata() {
        val parsed = parser.parse("http://example.invalid:80\nnot a link")
        assertEquals(1, parsed.nodeCount)
        assertEquals(listOf(SkippedNode(null, SkipReason.MALFORMED)), parsed.skipped)
    }
    @Test fun respectsDisabledRealityAndCaseInsensitiveWsHostname() {
        val raw = """{"outbounds":[{"type":"vless","server":"example.invalid","server_port":443,"uuid":"fixture","tls":{"enabled":true,"reality":{"enabled":false,"public_key":"unused"}},"transport":{"type":"ws","headers":{"host":"cdn.invalid"}}}]}"""
        val fields = node(raw)
        assertFalse(fields.containsKey("reality-opts"))
        assertEquals(mapOf("Host" to "cdn.invalid"), (fields["ws-opts"] as Map<*, *>)["headers"])
    }
}

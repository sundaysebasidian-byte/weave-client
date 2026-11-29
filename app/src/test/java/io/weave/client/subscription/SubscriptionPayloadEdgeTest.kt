package io.weave.client.subscription

import org.junit.Assert.assertTrue
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SubscriptionPayloadEdgeTest {
    private val parser = SubscriptionPayloadParser()
    private fun nodes(text: String) = ClashYamlCodec.nodes(ClashYamlCodec.read(parser.normalizeForMihomo(text)))
    private fun envelope(text: String) = Base64.getEncoder().encodeToString(text.toByteArray())

    @Test fun utf8SignatureOnAUriListSurvivesMetadataAndNormalization() {
        val list = "\uFEFFhttp://example.invalid:8080#Desk"
        for (input in listOf(list, envelope(list))) {
            assertEquals(1, parser.parse(input).nodeCount)
            assertEquals("Desk", nodes(input).single()["name"])
        }
    }

    @Test fun encodedJsonWithUtf8SignatureSurvivesConversion() {
        val json = """{"outbounds":[{"type":"http","tag":"Desk","server":"example.invalid","server_port":80}]}"""
        assertEquals("Desk", nodes(envelope("\uFEFF" + json)).single()["name"])
    }

    @Test fun plusInUriUserInfoAndLabelIsLiteralNotFormWhitespace() {
        val node = nodes("http://a+b:p+q%2Br@example.invalid:8080#Desk+One%20A").single()
        assertEquals("a+b", node["username"])
        assertEquals("p+q+r", node["password"])
        assertEquals("Desk+One A", node["name"])
    }

    @Test fun wrappedSchemesAcceptAsciiCaseVariations() {
        val vmess = envelope("""{"ps":"Desk","add":"example.invalid","port":443,"id":"00000000-0000-0000-0000-000000000001"}""")
        assertEquals(nodes("vmess://$vmess"), nodes("VmeSs://$vmess"))
        val ss = "method:sample@example.invalid:8080#Desk"
        assertEquals(nodes("ss://$ss"), nodes("SS://$ss"))
    }

    @Test fun convertedNodePortsUseTheTcpUdpPortRange() {
        val json = """{"outbounds":[{"type":"http","server":"example.invalid","server_port":65536}]}"""
        for (input in listOf("http://example.invalid:65536", json)) {
            assertThrows(SubscriptionImportException::class.java) { nodes(input) }
        }
        assertEquals(65535, nodes("http://example.invalid:65535").single()["port"])
    }

    @Test fun htmlTextInsideAProfileNameIsNotALandingPage() {
        val yaml = "proxies: [{name: 'Learn <html>', type: http, server: example.invalid, port: 80}]"
        assertEquals("Learn <html>", nodes(yaml).single()["name"])
        assertThrows(SubscriptionImportException::class.java) { parser.parse("<!-- portal --><html><body>Home</body></html>") }
    }

    @Test fun encodedLandingPageIsRejectedBeforeExaminingNodeLookingText() {
        val portal = envelope("<!doctype html><html>\nhttp://example.invalid:8080#Decoy\n</html>")
        val error = assertThrows(SubscriptionImportException::class.java) { parser.parse(portal) }
        assertTrue(error.message.orEmpty().contains("网页"))
    }

    @Test fun structuredProfilesRejectDuplicateKeysAtAnyDepth() {
        val input = """{"outbounds":[{"type":"http","type":"socks","server":"example.invalid","server_port":80}]}"""
        assertThrows(SubscriptionImportException::class.java) { parser.parse(input) }
        assertThrows(SubscriptionImportException::class.java) { parser.normalizeForMihomo(envelope(input)) }
    }
}

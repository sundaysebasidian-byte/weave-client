package io.weave.client.subscription

import java.net.URI
import org.junit.Assert.*
import org.junit.Test

class WeaveShareQrTest {
    private val decoder = QrSubscriptionDecoder()
    private val owner = "weave-AB34" to "a".repeat(24)
    private val guest = ("weavepeer-" + "a".repeat(32) + "-120000-262144") to "b".repeat(24)
    private fun link(host: String, auth: Pair<String, String>, port: Int) =
        URI("http", "${auth.first}:${auth.second}", host, port, null, null, "Weave Share").toASCIIString()

    @Test fun appGeneratedGrantAndOwnerCodesAreInlineNotSubscriptions() {
        for ((auth, port) in listOf(owner to 7890, guest to 7891)) for (host in listOf("192.168.78.1", "10.3.0.1", "172.16.1.1", "fd00::2")) {
            val qr = link(host, auth, port)
            assertEquals(QrSubscriptionInput.InlinePayload(qr), decoder.decode(qr))
            assertFalse(decoder.isRemoteLink(qr))
        }
    }
    @Test fun receiverImportsGrantWithItsDisplayNameAddressAndCredentialsIntact() {
        val raw = link("192.168.78.1", guest, 7891)
        val decoded = decoder.decode(raw) as QrSubscriptionInput.InlinePayload
        val parser = SubscriptionPayloadParser()
        val node = parser.runtimeNodes(parser.normalizeForMihomo(decoded.payload)).single()
        assertEquals("Weave Share", node["name"])
        assertEquals("http", node["type"])
        assertEquals("192.168.78.1", node["server"])
        assertEquals(7891, (node["port"] as Number).toInt())
        assertEquals(guest.first, node["username"])
        assertEquals(guest.second, node["password"])
    }
    @Test fun unrelatedHttpStillRejectedWithoutFetching() {
        val valid = link("192.168.78.1", guest, 7891)
        val rejected = listOf(link("127.0.0.1", guest, 7891), link("203.0.113.4", guest, 7891),
            link("example.invalid", guest, 7891), link("fe80::2", guest, 7891), link("192.168.78.1", owner, 7891),
            valid.replace("#Weave", "/sub#Weave"), valid.replace("#Weave","?url=other#Weave"),
            valid.replace("Weave%20Share","Profile"), "http://example.invalid/sub")
        for (qr in rejected) {
            assertTrue(decoder.isRemoteLink(qr))
            assertTrue(runCatching { decoder.decode(qr) }.exceptionOrNull() is SubscriptionImportException)
        }
    }
}

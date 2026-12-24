package io.weave.client.core.share

import java.io.ByteArrayInputStream
import java.io.StringReader
import java.time.Instant
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Test
import org.xml.sax.InputSource

class ShareGuideTest {
    private val host = "192.0.2.4"
    private val owner = GuideAccess("weave-abcd", "ownerSecret", 7890)
    private val guest = GuideAccess("weavepeer-1", "guest<&>Secret", 7891, Instant.parse("2026-12-24T10:00:00.123Z"))
    private fun path(account: GuideAccess, rest: String = "") = "/" + ShareGuide.key(account.user, account.password) + "/" + rest
    private fun ask(target: String, agent: String = "", wifi: String? = null, accounts: List<GuideAccess> = listOf(owner, guest)) =
        ShareGuide.answer(target, host, wifi, agent, accounts) { it.name }

    private val ShareGuide.Reply.text get() = body.decodeToString()

    @Test fun onlyTheAccountInTheAddressIsShown() {
        val page = ask(path(guest))
        assertEquals(200, page.status)
        assertTrue("guest&lt;&amp;&gt;Secret" in page.text && "7891" in page.text)
        assertFalse("ownerSecret" in page.text)
        assertEquals("http://192.0.2.4:7892${path(guest)}", ShareGuide.url(host, guest.user, guest.password))
        assertEquals("http://[fd00::1]:7892${path(guest)}", ShareGuide.url("fd00::1", guest.user, guest.password))
    }

    @Test fun endedAndUnknownAddressesRevealNothing() {
        for (reply in listOf(ask(path(guest), accounts = listOf(owner)), ask("/"), ask("/proxy.pac"), ask("/${"0".repeat(32)}/"),
            ask(path(guest, "other")), ask("http://192.0.2.4:7892${path(guest)}"), ask(path(guest).uppercase()))) {
            assertEquals(404, reply.status)
            assertFalse("Secret" in reply.text || "weavepeer" in reply.text)
        }
    }

    @Test fun theReceiversOwnSystemComesFirstAndOpen() {
        val agents = mapOf(
            "Mozilla/5.0 (iPhone; CPU iPhone OS 19_0 like Mac OS X)" to "iPhone · iPad", "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7)" to "Mac",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64)" to "Windows", "Mozilla/5.0 (Linux; Android 16; K)" to "Android", "Mozilla/5.0 (X11; Linux x86_64)" to "Linux",
        )
        for ((agent, name) in agents) {
            val page = ask(path(guest), agent).text
            assertTrue(name, page.substringAfter("<details").startsWith(" open><summary>$name<"))
            assertEquals(1, page.split("<details open>").size - 1)
        }
        assertFalse("<details open>" in ask(path(guest)).text)
    }

    @Test fun theProxyScriptKeepsLocalAddressesDirectAndHasNoFallback() {
        val reply = ask(path(guest, "proxy.pac"))
        assertEquals("application/x-ns-proxy-autoconfig", reply.type)
        assertTrue("return \"PROXY 192.0.2.4:7891\";" in reply.text)
        assertFalse("; DIRECT" in reply.text || "Secret" in reply.text)
    }

    @Test fun theAppleProfileCarriesTheProxyAndEndsWithTheGrant() {
        val reply = ask(path(guest, "weave.mobileconfig?wifi=Caf%C3%A9+%26+%3CBar%3E"))
        assertEquals("application/x-apple-aspen-config", reply.type)
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        }
        val nodes = factory.newDocumentBuilder().parse(InputSource(StringReader(reply.text))).getElementsByTagName("key")
        val values = (0 until nodes.length).associate { index ->
            var next = nodes.item(index).nextSibling
            while (next != null && next.nodeType != org.w3c.dom.Node.ELEMENT_NODE) next = next.nextSibling
            nodes.item(index).textContent to next?.textContent
        }
        assertEquals("Café & <Bar>", values["SSID_STR"])
        assertEquals(host, values["ProxyServer"])
        assertEquals("7891", values["ProxyServerPort"])
        assertEquals("guest<&>Secret", values["ProxyPassword"])
        assertEquals("2026-12-24T10:00:00Z", values["RemovalDate"])
        assertFalse("RemovalDate" in ask(path(owner, "weave.mobileconfig?wifi=Home")).text)
        assertEquals(reply.text, ask(path(guest, "weave.mobileconfig?wifi=Caf%C3%A9+%26+%3CBar%3E")).text)
    }

    @Test fun arabicReadsFromTheRight() {
        fun page(title: String) = ShareGuide.answer(path(guest), host, null, "", listOf(guest)) { title }.text
        assertTrue("<html dir=\"rtl\">" in page("الاتصال عبر Weave"))
        assertTrue("<html dir=\"ltr\">" in page("通过 Weave"))
    }

    @Test fun aMissingOrBadWifiNameAsksAgain() {
        for (query in listOf("", "?wifi=", "?wifi=%20", "?wifi=${"a".repeat(33)}", "?wifi=a%0Ab", "?wifi=%ZZ")) {
            assertEquals(query, 400, ask(path(guest, "weave.mobileconfig$query")).status)
        }
        assertTrue("value=\"&quot;&gt;x\"" in ask(path(guest), wifi = "\">x").text)
    }

    @Test fun requestHeadsAreBounded() {
        fun head(text: String, clock: () -> Long = { 0L }) = ShareGuideServer.readHead(ByteArrayInputStream(text.toByteArray()), clock)
        assertEquals(listOf("GET / HTTP/1.1", "Host: a"), head("GET / HTTP/1.1\r\nHost: a\r\n\r\nbody"))
        assertNull(head("GET / HTTP/1.1\r\nHost: a\r\n"))
        assertNull(head("GET /" + "a".repeat(9_000) + "\r\n\r\n"))
        var now = 0L
        assertNull(head("GET / HTTP/1.1\r\n\r\n") { now.also { now += 1_000_000_000L } })
    }
}

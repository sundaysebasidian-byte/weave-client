package io.weave.client.subscription.convert

import io.weave.client.subscription.SubscriptionImportException
import org.junit.Assert.*
import org.junit.Test

class ShareLinkAuthorityRegressionTest {
    @Test fun malformedBracketSuffixDoesNotSilentlyChooseDefaultPorts() {
        for (link in listOf(
            "anytls://pw@[2001:db8::1]junk",
            "hy2://pw@[2001:db8::1]extra:444",
            "https://[2001:db8::1]%3A8443",
            "ssh://user:pw@[2001:db8::1]]",
        )) {
            assertThrows(SubscriptionImportException::class.java) { ShareLinkReader.read(link) }
        }
    }

    @Test fun malformedRowIsNotImportedAlongsideOtherwiseUsableRows() {
        val good = "trojan://pw@[2001:db8::2]:8443#good"
        val bad = "anytls://pw@[2001:db8::1] :9999#bad"
        val actual = ShareLinkReader.read("$good\n$bad")
        assertEquals(1, actual.nodes.size)
        assertEquals("2001:db8::2", actual.nodes.single()["server"])
        assertEquals(8443, actual.nodes.single()["port"])
        assertEquals(listOf(SkippedNode("bad", SkipReason.INCOMPLETE)), actual.skipped)
    }

    @Test fun defaultExplicitAndHoppingPortsRemainUsable() {
        val samples = listOf(
            Triple("anytls://pw@[2001:db8::1]#a", "2001:db8::1", 443),
            Triple("anytls://pw@[2001:db8::1]:8443#a", "2001:db8::1", 8443),
            Triple("https://[2001:db8::1]/#a", "2001:db8::1", 443),
            Triple("ssh://user:pw@[2001:db8::1]#a", "2001:db8::1", 22),
            Triple("trojan://pw@node_1.example.com:8443#a", "node_1.example.com", 8443),
            Triple("hysteria2://pw@[2001:db8::1]:443,20000-50000/?insecure=1#a", "2001:db8::1", 443),
        )
        for ((input, host, port) in samples) {
            val result = ShareLinkReader.read(input)
            assertEquals(input, emptyList<SkippedNode>(), result.skipped)
            assertEquals(input, host, result.nodes.single()["server"])
            assertEquals(input, port, result.nodes.single()["port"])
            if (input.startsWith("hysteria2:")) assertEquals("443,20000-50000", result.nodes.single()["ports"])
        }
    }

    @Test fun bracketAndNonBracketAuthorityDelimitersKeepExistingPortParsing() {
        assertEquals("::1" to null, ShareLink.splitAuthority("[::1]"))
        assertEquals("::1" to "443", ShareLink.splitAuthority("[::1]:443"))
        assertEquals("::1" to "", ShareLink.splitAuthority("[::1]:"))
        assertEquals("::1" to "443,1000-2000", ShareLink.splitAuthority("[::1]:443,1000-2000"))
        assertEquals("node_1.example.com" to "443", ShareLink.splitAuthority("node_1.example.com:443"))
        assertEquals("node.example.com" to null, ShareLink.splitAuthority("node.example.com"))
        assertEquals("" to null, ShareLink.splitAuthority("[::1"))
        assertEquals("" to null, ShareLink.splitAuthority("[::1]junk"))
        assertEquals("" to null, ShareLink.splitAuthority("[::1]]"))
        assertEquals("" to null, ShareLink.splitAuthority("[::1]%3A443"))
    }
}

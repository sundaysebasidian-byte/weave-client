package io.weave.client.subscription

import org.junit.Assert.*
import org.junit.Test

class SharedImportPrefixRegressionTest {
    @Test fun largeInlineListAndLastValidRemoteKeepTheirOriginalClassification() {
        val schemes = listOf("ss", "vmess", "vless", "trojan", "hysteria2", "socks5", "tuic", "wireguard")
        val text = List(4096) { i ->
            "${schemes[i % schemes.size]}://fixture-$i@server.invalid:443#Synthetic"
        }.joinToString("\n")
        assertEquals(ExternalImport.Inline(text), ExternalImportParser.fromSharedText(text))
        val direct = "https://example.invalid/sub?plan=sample#Name"
        assertEquals(ExternalImport.Remote("https://example.invalid/sub?plan=sample", "example.invalid", "Name"),
            ExternalImportParser.fromSharedText("$text\n$direct"))
        for (scheme in ExternalImportParser.LINK_SCHEMES) {
            val url = "https%3A%2F%2Fexample.invalid%2Ffixture"
            val wrapper = "${scheme.uppercase()}://install-config?url=$url"
            assertEquals(ExternalImportParser.fromLink(wrapper), ExternalImportParser.fromSharedText("$text\n$wrapper"))
        }
    }

    @Test fun actualNodeSectionKeepsWholeDocumentAndShareReceiverIsNotSubscription() {
        val input = "https://example.invalid/header\nproxies:\n- {name: Fixture, type: http, server: example.invalid, port: 443}"
        assertEquals(ExternalImport.Inline(input), ExternalImportParser.fromSharedText(input))
        val link = "weave://lan/v1/fixture?url=https%3A%2F%2Fexample.invalid%2Ffixture"
        assertEquals(ExternalImport.Inline("Label\n$link"), ExternalImportParser.fromSharedText("Label\n$link"))
    }
}

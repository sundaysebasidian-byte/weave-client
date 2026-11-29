package io.weave.client.ui

import io.weave.client.core.engine.MihomoFeatureCompiler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CustomDnsDraftTest {
    @Test
    fun `oversized paste cannot save a different valid endpoint`() {
        val prefix = "https://dns.example/"
        val fullLengthEndpoint = prefix + "a".repeat(MihomoFeatureCompiler.MAX_CUSTOM_DNS_INPUT - prefix.length)
        val oversized = capCustomDnsDraft(fullLengthEndpoint + "b".repeat(500))
        assertEquals(MihomoFeatureCompiler.MAX_CUSTOM_DNS_INPUT + 1, oversized.length)
        assertThrows(IllegalArgumentException::class.java) {
            MihomoFeatureCompiler.customDnsEndpoints(oversized)
        }
    }

    @Test
    fun `valid endpoint at the exact input limit is unchanged and accepted`() {
        val prefix = "https://dns.example/"
        val fullLengthEndpoint = prefix + "a".repeat(MihomoFeatureCompiler.MAX_CUSTOM_DNS_INPUT - prefix.length)
        assertEquals(listOf(fullLengthEndpoint), MihomoFeatureCompiler.customDnsEndpoints(capCustomDnsDraft(fullLengthEndpoint)))
        assertEquals(
            listOf("https://dns.example/query", "tls://dns.example"),
            MihomoFeatureCompiler.customDnsEndpoints(capCustomDnsDraft("https://dns.example/query\ntls://dns.example")),
        )
    }
}

package io.weave.client.subscription

import java.net.URI
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Reopen actual normalized provider text, not just preview metadata. No network requests. */
class RuntimeImportParityTest {
    private val parser = SubscriptionPayloadParser()
    private val pipeline = SubscriptionPreparation(ClashProviderResolver(fetch = { error("No network") }), parser)
    private fun node(input: String) = runBlocking {
        val prepared = pipeline.prepareOffline(input)
        assertEquals(prepared.second, parser.parse(prepared.first))
        parser.runtimeNodes(prepared.first).single()
    }

    private fun vmess(fields: String = ""): String {
        val json = """{"add":"edge.example","port":443,"id":"00000000-0000-0000-0000-000000000001"$fields}"""
        return "vmess://" + Base64.getEncoder().encodeToString(json.toByteArray())
    }

    private fun singBox(type: String, fields: String) = node(
        """{"outbounds":[{"type":"$type","server":"edge.example","server_port":443,$fields}]}""",
    )

    @Test fun uriUsesTheServerNameKeyReadByEachCoreAdapter() {
        for (type in listOf("trojan", "anytls", "vless")) {
            val fields = node("$type://fixture@edge.example:443?security=tls&sni=cert.example")
            val key = if (type == "vless") "servername" else "sni"
            assertEquals(type, "cert.example", fields[key])
            assertFalse(fields.containsKey("skip-cert-verify"))
        }
    }

    @Test fun singBoxCertificateHostCanDifferFromDialAddress() {
        for (type in listOf("http", "trojan", "tuic", "hysteria2", "vless", "vmess")) {
            val fields = singBox(type, """"uuid":"id","password":"fixture","tls":{"enabled":true,"server_name":"cert.example"}""")
            val key = if (type == "vless" || type == "vmess") "servername" else "sni"
            assertEquals(type, "cert.example", fields[key])
            assertFalse(fields.containsKey("skip-cert-verify"))
        }
    }

    @Test fun vmessUriUsesCoreCipherDefaultWhenPanelOmitsIt() {
        assertEquals("auto", node(vmess())["cipher"])
        assertEquals("aes-128-gcm", node(vmess(""","scy":"aes-128-gcm""""))["cipher"])
    }

    @Test fun vmessGrpcUsesPathForServiceName() {
        val grpc = node(vmess(""","net":"grpc","path":"edge-service""""))
        assertEquals("edge-service", (grpc["grpc-opts"] as? Map<*, *>)?.get("grpc-service-name"))
        assertFalse(grpc.containsKey("ws-opts"))
    }

    @Test fun minimalV2RayVMessUserGetsARequiredCipher() {
        val fields = node("""{"outbounds":[{"protocol":"vmess","settings":{"vnext":[{"address":"edge.example","port":443,"users":[{"id":"fixture"}]}]}}]}""")
        assertEquals("auto", fields["cipher"])
        assertEquals(0, fields["alterId"])
    }

    @Test fun singBoxVMessKeepsBothExplicitAndDefaultParameters() {
        val custom = singBox("vmess", """"uuid":"id","security":"aes-128-gcm","alter_id":7""")
        assertEquals("aes-128-gcm", custom["cipher"])
        assertEquals(7, custom["alterId"])
        val defaults = singBox("vmess", """"uuid":"id"""")
        assertEquals("auto", defaults["cipher"])
        assertEquals(0, defaults["alterId"])
    }

    @Test fun singBoxVlessPreservesConfiguredFlow() {
        assertEquals("xtls-rprx-vision", singBox("vless", """"uuid":"id","flow":"xtls-rprx-vision","tls":{"enabled":true}""")["flow"])
        assertFalse(singBox("vless", """"uuid":"id"""").containsKey("flow"))
    }

    @Test fun singBoxTuicRetainsLinkSettings() {
        val fields = singBox("tuic", """"uuid":"id","password":"fixture","congestion_control":"bbr","udp_relay_mode":"quic"""")
        assertEquals("bbr", fields["congestion-controller"])
        assertEquals("quic", fields["udp-relay-mode"])
    }

    @Test fun singBoxHysteria2KeepsItsTransportOptions() {
        val fields = singBox("hysteria2", """"password":"fixture","obfs":{"type":"salamander","password":"sample"}""")
        assertEquals("salamander", fields["obfs"])
        assertEquals("sample", fields["obfs-password"])
    }

    @Test fun queryOnlyProviderReferencesKeepTheManifestPath() = runBlocking<Unit> {
        val requests = mutableListOf<String>()
        val resolver = ClashProviderResolver(fetch = {
            requests.add(it)
            SubscriptionFetchResult("proxies: [{name: one, type: http}]", URI(it), null)
        })
        resolver.resolve("proxy-providers:\n  child: {type: http, url: '?group=a%2Bb&v=2'}", "https://host.example/subs/a%20b?old=1")
        assertEquals(listOf("https://host.example/subs/a%20b?group=a%2Bb&v=2"), requests)
    }
}

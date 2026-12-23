package io.weave.client.subscription.convert

import io.weave.client.subscription.ClashProviderResolver
import io.weave.client.subscription.ClashYamlCodec
import io.weave.client.subscription.ExternalImport
import io.weave.client.subscription.ExternalImportParser
import io.weave.client.subscription.QrSubscriptionDecoder
import io.weave.client.subscription.QrSubscriptionInput
import io.weave.client.subscription.ParsedNode
import io.weave.client.subscription.StoredNode
import io.weave.client.subscription.SubscriptionDiff
import io.weave.client.subscription.SubscriptionDiffer
import io.weave.client.subscription.SubscriptionFetchResult
import io.weave.client.subscription.SubscriptionImportCounts
import io.weave.client.subscription.SubscriptionImportException
import io.weave.client.subscription.SubscriptionPayloadParser
import io.weave.client.subscription.SubscriptionPreparation
import io.weave.client.subscription.SubscriptionUrlPolicy
import io.weave.client.subscription.numberedAs
import io.weave.client.subscription.removedByRefresh
import java.net.URI
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Real subscriptions are untidy. What can be used is used, and the rest is named with a reason. */
class ImportToleranceTest {
    private val parser = SubscriptionPayloadParser()
    private val source = "https://subs.example.test/sub"
    private fun prepare(input: String, fetch: (String) -> String = { error("No network") }) = runBlocking {
        SubscriptionPreparation(ClashProviderResolver(fetch = { SubscriptionFetchResult(fetch(it), URI(it), null) }), parser).prepare(input, source)
    }
    private fun nodes(input: String, fetch: (String) -> String = { error("No network") }) = parser.runtimeNodes(prepare(input, fetch).first)
    private fun names(input: String, fetch: (String) -> String = { error("No network") }) = nodes(input, fetch).map { it["name"] }

    @Test fun oneBadLineDoesNotCostTheOthers() {
        val result = prepare("""
            STATUS=🚀 1 GB / 100 GB
            REMARKS=Example
            # comment
            // another comment
            trojan://pw@edge.example:443#good
            future://edge.example:443#future
            trojan://edge.example:443#no%20password
            vless://${SubscriptionCorpus.UUID}@edge.example:443?type=quic#quic
            anytls://pw@edge.example:443?security=reality&pbk=x#reality
            ss://${SubscriptionCorpus.base64Url("aes-128-gcm:pw")}@edge.example:443?plugin=unknown#plugin
            a line with a secret
            vmess://%%%
        """.trimIndent())
        assertEquals(listOf("good"), result.second.nodes.map { it.name })
        assertEquals(
            listOf(
                SkippedNode("future", SkipReason.PROTOCOL), SkippedNode("no password", SkipReason.INCOMPLETE),
                SkippedNode("quic", SkipReason.OPTION), SkippedNode("reality", SkipReason.OPTION),
                SkippedNode("plugin", SkipReason.OPTION), SkippedNode(null, SkipReason.MALFORMED),
                SkippedNode("vmess", SkipReason.MALFORMED),
            ),
            result.skipped,
        )
        assertEquals(result.skipped.size, result.counts.skippedTotal)
    }

    @Test fun aSubscriptionWithoutAnyUsableNodeFailsWithItsReason() {
        val failure = assertThrows(SubscriptionImportException::class.java) { parser.parse("trojan://edge.example:443#one") }
        assertEquals("one 缺少密码", failure.message)
    }

    @Test fun jsonConfigurationsSkipSingleOutbounds() {
        val good = """{"type":"trojan","tag":"good","server":"edge.example","server_port":443,"password":"pw"}"""
        val result = prepare("""{"outbounds":[$good,{"type":"future","tag":"new"},{"type":"tor","tag":"tor"},{"type":"vless","tag":"quic","server":"e.example","server_port":1,"uuid":"u","transport":{"type":"quic"}},{"type":"selector","tag":"s","outbounds":["good"]}]}""")
        assertEquals(listOf("good"), result.second.nodes.map { it.name })
        assertEquals(listOf("new", "tor", "quic"), result.skipped.map { it.name })
    }

    @Test fun severalLinksOnOneLineAndWindowsLineEndsAreRead() {
        assertEquals(listOf("one", "two", "three"),
            names("trojan://a@edge.example:443#one trojan://b@edge.example:443#two\r\ntrojan://c@edge.example:443#three\r\n"))
        // An address inside a label is part of the label.
        assertEquals(listOf("see https://t.me/example"), names("trojan://a@edge.example:443#see https://t.me/example"))
    }

    @Test fun repeatedNamesStayDistinguishable() {
        val link = { user: String, name: String -> "trojan://$user@edge.example:443#$name" }
        val input = listOf(link("a", "HK"), link("b", "HK"), link("c", "HK (2)"), link("d", "HK")).joinToString("\n")
        val result = nodes(input)
        assertEquals(listOf("HK", "HK (3)", "HK (2)", "HK (4)"), result.map { it["name"] })
        assertEquals(listOf("a", "b", "c", "d"), result.map { it["password"] })
        // Files written by Weave are restored as they are.
        val offline = runBlocking { SubscriptionPreparation(ClashProviderResolver(fetch = { error("") }), parser).prepareOffline(input) }
        assertEquals(listOf("HK", "HK", "HK (2)", "HK"), offline.second.nodes.map { it.name })
    }

    @Test fun numberingRepeatedNamesKeepsTheStoredNodes() {
        val old = listOf("0" to "HK", "1" to "HK", "2" to "HK (2)", "3" to "JP").map { StoredNode(it.first, it.second, "trojan") }
        fun update(vararg names: String) = names.map { ParsedNode(it, "trojan") }
        val updated = update("HK", "HK (3)", "HK (2)", "JP")
        assertEquals(updated.map { it.name }, old.numberedAs(updated).map { it.name })
        assertEquals(old.map { it.id }, old.numberedAs(updated).map { it.id })
        assertEquals(SubscriptionDiff(0, 0, 4, 0), SubscriptionDiffer.compare(old, updated))
        assertTrue(removedByRefresh(old, updated).isEmpty())
        // Files written by Weave may still repeat names.
        assertEquals(old, old.numberedAs(update("HK", "HK", "HK (2)", "JP")))
        assertEquals(listOf("1"), removedByRefresh(old, update("HK", "HK (2)", "JP")).map { it.id })
    }

    @Test fun clashNodesGetNamesAndTypesTheCoreCanMatch() {
        val yaml = "proxies: [{name: 2024, type: SS, server: e.example, port: 1, cipher: aes-128-gcm, password: 12345}, {name: x}, [1]]"
        val result = prepare(yaml)
        val node = parser.runtimeNodes(result.first).single()
        assertEquals("2024", node["name"])
        assertEquals("ss", node["type"])
        assertEquals(listOf(SkippedNode("x", SkipReason.INCOMPLETE), SkippedNode(null, SkipReason.MALFORMED)), result.skipped)
    }

    @Test fun chainsBetweenImportedOutboundsAreKept() {
        fun trojan(tag: String, extra: String = "") = """{"type":"trojan","tag":"$tag","server":"edge.example","server_port":443,"password":"pw"$extra}"""
        val nodes = nodes("""{"outbounds":[${trojan("exit", ""","detour":"entry"""")},${trojan("entry")},${trojan("local", ""","detour":"direct"""")},{"type":"direct","tag":"direct"}]}""")
        assertEquals(listOf("entry", null, null), nodes.map { it["dialer-proxy"] })
    }

    @Test fun providerFiltersAndOverridesFollowTheCore() {
        val child = "proxies:\n" + listOf("HK 1" to "ss", "HK 2" to "vmess", "JP 1" to "ss", "Expire: never" to "ss", "US 1" to "trojan")
            .joinToString("\n") { "  - {name: '${it.first}', type: ${it.second}, server: e.example, port: 1}" }
        val manifest = """
            proxy-providers:
              p:
                type: http
                url: $source/nodes
                filter: "JP`(?i)hk"
                exclude-filter: "Expire`US"
                exclude-type: "VMess|snell"
                override:
                  additional-prefix: "[A] "
                  skip-cert-verify: true
                  tfo: true
                  proxy-name: [{pattern: '(HK|JP) (\d)', target: '${'$'}2-${'$'}{1}'}]
        """.trimIndent()
        val nodes = nodes(manifest) { child }
        assertEquals(listOf("[A] 1-JP", "[A] 1-HK"), nodes.map { it["name"] })
        assertTrue(nodes.all { it["skip-cert-verify"] == true && it["tfo"] == true })
    }

    @Test fun providersMayUseEveryFormatAndTheirOwnHeaders() = runBlocking {
        val seen = ArrayList<Map<String, List<String>>>()
        val resolver = ClashProviderResolver(
            fetch = { error("Headers were lost") },
            fetchWithHeaders = { url, headers ->
                seen += headers
                SubscriptionFetchResult(SubscriptionCorpus.base64("trojan://pw@edge.example:443#link"), URI(url), null)
            },
        )
        val result = SubscriptionPreparation(resolver, parser).prepare(
            "proxy-providers: {p: {type: http, url: '$source/nodes', header: {Authorization: ['token x'], Accept: a}}}", source)
        assertEquals("link", result.second.nodes.single().name)
        assertEquals(listOf(mapOf("Authorization" to listOf("token x"), "Accept" to listOf("a"))), seen)
    }

    @Test fun aCollectionThatCannotBeReadHereIsReported() {
        val node = "{name: n, type: ss, server: e.example, port: 1}"
        val result = prepare("proxies: [$node]\nproxy-providers: {local: {type: file, path: ./x.yaml}, odd: {type: inline, payload: [$node], override: {override-expr: [x]}}}")
        assertEquals(listOf("n"), result.second.nodes.map { it.name })
        assertEquals(listOf("local", "odd"), result.skipped.map { it.name })
        assertThrows(SubscriptionImportException::class.java) { prepare("proxy-providers: {local: {type: file, path: ./x.yaml}}") }
        assertThrows(SubscriptionImportException::class.java) { prepare("proxies: [$node]\nproxy-providers: {p: {type: inline, payload: [$node], filter: nothing}}") }
    }

    @Test fun aHostileFilterIsStopped() {
        val name = "a".repeat(40) + "!"
        val manifest = "proxy-providers: {p: {type: inline, filter: '(a+)+\$', payload: [{name: '$name', type: ss, server: e.example, port: 1}]}}"
        assertThrows(SubscriptionImportException::class.java) { prepare(manifest) }
    }

    @Test fun skippedCountsAreReadableByAndFromOlderBuilds() {
        val old = SubscriptionImportCounts(1, 2, 3, 4)
        assertEquals("1,2,3,4", old.encode())
        assertEquals(old, SubscriptionImportCounts.decode("1,2,3,4"))
        val new = SubscriptionImportCounts(1, 0, 0, 1, mapOf(SkipReason.PROTOCOL to 2, SkipReason.OPTION to 1))
        assertEquals("1,0,0,1,0,2,0,1", new.encode())
        assertEquals(new, SubscriptionImportCounts.decode(new.encode()))
        // A later build may know more reasons.
        assertEquals(new, SubscriptionImportCounts.decode(new.encode() + ",7"))
        for (broken in listOf("", "1,2,3", "1,2,3,x", "1,2,3,-4")) assertNull(SubscriptionImportCounts.decode(broken))
    }

    @Test fun addressesAreAcceptedTheWayPeopleCopyThem() {
        val policy = SubscriptionUrlPolicy()
        assertEquals("https://e.example/s?t=1", policy.validate(" https://e.example/s?t=1#My plan ").toString())
        assertEquals("https://e.example/s?url=a%7Cb%20c", policy.validate("https://e.example/s?url=a|b c").toString())
        assertThrows(SubscriptionImportException::class.java) { policy.validate("http://e.example/s") }
    }

    @Test fun linksOfOtherClientsCarryTheirAddress() {
        val url = "https://e.example/s?token=a&flag=b"
        fun read(link: String) = ExternalImportParser.fromLink(link) as ExternalImport.Remote
        for (link in listOf(
            "clash://install-config?url=$url", "mihomo://install-config?url=$url&name=Plan", "stash://install-config?url=$url",
            "sub://${SubscriptionCorpus.base64Url(url)}", "shadowrocket://add/sub://${SubscriptionCorpus.base64(url)}?remark=Plan",
            "v2raytun://import/$url", "happ://add/$url", "v2rayng://install-config?url=${java.net.URLEncoder.encode(url, "UTF-8")}#Plan",
            "sn://subscription?url=${java.net.URLEncoder.encode(url, "UTF-8")}",
        )) {
            assertEquals(link, url, read(link).url)
            assertEquals(link, QrSubscriptionInput.RemoteUrl(url), QrSubscriptionDecoder().decode(link))
        }
        assertEquals("Plan", read("mihomo://install-config?url=$url&name=Plan").suggestedName)
        assertEquals("Plan", read("sub://${SubscriptionCorpus.base64Url(url)}#Plan").suggestedName)
        assertNull(ExternalImportParser.fromLink("sub://${SubscriptionCorpus.base64Url("http://e.example/s")}"))
    }

    @Test fun textThatIsNotASubscriptionIsStillRefused() {
        for (input in listOf("", "hello", "{}", "[]", "{\"outbounds\":[{\"type\":\"direct\"}]}", "[Interface]\nPrivateKey=x\n[Peer]\n", "https://e.example/page")) {
            assertThrows(input, SubscriptionImportException::class.java) { parser.parse(input) }
        }
    }

    /** SnakeYAML and the core's YAML library disagree about some plain scalars. */
    @Test fun ambiguousSecretsAreStoredAsText() {
        for (secret in AMBIGUOUS) {
            val yaml = "proxies: [{name: n, type: ss, server: e.example, port: 1, cipher: aes-128-gcm, password: '$secret'}]"
            assertEquals(secret, nodes(yaml).single()["password"])
            assertEquals(secret, ClashYamlCodec.nodes(ClashYamlCodec.read(QuotedNodeYaml.write(nodes(yaml)))).single()["password"])
        }
    }

    companion object {
        val AMBIGUOUS = listOf("1e5", "0e12", "0o17", "0x1F", "1_000", "2001-12-14", "12:30:45", ".inf", "~", "yes", "null", "1.", "+1", "=", "<<", "0b11", "-", "- x", "a: b", "a #b", "2001-1-2 3:4:5", "-0o7", "2024-abc")
    }
}

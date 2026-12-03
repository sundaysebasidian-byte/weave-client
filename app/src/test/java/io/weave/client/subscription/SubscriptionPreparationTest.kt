package io.weave.client.subscription

import java.net.URI
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

class SubscriptionPreparationTest {
    @Test fun `cancelled provider import cannot fetch the next child or publish partial payload`() = runBlocking<Unit> {
        val entered = CompletableDeferred<Unit>()
        val requests = mutableListOf<String>()
        var published = false
        val pipeline = SubscriptionPreparation(ClashProviderResolver(fetch = {
            requests += it
            entered.complete(Unit)
            CompletableDeferred<SubscriptionFetchResult>().await()
        }), SubscriptionPayloadParser())
        val download = launch {
            pipeline.prepare("""proxy-providers:
              first: {type: http, url: https://fixture.invalid/first}
              second: {type: http, url: https://fixture.invalid/second}
            """.trimIndent(), "https://fixture.invalid/main")
            published = true
        }
        withTimeout(2_000) {
            entered.await()
            download.cancelAndJoin()
        }
        assertEquals(listOf("https://fixture.invalid/first"), requests)
        assertFalse(published)
    }

    private val parser = SubscriptionPayloadParser()
    private fun node(index: Int): String = """{"name":"node-$index","type":"${if (index % 3 == 0) "hysteria2" else "http"}","server":"example.test","port":443,"password":"fixture","tls":true}"""
    private fun body(range: IntRange) = """{"proxies":[${range.joinToString(",", transform = ::node)}]}"""
    private fun base64(input: String) = Base64.getEncoder().encodeToString(input.toByteArray())

    @Test fun `compact JSON main and Base64 provider retain 65 through exact repository pipeline`() = runBlocking<Unit> {
        val requests = mutableListOf<String>()
        val pipeline = SubscriptionPreparation(ClashProviderResolver(fetch = {
            requests += it
            SubscriptionFetchResult(base64(body(24..65)), URI(it), null)
        }), parser)
        val main = """{"proxies":[${(1..23).joinToString(",", transform = ::node)}],"proxy-providers":{"remaining":{"type":"http","url":"../nodes"}},"external-controller":"0.0.0.0:9090"}"""
        for (input in listOf(main, base64(main))) {
            val prepared = pipeline.prepare(input, "https://subs.example.test/profile/main")
            assertEquals(65, prepared.second.nodeCount)
            assertEquals(SubscriptionImportCounts(23, 42, 1, 65), prepared.counts)
            val objects = ClashYamlCodec.nodes(ClashYamlCodec.read(prepared.first))
            assertEquals(65, objects.size)
            assertEquals(44, objects.count { it["type"] == "http" })
            assertFalse(prepared.first.contains("external-controller"))
        }
        assertEquals(listOf("https://subs.example.test/nodes", "https://subs.example.test/nodes"), requests)
    }

    @Test fun `pure provider manifest without root nodes is fully materialized`() = runBlocking<Unit> {
        val pipeline = SubscriptionPreparation(ClashProviderResolver(fetch = {
            SubscriptionFetchResult(body(1..65), URI(it), null)
        }), parser)
        val result = pipeline.prepare("""{"proxy-providers":{"all":{"type":"http","url":"https://example.test/nodes"}}}""", "https://example.test/main")
        assertEquals(SubscriptionImportCounts(0, 65, 1, 65), result.counts)
    }

    @Test fun `nested decoy proxies are not interpreted as root Clash config`() {
        org.junit.Assert.assertNull(ClashSubscriptionDocument.readRootWithKey("""{"meta":{"proxies":[]}}""", "proxies"))
    }

    @Test fun `all HTTP nodes with same endpoint and distinct names survive normalization`() = runBlocking<Unit> {
        val pipeline = SubscriptionPreparation(ClashProviderResolver(fetch = { error("no fetch") }), parser)
        val result = pipeline.prepare(body(1..65), "local://file")
        assertEquals(65, result.second.nodeCount)
        assertEquals((1..65).map { "node-$it" }, result.second.nodes.map { it.name })
    }

    @Test fun `deduplicated providers and root duplicates keep preparation counts consistent`() = runBlocking<Unit> {
        val pipeline = SubscriptionPreparation(ClashProviderResolver(fetch = {
            SubscriptionFetchResult(body(1..3), URI(it), null)
        }), parser)
        val yaml = """
            proxies:
              - {"name":"node-1","type":"http","server":"example.test","port":443,"password":"fixture","tls":true}
            proxy-providers:
              first: &shared
                type: http
                url: https://example.test/nodes
              repeated: *shared
        """.trimIndent()
        val prepared = pipeline.prepare(yaml, "https://example.test/main")
        assertEquals(3, prepared.second.nodeCount)
        assertEquals(SubscriptionImportCounts(1, 2, 2, 3), prepared.counts)
    }

    @Test fun `reused child with different overrides retains independent nested settings and stored bytes`() = runBlocking<Unit> {
        val child = """proxies:
            |  - {name: "Edge", type: http, server: fixture.invalid, port: 8080, headers: {X-Test: [first, second]}}
            """.trimMargin()
        val source = "https://example.test/main"
        val manifest = """proxy-providers:
            |  a: {type: http, url: ./nodes, override: {additional-prefix: "A "}}
            |  b: {type: http, url: ./nodes, override: {additional-prefix: "B "}}
            """.trimMargin()
        var fetches = 0
        val pipeline = SubscriptionPreparation(ClashProviderResolver(fetch = {
            fetches++
            SubscriptionFetchResult(child, URI(it), null)
        }), parser)
        val prepared = pipeline.prepare(manifest, source)
        assertEquals(1, fetches)
        assertEquals(SubscriptionImportCounts(0, 2, 2, 2), prepared.counts)
        assertEquals(listOf("A Edge", "B Edge"), prepared.second.nodes.map { it.name })
        // The reference path reopens materialized YAML and canonically writes just node objects.
        val expected = "proxies:\n" + listOf("A Edge", "B Edge").joinToString("") {
            "- name: $it\n  type: http\n  server: fixture.invalid\n  port: 8080\n  headers:\n    X-Test:\n    - first\n    - second\n"
        }
        assertEquals(expected, prepared.first)
        assertEquals(prepared.second, parser.parse(prepared.first))
    }

    @Test fun `inline collection override cannot introduce shared aliases into stored nodes`() = runBlocking<Unit> {
        // Preserve the original storage representation even for unconventional override values.
        val manifest = """proxy-providers:
            |  local:
            |    type: inline
            |    payload: [{name: a, type: http}, {name: b, type: http}]
            |    override: {udp: [true]}
            """.trimMargin()
        val pipeline = SubscriptionPreparation(ClashProviderResolver(fetch = { error("No fetch") }), parser)
        val saved = pipeline.prepare(manifest, "https://fixture.example/root")
        val expected = "proxies:\n" + listOf("a", "b").joinToString("") { "- name: $it\n  type: http\n  udp:\n  - true\n" }
        assertEquals(expected, saved.first)
        assertEquals(parser.parse(expected), saved.second)
    }

    @Test fun `canonical checkpoint and source with discarded controls have identical reopened node metadata`() = runBlocking<Unit> {
        val pipeline = SubscriptionPreparation(ClashProviderResolver(fetch = { error("No network") }), parser)
        val canonical = "proxies:\n- name: Oslo\n  type: http\n  server: fixture.example\n  port: 80\n"
        val expected = parser.parse(canonical)
        for (input in listOf(canonical, canonical + "mode: global\n", canonical.replace("Oslo", "'Oslo'"))) {
            val result = pipeline.prepareOffline(input)
            assertEquals(canonical, result.first)
            assertEquals(expected, result.second)
            assertEquals(SubscriptionImportCounts(1, 0, 0, 1), result.counts)
        }
    }

    @Test fun `file mode rejects both empty and populated provider sections without fetch`() = runBlocking<Unit> {
        val pipeline = SubscriptionPreparation(ClashProviderResolver(fetch = { error("Offline must never fetch") }), parser)
        for (spec in listOf("{}", "{one: {type: http, url: https://fixture.invalid/nodes}}")) {
            assertThrowsSuspending(SubscriptionImportException::class.java) {
                pipeline.prepareOffline("proxies: []\nproxy-providers: $spec")
            }
        }
    }

    @Test fun `CMFA request identifies Meta flavor matching the pinned core version`() {
        val lock = sequenceOf(java.io.File("../core-lock.properties"), java.io.File("core-lock.properties")).first { it.isFile }
        val version = java.util.Properties().apply { lock.inputStream().use { load(it) } }.getProperty("cmfa.version")
        assertEquals("ClashMetaForAndroid/$version.Meta", SubscriptionClientIdentity.USER_AGENT)
    }
}

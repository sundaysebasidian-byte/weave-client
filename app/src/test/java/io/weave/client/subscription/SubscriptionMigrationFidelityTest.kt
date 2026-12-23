package io.weave.client.subscription

import java.io.ByteArrayOutputStream
import java.net.URI
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SubscriptionMigrationFidelityTest {
    private val resolver = ClashProviderResolver(fetch = { error("offline only") })
    private val pipeline = SubscriptionPreparation(resolver, SubscriptionPayloadParser())
    private val payload = "proxies: [{name: Desk, type: http, server: fixture.invalid, port: 80}]"

    private fun catalogue(index: String): List<ClientSourceRecord> {
        val buffer = ByteArrayOutputStream()
        ZipOutputStream(buffer).use {
            it.putNextEntry(ZipEntry("karing_subscribe.json"))
            it.write(index.toByteArray())
            it.closeEntry()
        }
        return KaringBackupSource().catalogue(buffer.toByteArray().inputStream())
    }

    private fun group(options: String, id: String = "one") =
        """{"groupid":"$id","servers":[{"type":"vless","tag":"Desk","uuid":"fixture-id","server":"fixture.invalid","server_port":443$options}]}"""

    private fun choices(options: String): List<ClientSourceRecord> {
        val items = group(options) + "," + group("", "two")
        return catalogue("""{"items":[$items]}""")
    }

    @Test fun archiveIndexMustBeJsonNotAnImplicitlyConvertedYamlDocument() {
        val item = group("")
        assertEquals(1, catalogue("""{"items":[$item]}""").size)
        for (index in listOf("""{"items":[$item,]}""", """{items: [$item]}""", """{"items":[$item]} # edited""")) {
            assertThrows(SubscriptionImportException::class.java) { catalogue(index) }
        }
    }

    @Test fun escapedNamesRetainTheirExactUnicodeAndLiteralSlash() = runBlocking<Unit> {
        val item = group("").replace("Desk", """Desk\/\uD83D\uDE80""")
        val record = catalogue("""{"items":[$item]}""").single()
        assertEquals("Desk/🚀", pipeline.prepareOffline(record.read()).second.nodes.single().name)
    }

    @Test fun oneCaseInsensitiveHostHeaderSurvivesPreviewAndConversion() = runBlocking<Unit> {
        for (key in listOf("host", "HOST", "Host")) {
            val record = choices(""","transport":{"type":"ws","headers":{"$key":"Desk.Example.invalid"}}""").first()
            assertTrue(record.entry.available)
            val accepted = pipeline.prepareOffline(record.read())
            val node = ClashYamlCodec.nodes(ClashYamlCodec.read(accepted.first)).single()
            val headers = (node["ws-opts"] as Map<*, *>)["headers"] as Map<*, *>
            assertEquals("Desk.Example.invalid", headers["Host"])
        }
    }

    @Test fun mixedTransportOptionsCannotBeDroppedInASuccessfulGroup() {
        for (options in listOf(
            ""","transport":{"type":"ws","service_name":"named"}""",
            ""","transport":{"type":"grpc","path":"/service"}""",
            ""","transport":{"type":"grpc","headers":{"Host":"fixture.invalid"}}""",
            ""","transport":{"type":"ws","headers":{"Host":"test.invalid","host":"other.invalid"}}""",
            ""","transport":{"type":"ws","headers":{"Host":"bad\nlabel"}}""",
            ""","tls":{"enabled":false,"reality":{"enabled":true}}""",
        )) {
            val results = choices(options)
            assertFalse(results.first().entry.available)
            assertThrows(IllegalArgumentException::class.java) { results.first().read() }
            assertTrue(results.last().entry.available)
        }
    }

    @Test fun diagnosticsOmitTheBodyAndSourceAcrossFetchPreparationAndMigration() = runBlocking<Unit> {
        val token = "synthetic-fixture-marker"
        val url = "https://example.invalid/$token"
        val prepared = pipeline.prepareOffline(payload.replace("Desk", token))
        val record = ClientSourceRecord(ClientSourceEntry("one", "Desk"), url) { payload }
        val values = listOf(record, prepared, PreparedSourceMigration("Desk", url, prepared),
            SubscriptionFetchResult(prepared.first, URI(url), "text/plain"))
        for (value in values) assertFalse(value.javaClass.simpleName, token in value.toString())
    }

    @Test fun unpairedUnicodeIsNotOfferedAsAMigratableGroup() {
        for (tag in listOf("""a\uD800""", """\uDC00b""", """\uD800\uD800""")) {
            val item = group("").replace("Desk", tag)
            assertThrows(SubscriptionImportException::class.java) { catalogue("""{"items":[$item]}""") }
        }
    }

    @Test fun malformedUnicodeCannotSilentlyBecomeANewNodeLabelOnSave() = runBlocking<Unit> {
        val raw = """{"outbounds":[{"type":"http","tag":"Desk","server":"fixture.invalid","server_port":80}]}"""
        for (tag in listOf("""a\uD800""", """\uDC00b""", """\uD800\uD800""", "\uD800")) {
            assertThrowsSuspending(SubscriptionImportException::class.java) {
                pipeline.prepareOffline(raw.replace("Desk", tag))
            }
        }
        assertEquals("A🚀", pipeline.prepareOffline(raw.replace("Desk", """A\uD83D\uDE80""")).second.nodes.single().name)
    }

    @Test fun repeatedNodesRemainOrderedAndProviderTotalsCountOnlyNewRows() = runBlocking<Unit> {
        val input = """
            proxies: [{name: Desk, type: http}, {name: Desk, type: http}, {name: Desk, type: socks5}]
            proxy-providers:
              one: {type: inline, payload: [{name: Desk, type: http}, {name: Home, type: http}]}
              two: {type: inline, payload: [{name: Home, type: http}, {name: Lab, type: http}]}
        """.trimIndent()
        val result = pipeline.prepare(input, "local://fixture")
        assertEquals(SubscriptionImportCounts(2, 2, 2, 4), result.counts)
        assertEquals(listOf("Desk", "Desk (2)", "Home", "Lab"), result.second.nodes.map { it.name })
        assertEquals(listOf("http", "socks5", "http", "http"), result.second.nodes.map { it.protocol })
    }

    @Test fun overBudgetRootNeverStartsChildFetchAndDuplicatesStillCountTowardRawLimit() = runBlocking<Unit> {
        var calls = 0
        val limited = ClashProviderResolver(fetch = {
            calls++
            SubscriptionFetchResult(payload, URI(it), "text/plain")
        })
        val row = mapOf("type" to "http", "name" to "Desk")
        val root = mapOf("proxies" to List(10_001) { row }, "proxy-providers" to
            mapOf("one" to mapOf("type" to "http", "url" to "https://fixture.invalid/list")))
        assertThrowsSuspending(SubscriptionImportException::class.java) {
            limited.expand(root, "fixture", "https://fixture.invalid/base")
        }
        assertEquals(0, calls)
        val full = root + ("proxies" to List(10_000) { row })
        assertThrowsSuspending(SubscriptionImportException::class.java) {
            limited.expand(full, "fixture", "https://fixture.invalid/base")
        }
    }
}

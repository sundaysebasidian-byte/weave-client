package io.weave.client.subscription

import java.util.Base64
import kotlin.random.Random

import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.runBlocking

/** Synthetic CMFA DocumentsProvider metadata shapes from pinned official Picker source. */
class ClientSourceMigrationTest {
    private val a = "/00000000-0000-0000-0000-000000000001"
    private val b = "/00000000-0000-0000-0000-000000000002"
    private val dir = "vnd.android.document/directory"
    private val payload = "proxies: [{name: fixture, type: socks5, server: example.test, port: 1080}]"
    private val pipeline = SubscriptionPreparation(ClashProviderResolver(fetch = { error("No fixture fetch") }), SubscriptionPayloadParser())
    private fun source(id: String, available: Boolean = true) = ClientSourceRecord(ClientSourceEntry(id, id, available), "local://fixture") { payload }

    @Test fun catalogueMirrorsOfficialUUIDPathsAndDoesNotOpenUnselectedContents() {
        val reads = mutableListOf<String>()
        val rows = CmfaProfileCatalogue.records("/", CmfaDocument("/", "Configurations", dir), { id ->
            when (id) {
                "/" -> listOf(CmfaDocument(a, "First", dir), CmfaDocument(b, "Second", dir))
                else -> listOf(CmfaDocument("$id/config.yaml", "config.yaml", "text/yaml"))
            }
        }, { id -> reads += id; payload })
        assertTrue(reads.isEmpty())
        val session = ClientSourceSession()
        val list = session.prepare("CMFA", rows)
        val selected = session.select(list.token, setOf(list.entries[1].id))
        assertEquals("Second", selected.single().entry.name)
        assertEquals(payload, selected.single().read())
        assertEquals(listOf("$b/config.yaml"), reads)
        assertFalse(list.toString().contains(a))
        assertFalse(list.toString().contains("config.yaml"))
    }

    @Test fun missingConfigIsDisabledAndSingleGrantedFolderIsSupported() {
        val rows = CmfaProfileCatalogue.records(a, CmfaDocument(a, "Single", dir), { emptyList() }, { error("No read") })
        assertEquals("Single", rows.single().entry.name)
        assertFalse(rows.single().entry.available)
        val session = ClientSourceSession(); val list = session.prepare("CMFA", rows)
        assertThrows(IllegalArgumentException::class.java) { session.select(list.token, setOf(list.entries.single().id)) }
    }

    @Test fun maliciousDocumentPathsCannotEscapeGrantedProfile() {
        for (id in listOf("/../private", "$a/providers", "/not-a-uuid", a + "/..")) {
            assertThrows(IllegalArgumentException::class.java) {
                CmfaProfileCatalogue.records(id, CmfaDocument(id, "Bad", dir), { emptyList() }, { error("No read") })
            }
        }
    }

    @Test fun fileProvidersAreMaterializedFromGrantedRelativePathsBeforePreparation() = runBlocking<Unit> {
        val raw = """proxy-providers:
  cache:
    type: file
    path: ./providers/cache.yaml
    override: {udp: true}
proxies: []
"""
        val paths = mutableListOf<String>()
        val resolved = CmfaProviderSnapshot.materialize(raw) { paths += it; payload }
        val prepared = pipeline.prepare(resolved, "local://user-selected-file")
        assertEquals(listOf("providers/cache.yaml"), paths)
        paths.clear()
        val wrapped = Base64.getEncoder().encodeToString(raw.toByteArray())
        val resolvedWrapped = CmfaProviderSnapshot.materialize(wrapped) { paths += it; payload }
        assertEquals(resolved, resolvedWrapped)
        assertEquals(listOf("providers/cache.yaml"), paths)
        assertEquals(1, prepared.counts.providers)
        assertEquals(1, prepared.counts.imported)
        assertTrue(prepared.first.contains("udp: true"))
        assertFalse(prepared.first.contains("proxy-providers"))
    }

    @Test fun cacheBudgetCountsUtf8BytesBeforeParsingOversizedUnicodeInput() {
        val root = "proxy-providers: {large: {type: file, path: providers/large.yaml}}"
        val child = "界".repeat(7 * 1024 * 1024)
        val failure = assertThrows(IllegalArgumentException::class.java) {
            CmfaProviderSnapshot.materialize(root) { child }
        }
        assertEquals("订阅内容超过大小限制",failure.message)
    }

    @Test fun nestedProviderMetadataKeepsTheOriginalInputAndReadsNoChild() {
        val raw = "metadata:\n  proxy-providers: {cache: {type: file, path: providers/unused.yaml}}\n$payload"
        val wrapped = Base64.getEncoder().encodeToString(raw.toByteArray())
        for (input in listOf(raw, wrapped)) {
            assertEquals(input, CmfaProviderSnapshot.materialize(input) { error("No provider read expected") })
        }
        assertThrows(SubscriptionImportException::class.java) {
            CmfaProviderSnapshot.materialize("proxy-providers:") { error("No provider read expected") }
        }
    }

    @Test fun providerTraversalAndRecursiveCollectionsAreRejectedBeforeAnySave() {
        for (path in listOf("../other", "/providers/cache", "providers/../cache", "providers//cache", "providers/a\\b", "providers/a:b", "providers/")) {
            assertThrows(IllegalArgumentException::class.java) { CmfaProviderSnapshot.safeProviderPath(path) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            CmfaProviderSnapshot.materialize("proxy-providers: {cache: {type: file, path: providers/cache.yaml}}") {
                "proxy-providers: {nested: {type: file, path: providers/again.yaml}}"
            }
        }
    }

    @Test fun indexedSelectionVisitsOnlyRequestedIdsAndPreservesCatalogueRecordIdentity() {
        val rows = List(256) { index ->
            ClientSourceRecord(ClientSourceEntry("id-$index", "Source $index", index != 128), "fixture") {
                error("Selecting metadata must not read a document")
            }
        }
        val session = ClientSourceSession()
        val catalogue = session.prepare("Fixture", rows)
        val requested = linkedSetOf("id-255", "id-63", "id-0")
        var membershipChecks = 0
        val ids = object : Set<String> by requested {
            override fun contains(element: String): Boolean {
                membershipChecks++
                return element in requested
            }
        }
        val selected = session.select(catalogue.token, ids)
        assertEquals(0, membershipChecks)
        assertEquals(3, selected.size)
        assertSame(rows[0], selected[0])
        assertSame(rows[63], selected[1])
        assertSame(rows[255], selected[2])
        assertThrows(IllegalArgumentException::class.java) { session.select(catalogue.token, setOf("id-128")) }
        assertThrows(IllegalArgumentException::class.java) { session.prepare("Duplicate", listOf(rows[0], rows[0])) }
        assertThrows(IllegalArgumentException::class.java) { session.select(catalogue.token, setOf("id-0")) }
    }

    @Test fun sourceCatalogueTokensReplaceExpireAndRejectUnknownOrTooManySelections() {
        var now = 0L
        val session = ClientSourceSession { now }
        val old = session.prepare("CMFA", listOf(source("one")))
        val current = session.prepare("CMFA", (1..21).map { source("$it") })
        assertThrows(IllegalArgumentException::class.java) { session.select(old.token, setOf("one")) }
        for (ids in listOf(emptySet(), setOf("unknown"), (1..21).map { "$it" }.toSet()))
            assertThrows(IllegalArgumentException::class.java) { session.select(current.token, ids) }
        now = 300_000_000_000L
        assertThrows(IllegalArgumentException::class.java) { session.select(current.token, setOf("1")) }
    }

    @Test fun selectedBatchMetadataExcludesSecretsAndConfirmationCannotReplay() = runBlocking<Unit> {
        val session = MigrationBatchSession()
        val first = PreparedSourceMigration("First", "https://example.test/?token=synthetic-secret", pipeline.prepare(payload, "local://fixture"))
        val second = first.copy(name = "Second", source = "local://user-selected-file")
        val preview = session.prepare(listOf(first, second))
        assertEquals(listOf("First", "Second"), preview.entries.map { it.name })
        assertTrue(preview.entries.first().remote); assertFalse(preview.entries.last().remote)
        assertFalse(preview.toString().contains("synthetic-secret"))
        assertEquals(listOf(first, second), session.consume(preview.token))
        assertThrowsSuspending(IllegalArgumentException::class.java) { session.consume(preview.token) }
    }

    @Test fun pendingBatchClearsOnCancelReplacementAndExpiry() = runBlocking<Unit> {
        var now = 0L; val session = MigrationBatchSession { now }
        val record = PreparedSourceMigration("First", "local://fixture", pipeline.prepare(payload, "local://fixture"))
        val old = session.prepare(listOf(record)); val new = session.prepare(listOf(record))
        assertThrowsSuspending(IllegalArgumentException::class.java) { session.consume(old.token) }
        session.clear(); assertThrowsSuspending(IllegalArgumentException::class.java) { session.consume(new.token) }
        val expired = session.prepare(listOf(record)); now = 300_000_000_000L
        assertThrowsSuspending(IllegalArgumentException::class.java) { session.consume(expired.token) }
    }

    @Test fun capabilitiesRecognizeOnlyVerifiedOfficialPackages() {
        assertEquals("com.github.metacubex.clash.meta.files", ClientSourceCapabilities.cmfaAuthority("com.github.metacubex.clash.meta"))
        assertNull(ClientSourceCapabilities.cmfaAuthority("com.v2ray.ang"))
        assertFalse(ClientSourceCapabilities.isCmfaAuthority("malicious.files"))
        assertTrue(ClientSourceCapabilities.isKaring("com.nebula.karing"))
        assertFalse(ClientSourceCapabilities.isKaring("x2ray"))
    }

    @Test fun utf8BudgetMatchesJavaAcrossSurrogateBoundariesAndPayloads() {
        assertArrayEquals(byteArrayOf('?'.code.toByte()), "\uD800".toByteArray(Charsets.UTF_8))
        val symbols = listOf("", "A", "é", "路", "🚇", "\uD800", "\uDC00")
        for (first in symbols) for (second in symbols) for (third in symbols) {
            for (payloads in listOf(listOf(first + second + third), listOf(first, second, third))) {
                val bytes = payloads.sumOf { it.toByteArray(Charsets.UTF_8).size.toLong() }
                assertTrue(fitsMigrationUtf8Budget(payloads.asSequence(), bytes))
                if (bytes > 0) assertFalse(fitsMigrationUtf8Budget(payloads.asSequence(), bytes - 1))
            }
        }
    }

    @Test fun batchAcceptsExactBudgetAndRejectsOneExtraByte() = runBlocking<Unit> {
        val normalized = pipeline.prepare(payload, "local://fixture")
        val oneMiB = 1024 * 1024
        val base = normalized.first + "\n#"
        val text = base + "x".repeat(oneMiB - base.toByteArray(Charsets.UTF_8).size)
        val records = List(20) { index ->
            PreparedSourceMigration("Local $index", "local://fixture", normalized.copy(first = text))
        }
        val session = MigrationBatchSession()
        val accepted = session.prepare(records)
        assertEquals(20, accepted.entries.size)
        val extra = records.last().copy(prepared = normalized.copy(first = text + "x"))
        val error = assertThrows(IllegalArgumentException::class.java) {
            session.prepare(records.dropLast(1) + extra)
        }
        assertEquals("订阅内容超过大小限制", error.message)
        assertThrows(IllegalArgumentException::class.java) { session.consume(accepted.token) }
    }

    @Test fun batchReviewKeepsSelectedDocumentIdentityWhenDisplayNamesAreEqual() = runBlocking {
        val available = listOf(1, 2, 3, 4)
        for (seed in 0 until 32) {
            val reads = mutableListOf<Int>()
            val order = available.shuffled(Random(seed))
            val chosen = (order.take(1 + seed % order.size)).reversed().toSet()
            val records = order.map { id ->
                ClientSourceRecord(ClientSourceEntry("id-$id", "Same display name"), "local://fixture-$id") {
                    reads += id
                    payload.replace("name: fixture", "name: '文𠮷-$id'")
                }
            }
            val source = ClientSourceSession()
            val review = MigrationBatchSession()
            val catalogue = source.prepare("Documents", records)
            val selection = source.select(catalogue.token, chosen.map { "id-$it" }.toSet())
            assertTrue("selection must not read documents", reads.isEmpty())
            val batch = review.prepare(selection.map {
                PreparedSourceMigration(it.entry.name, it.source, pipeline.prepareOffline(it.read()))
            })
            assertEquals("seed=$seed", order.filter(chosen::contains), reads)
            val accepted = review.consume(batch.token)
            assertEquals(reads.map { "local://fixture-$it" }, accepted.map { it.source })
            assertEquals(reads.map { "文𠮷-$it" }, accepted.map {
                SubscriptionPayloadParser().parse(it.prepared.first).nodes.single().name
            })
            assertEquals(batch.entries.map { it.counts }, accepted.map { it.prepared.counts })
            assertThrows(IllegalArgumentException::class.java) { review.consume(batch.token) }
        }
    }
}

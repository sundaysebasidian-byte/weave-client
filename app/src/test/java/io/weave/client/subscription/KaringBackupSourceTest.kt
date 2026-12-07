package io.weave.client.subscription

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.runBlocking

class KaringBackupSourceTest {
    private val pipeline = SubscriptionPreparation(ClashProviderResolver(fetch = { error("No remote fixture fetch") }), SubscriptionPayloadParser())
    private fun official(): ByteArray = javaClass.getResourceAsStream("/karing-official-1.2.25.2802-synthetic.backup.zip")!!.readBytes()
    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip -> entries.forEach { (name, value) -> zip.putNextEntry(ZipEntry(name)); zip.write(value); zip.closeEntry() } }
    }.toByteArray()
    private fun group(id: String = "one", options: String = "") = """{"groupid":"$id","remark":"Synthetic","servers":[{"type":"socks","tag":"Fixture","server":"127.0.0.1","server_port":1080$options}]}"""
    private fun backup(items: String): ByteArray = zip("karing_subscribe.json" to "{\"items\":[$items]}".toByteArray())

    @Test fun cancellingWhileScanningAnUnusedEntryClosesTheArchiveWithoutParsingTheIndex() {
        val bytes = zip("unused.bin" to ByteArray(128 * 1024), "karing_subscribe.json" to byteArrayOf())
        var closed = false
        val stream = object : java.io.ByteArrayInputStream(bytes) {
            override fun close() { closed = true; super.close() }
        }
        var checkpoints = 0
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            KaringBackupSource().catalogue(stream) {
                if (++checkpoints == 4) throw java.util.concurrent.CancellationException()
            }
        }
        assertEquals(4, checkpoints)
        assertTrue(closed)
    }

    @Test fun archiveIndexAcceptsUtf8BomAndRejectsInvalidBytesWithoutReadingCopies() {
        val text = "\uFEFF{\"items\":[${group()}]}"
        val valid = zip("other.dat" to ByteArray(32000), "karing_subscribe.json" to text.toByteArray())
        assertTrue(KaringBackupSource().catalogue(valid.inputStream()).single().entry.available)
        val broken = zip("karing_subscribe.json" to (text.toByteArray() + 0xFF.toByte()))
        assertThrows(SubscriptionImportException::class.java) { KaringBackupSource().catalogue(broken.inputStream()) }
    }

    @Test fun largeMixedSchemaKeepsUnsupportedRecordsUnavailable() {
        val tls = ""","tls":{"enabled":true,"server_name":"fixture.test","insecure":false}"""
        val rows = (0 until 100).joinToString(",") { group(it.toString(), if (it % 2 == 0) tls else ""","tls":{"insecure":"no"}""") }
        val catalogue = KaringBackupSource().catalogue(backup(rows).inputStream())
        assertEquals((0 until 100).map { it % 2 == 0 }, catalogue.map { it.entry.available })
    }

    @Test fun nestedJsonRoundTripsUnicodeControlsAndPreservesOrdering() {
        val text = linkedMapOf("名字" to listOf("\u0000\u001f\t\n\r\\\"", "🪢"), "flags" to mapOf("x" to false))
        assertEquals(text, ClashYamlCodec.read(KaringDataJson.encode(text)))
        assertTrue(KaringDataJson.encode(text).startsWith("{\"名字\":"))
        assertThrows(IllegalArgumentException::class.java) { KaringDataJson.encode(listOf(Double.NaN)) }
    }

    @Test fun catalogueAgreesWithTheImportConverterOnRequiredServerDetails() = runBlocking<Unit> {
        val required = mapOf(
            "http" to emptyMap(), "socks" to emptyMap(),
            "vless" to mapOf("uuid" to "fixture-id"), "vmess" to mapOf("uuid" to "fixture-id"),
            "trojan" to mapOf("password" to "fixture"), "hysteria2" to mapOf("password" to "fixture"),
            "shadowsocks" to mapOf("method" to "aes-128-gcm", "password" to "fixture"),
            "tuic" to mapOf("uuid" to "fixture-id", "password" to "fixture"),
        )
        val common = mapOf("server" to "example.invalid", "server_port" to 443)
        for ((kind, auth) in required) {
            val complete = common + auth + mapOf("type" to kind, "tag" to kind)
            val entry = mapOf("groupid" to "candidate", "servers" to listOf(complete))
            val record = KaringBackupSource().catalogue(backup(KaringDataJson.encode(entry)).inputStream()).single()
            assertTrue(kind, record.entry.available)
            assertEquals(1, pipeline.prepare(record.read(), record.source).counts.imported)

            for (field in auth.keys + "server") {
                for (incomplete in listOf(complete - field, complete + (field to "  "))) {
                    val partial = mapOf("groupid" to "mixed", "servers" to listOf(complete, incomplete))
                    val raw = KaringDataJson.encode(mapOf("outbounds" to listOf(incomplete)))
                    assertTrue("$kind without $field", runCatching { pipeline.prepare(raw, record.source) }.isFailure)
                    val records = KaringBackupSource().catalogue(backup(KaringDataJson.encode(partial) + "," + group()).inputStream())
                    assertFalse("$kind without $field must disable the whole mixed group", records.first().entry.available)
                    assertTrue(runCatching { records.first().read() }.isFailure)
                    assertTrue("unrelated group remains selectable", records.last().entry.available)
                }
            }
        }
    }

    @Test fun verifiedOfficialExportShapeYieldsRealGroupsAndOneExactNode() = runBlocking<Unit> {
        val records = KaringBackupSource().catalogue(official().inputStream())
        assertEquals(2, records.size)
        assertEquals("Custom", records.first().entry.name)
        assertFalse(records.first().entry.available)
        val imported = records.last()
        assertEquals("WeaveSynthetic109-A.yaml", imported.entry.name)
        assertTrue(imported.entry.available)
        assertEquals("local://user-selected-file", imported.source)
        val prepared = pipeline.prepare(imported.read(), imported.source)
        assertEquals(SubscriptionFormat.SING_BOX_JSON, prepared.inputFormat)
        assertEquals(1, prepared.counts.imported)
        assertEquals("Synthetic-A", prepared.second.nodes.single().name)
        assertFalse(imported.read().contains("groupid"))
        assertFalse(imported.read().contains("data/user"))
    }

    @Test fun multipleActualGroupsCanBeSelectedWithoutReadingOtherContentsOrFetchingUrls() = runBlocking<Unit> {
        val records = KaringBackupSource().catalogue(backup(group("one") + "," + group("two")).inputStream())
        val session = ClientSourceSession(); val list = session.prepare("Karing", records)
        val selected = session.select(list.token, records.map { it.entry.id }.toSet())
        assertEquals(2, selected.size)
        val batch = MigrationBatchSession().prepare(selected.map { PreparedSourceMigration(it.entry.name, it.source, pipeline.prepare(it.read(), it.source)) })
        assertEquals(listOf(1, 1), batch.entries.map { it.counts.imported })
        assertTrue(batch.entries.none { it.remote })
    }

    @Test fun fileTypeOrFilenameAloneCannotProduceAnInventedCatalogue() {
        for (bytes in listOf("plain text".toByteArray(), zip("profiles.json" to "{}".toByteArray()), zip("karing_subscribe.json" to "{\"profiles\":[]}".toByteArray())))
            assertTrue(runCatching { KaringBackupSource().catalogue(bytes.inputStream()) }.isFailure)
    }

    @Test fun maliciousArchivePathsNeverExtractOrResolveSourceAppPrivatePaths() {
        for (name in listOf("../private", "/data/user/private", "a/../b", "a\\b", "a:b", "a//b"))
            assertTrue(runCatching { KaringBackupSource().catalogue(zip(name to byteArrayOf(1)).inputStream()) }.isFailure)
    }

    @Test fun tooManyEntriesAndOversizeDecompressionAreBounded() {
        val many = (1..129).map { "file$it" to byteArrayOf(1) }.toTypedArray()
        assertTrue(runCatching { KaringBackupSource().catalogue(zip(*many).inputStream()) }.isFailure)
        assertTrue(runCatching { KaringBackupSource().catalogue(zip("karing_subscribe.json" to ByteArray(6 * 1024 * 1024) { 32 }).inputStream()) }.isFailure)
        assertTrue(runCatching { KaringBackupSource().catalogue(zip("unrelated" to ByteArray(21 * 1024 * 1024)).inputStream()) }.isFailure)
    }

    @Test fun unknownNetworkOptionsDisableWholeGroupInsteadOfDroppingNodesOrOptions() {
        for (options in listOf(",\"password\":[\"bad\"]", ",\"tls\":{\"enabled\":\"true\"}", ",\"multiplex\":{\"enabled\":true}", ",\"tls\":{\"enabled\":true,\"utls\":{\"enabled\":true}}", ",\"transport\":{\"type\":\"httpupgrade\"}")) {
            val record = KaringBackupSource().catalogue(backup(group(options = options)).inputStream()).single()
            assertFalse(record.entry.available)
            assertTrue(record.entry.reason!!.contains("未支持"))
            assertTrue(runCatching { record.read() }.isFailure)
        }
    }

    @Test fun malformedGroupsAndDuplicateGroupIdsAreRejected() {
        for (items in listOf(group("same") + "," + group("same"), "{\"groupid\":\"one\",\"servers\":{}}", "{\"servers\":[]}", "null"))
            assertTrue(runCatching { KaringBackupSource().catalogue(backup(items).inputStream()) }.isFailure)
    }

    @Test fun malformedUtf8AndCorruptedZipCannotProduceChoices() {
        assertTrue(runCatching { KaringBackupSource().catalogue(zip("karing_subscribe.json" to byteArrayOf(0xc3.toByte(), 0x28)).inputStream()) }.isFailure)
        val bytes = official().copyOf(20)
        assertTrue(runCatching { KaringBackupSource().catalogue(bytes.inputStream()) }.isFailure)
    }

    @Test fun dataOnlyJsonEncoderPreservesEscapesAndRejectsNonFiniteValues() {
        val map = mapOf("text" to "quote\"\\line\n\t😀", "items" to listOf(1, true, null))
        assertEquals(map, ClashYamlCodec.read(KaringDataJson.encode(map)))
        assertThrows(IllegalArgumentException::class.java) { KaringDataJson.encode(Double.NaN) }
    }
}

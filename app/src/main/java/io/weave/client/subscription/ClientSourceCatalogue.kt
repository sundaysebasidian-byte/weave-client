package io.weave.client.subscription

import java.util.UUID

/** Safe list metadata only: source document IDs, URLs and node credentials stay out of UI state. */
data class ClientSourceEntry(val id: String, val name: String, val available: Boolean = true, val reason: String? = null)
data class ClientSourceCatalogue(val token: String, val sourceName: String, val entries: List<ClientSourceEntry>)
data class MigrationBatchPreview(val token: String, val entries: List<MigrationPreview>)

internal data class ClientSourceRecord(val entry: ClientSourceEntry, val source: String, val expectedNodes: Int? = null,
    private val readChecked: ((() -> Unit) -> String)? = null, val read: () -> String,
) {
    fun readOwned(checkActive: () -> Unit): String {
        checkActive()
        val value = if (readChecked != null) readChecked.invoke(checkActive) else read()
        checkActive()
        return value
    }
    override fun toString() = "ClientSourceRecord"
}
internal data class PreparedSourceMigration(val name: String, val source: String, val prepared: PreparedSubscription) {
    override fun toString() = "PreparedSourceMigration"
}

/** Only one source catalogue; replacing/resetting it makes old selection handles unusable. */
internal class ClientSourceSession(private val clock: () -> Long = System::nanoTime) {
    private var catalogue: ClientSourceCatalogue? = null
    private var records = emptyList<ClientSourceRecord>()
    private var ordinalById = emptyMap<String, Int>()
    private var expiresAt = 0L
    @Synchronized fun prepare(sourceName: String, values: List<ClientSourceRecord>): ClientSourceCatalogue {
        clear()
        require(values.size <= 256) { "订阅文件格式无效" }
        val entries = ArrayList<ClientSourceEntry>(values.size)
        val ordered = ArrayList<ClientSourceRecord>(values.size)
        val ordinals = HashMap<String, Int>(values.size * 4 / 3 + 1)
        for (record in values) {
            require(ordinals.put(record.entry.id, ordered.size) == null) { "订阅文件格式无效" }
            entries.add(record.entry)
            ordered.add(record)
        }
        records = ordered
        ordinalById = ordinals
        return ClientSourceCatalogue(UUID.randomUUID().toString(), sourceName, entries).also {
            catalogue = it; expiresAt = clock() + 300_000_000_000L
        }
    }
    @Synchronized fun select(token: String, ids: Set<String>): List<ClientSourceRecord> {
        require(catalogue?.token == token && clock() < expiresAt) { "预览已失效，请重新获取" }
        require(ids.isNotEmpty() && ids.size <= 20) { "请选择有效的订阅，最多 20 个" }
        val selected = IntArray(ids.size)
        var index = 0
        for (id in ids) {
            val ordinal = ordinalById[id]
            require(ordinal != null && records[ordinal].entry.available) { "请选择有效的订阅，最多 20 个" }
            selected[index++] = ordinal
        }
        // At most 20 ordinals; use their original positions instead of walking the whole catalogue.
        selected.sort()
        return selected.map { records[it] }
    }
    @Synchronized fun clear() {
        catalogue = null
        records = emptyList()
        ordinalById = emptyMap()
        expiresAt = 0
    }
}

/** Whole selected batch is prepared before any write and consumed only once. */
internal class MigrationBatchSession(private val clock: () -> Long = System::nanoTime) {
    private var preview: MigrationBatchPreview? = null
    private var records = emptyList<PreparedSourceMigration>()
    private var expiresAt = 0L
    @Synchronized fun prepare(values: List<PreparedSourceMigration>): MigrationBatchPreview {
        clear()
        require(values.isNotEmpty() && values.size <= 20) { "请选择有效的订阅，最多 20 个" }
        require(values.all { it.prepared.second.nodeCount > 0 }) { "订阅中没有可用节点" }
        require(fitsMigrationUtf8Budget(values.asSequence().map { it.prepared.first }, 20L * 1024 * 1024)) {
            "订阅内容超过大小限制"
        }
        records = values.toList()
        val entries = values.map { value -> MigrationPreview(UUID.randomUUID().toString(), value.name,
            value.prepared.inputFormat, value.prepared.second.protocols, value.prepared.counts,
            value.source.startsWith("https://", true)) }
        return MigrationBatchPreview(UUID.randomUUID().toString(), entries).also {
            preview = it; expiresAt = clock() + 300_000_000_000L
        }
    }
    @Synchronized fun consume(token: String): List<PreparedSourceMigration> {
        require(preview?.token == token && clock() < expiresAt) { "预览已失效，请重新获取" }
        return records.also { clear() }
    }
    @Synchronized fun clear() { preview = null; records = emptyList(); expiresAt = 0 }
}

object ClientSourceCapabilities {
    private val cmfaPackages = setOf("com.github.metacubex.clash", "com.github.metacubex.clash.meta", "com.github.metacubex.clash.alpha")
    fun cmfaAuthority(packageName: String): String? = packageName.takeIf { it in cmfaPackages }?.plus(".files")
    fun isCmfaAuthority(authority: String?): Boolean = cmfaPackages.any { "$it.files" == authority }
    fun isKaring(packageName: String): Boolean = packageName == "com.nebula.karing"
}

private val utf8ReplacementBytes = Charsets.UTF_8.newEncoder().replacement().size.toLong()

/** Count the same bytes as String.toByteArray(UTF_8), without allocating a payload-sized array. */
internal fun fitsMigrationUtf8Budget(payloads: Sequence<String>, limit: Long): Boolean {
    var remaining = limit
    for (payload in payloads) {
        var offset = 0
        while (offset < payload.length) {
            val char = payload[offset++]
            val bytes = when {
                char.code < 0x80 -> 1L
                char.code < 0x800 -> 2L
                char.isHighSurrogate() && offset < payload.length && payload[offset].isLowSurrogate() -> {
                    offset++
                    4L
                }
                char.isHighSurrogate() || char.isLowSurrogate() -> utf8ReplacementBytes
                else -> 3L
            }
            if (bytes > remaining) return false
            remaining -= bytes
        }
    }
    return remaining >= 0
}

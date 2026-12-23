package io.weave.client.subscription

import io.weave.client.subscription.convert.ClashNodes
import io.weave.client.subscription.convert.ConvertedNodes
import io.weave.client.subscription.convert.SkipReason
import io.weave.client.subscription.convert.SkippedNode
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Counts only: contains no addresses, node names, subscription tokens, or credentials. */
data class SubscriptionImportCounts(
    val root: Int, val providers: Int, val collections: Int, val imported: Int,
    /** Entries of the source that were left out. Every one of them has a reason. */
    val skipped: Map<SkipReason, Int> = emptyMap(),
) {
    val skippedTotal: Int get() = skipped.values.sum()

    /** Builds before skipping existed wrote, and still read, only the first four numbers. */
    fun encode(): String = (listOf(root, providers, collections, imported) +
        if (skipped.isEmpty()) emptyList() else SkipReason.entries.map { skipped[it] ?: 0 }).joinToString(",")

    companion object {
        fun decode(value: String): SubscriptionImportCounts? {
            val numbers = value.split(',').map { it.toIntOrNull()?.takeIf { number -> number >= 0 } ?: return null }
            if (numbers.size < 4) return null
            return SubscriptionImportCounts(numbers[0], numbers[1], numbers[2], numbers[3],
                SkipReason.entries.zip(numbers.drop(4)).filter { it.second > 0 }.toMap())
        }
    }
}

internal data class PreparedSubscription(
    val first: String,
    val second: ParsedSubscription,
    val counts: SubscriptionImportCounts,
    val inputFormat: SubscriptionFormat,
    val skipped: List<SkippedNode> = emptyList(),
) {
    override fun toString() = "PreparedSubscription(format=$inputFormat, counts=$counts)"
}

/** The same data-only pipeline is used by URL, file, QR, and LAN imports and updates. */
internal class SubscriptionPreparation(private val resolver: ClashProviderResolver, private val parser: SubscriptionPayloadParser) {
    suspend fun prepare(payload: String, source: String): PreparedSubscription = normalize(payload, source)

    /** Files exported by Weave already contain materialized nodes. Do not resolve or fetch. */
    suspend fun prepareOffline(payload: String): PreparedSubscription = normalize(payload, null)

    private suspend fun normalize(input: String, source: String?): PreparedSubscription {
        currentCoroutineContext().ensureActive()
        val document = ClashSubscriptionDocument.unwrap(input)
        parser.rejectHtml(document)
        val root = ClashSubscriptionDocument.readRoot(document) { ClashYamlCodec.read(ClashRuleBlock.skip(it)) }
        if (source == null && root?.containsKey("proxy-providers") == true) {
            throw SubscriptionImportException("离线订阅文件不能下载节点集合")
        }
        val expanded = if (source != null && root != null) resolver.expand(root, document, source) else null
        // Files that Weave wrote itself keep their names, since stored choices refer to them.
        fun named(converted: ConvertedNodes) = if (source == null) converted else converted.withUniqueNames()
        val native = if (expanded != null) ConvertedNodes(expanded.nodes, expanded.skipped)
            else root?.takeIf { it.containsKey("proxies") }?.let(ClashNodes::read)
        val import = if (native != null) parser.prepareClashNodes(named(native), expanded != null)
            else parser.convert(input, ::named)
        val parsed = import.parsed
        val normalized = import.payload
        // Exports/checkpoints often already are our exact canonical text. Only reuse the
        // bounded source parse if the writer produced character-for-character identical data.
        // All converted, sanitized or expanded payloads are still reopened before publication.
        val stored = if (expanded == null && native != null && normalized == input) parsed else parser.parse(normalized)
        currentCoroutineContext().ensureActive()
        check(expanded == null || expanded.rootNodes + expanded.providerNodes == stored.nodeCount) {
            "订阅规范化前后节点不一致，已停止保存"
        }
        check(parsed.nodes == stored.nodes) {
            "订阅规范化前后节点不一致，已停止保存"
        }
        return PreparedSubscription(normalized, stored, SubscriptionImportCounts(
            expanded?.rootNodes ?: parsed.nodeCount, expanded?.providerNodes ?: 0,
            expanded?.collections ?: 0, stored.nodeCount,
            parsed.skipped.groupingBy(SkippedNode::reason).eachCount(),
        ), parsed.format, parsed.skipped)
    }
}

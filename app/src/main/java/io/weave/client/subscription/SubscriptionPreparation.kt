package io.weave.client.subscription

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Counts only: contains no addresses, node names, subscription tokens, or credentials. */
data class SubscriptionImportCounts(val root: Int, val providers: Int, val collections: Int, val imported: Int)

internal data class PreparedSubscription(
    val first: String,
    val second: ParsedSubscription,
    val counts: SubscriptionImportCounts,
    val inputFormat: SubscriptionFormat,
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
        val nodes = expanded?.nodes ?: root?.takeIf { it.containsKey("proxies") }?.let(ClashYamlCodec::nodes)
        val (parsed, normalized) = if (nodes != null) parser.prepareClashNodes(nodes, expanded != null) else {
            val metadata = parser.parse(input)
            metadata to parser.normalizeForMihomo(input, metadata)
        }
        // Exports/checkpoints often already are our exact canonical text. Only reuse the
        // bounded source parse if the writer produced character-for-character identical data.
        // All converted, sanitized or expanded payloads are still reopened before publication.
        val stored = if (expanded == null && nodes != null && normalized == input) parsed else parser.parse(normalized)
        currentCoroutineContext().ensureActive()
        check(expanded == null || expanded.rootNodes + expanded.providerNodes == stored.nodeCount) {
            "订阅规范化前后节点不一致，已停止保存"
        }
        check(parsed.nodeCount == stored.nodeCount &&
            (parsed.format != SubscriptionFormat.CLASH_YAML || parsed.nodes == stored.nodes)) {
            "订阅规范化前后节点不一致，已停止保存"
        }
        return PreparedSubscription(normalized, stored, SubscriptionImportCounts(
            expanded?.rootNodes ?: parsed.nodeCount, expanded?.providerNodes ?: 0,
            expanded?.collections ?: 0, stored.nodeCount,
        ), parsed.format)
    }
}

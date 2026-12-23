package io.weave.client.subscription.convert

import io.weave.client.subscription.BoundedJsonReader
import io.weave.client.subscription.ClashSubscriptionDocument
import io.weave.client.subscription.ClashYamlCodec
import io.weave.client.subscription.SubscriptionFormat
import io.weave.client.subscription.SubscriptionImportException
import io.weave.client.subscription.decodeWholeSubscriptionEnvelope
import java.nio.charset.CharacterCodingException

/**
 * Recognizes a subscription's format and hands it to that format's reader.
 *
 * [FORMATS] is the complete list and is tried in order, so a new format needs one reader and one
 * line here. Readers only see plain text: Base64 envelopes and byte order marks are removed first.
 */
internal object NodeDocuments {
    /** Returns null when the text is another format. A recognized but unusable document throws. */
    private class Format(val id: SubscriptionFormat, val read: (Document) -> ConvertedNodes?)

    /** The JSON root is shared by several formats and parsed at most once. */
    private class Document(val text: String) {
        val json: Any? by lazy(LazyThreadSafetyMode.NONE) {
            if (text.startsWith('{') || text.startsWith('[') || text.startsWith("//") || text.startsWith("/*")) {
                BoundedJsonReader.parseDocument(text)
            } else null
        }

        @Suppress("UNCHECKED_CAST")
        val objects: List<Fields> get() = when (val root = json) {
            is Map<*, *> -> listOf(root as Fields)
            is List<*> -> root.filterIsInstance<Map<*, *>>() as List<Fields>
            else -> emptyList()
        }
    }

    private val FORMATS = listOf(
        Format(SubscriptionFormat.CLASH_YAML) { document ->
            ClashSubscriptionDocument.readRootWithKey(document.text, "proxies")?.let(ClashNodes::read)
        },
        Format(SubscriptionFormat.WIREGUARD_CONF) { document ->
            if (WireGuardConfReader.matches(document.text)) WireGuardConfReader.read(document.text) else null
        },
        Format(SubscriptionFormat.OPENVPN_CONF) { document ->
            if (OpenVpnReader.matches(document.text)) OpenVpnReader.read(document.text) else null
        },
        Format(SubscriptionFormat.SING_BOX_JSON) { document ->
            document.objects.firstOrNull(SingBoxReader::matches)?.let(SingBoxReader::read)
        },
        Format(SubscriptionFormat.V2RAY_JSON) { document ->
            document.objects.filter(XrayReader::matches).takeIf { it.isNotEmpty() }?.let(XrayReader::read)
        },
        Format(SubscriptionFormat.SIP008_JSON) { document -> Sip008Reader.servers(document.json)?.let(Sip008Reader::read) },
        Format(SubscriptionFormat.URI_LIST) { document ->
            if (ShareLinkReader.looksLikeList(document.text)) ShareLinkReader.read(document.text) else null
        },
    )

    fun read(input: String): Pair<SubscriptionFormat, ConvertedNodes> {
        var text = clean(input)
        if (text.isEmpty()) throw SubscriptionImportException("订阅内容为空")
        repeat(MAX_ENVELOPES) {
            rejectWebPage(text)
            val document = Document(text)
            for (format in FORMATS) format.read(document)?.let { return format.id to it }
            text = decode(text)
        }
        rejectWebPage(text)
        val document = Document(text)
        for (format in FORMATS) format.read(document)?.let { return format.id to it }
        throw SubscriptionImportException("未识别到受支持的节点或配置")
    }

    fun rejectWebPage(text: String) {
        if (!text.startsWith('<')) return
        val start = text.take(512).lowercase()
        if (start.startsWith("<!doctype html") || "<html" in start) {
            throw SubscriptionImportException("订阅地址返回的是网页，不是节点配置；请复制完整的 Clash 订阅链接")
        }
    }

    private fun clean(text: String): String = text.trim().removePrefix("\uFEFF").trimStart()

    private fun decode(text: String): String = try {
        clean(decodeWholeSubscriptionEnvelope(text))
    } catch (_: CharacterCodingException) {
        throw SubscriptionImportException("订阅文本不是有效 UTF-8")
    } catch (_: IllegalArgumentException) {
        throw SubscriptionImportException("订阅既不是配置，也不是有效的 Base64 节点列表")
    }

    /** Some panels encode an already encoded list. */
    private const val MAX_ENVELOPES = 2
}

/**
 * Nodes that are already in the core's own format. They are kept as written, including types that
 * the bundled core does not know yet; only entries that cannot be a node are left out.
 */
internal object ClashNodes {
    fun read(root: Map<String, Any?>): ConvertedNodes = usable(ClashYamlCodec.nodeEntries(root))

    fun usable(entries: List<Any?>, mayBeEmpty: Boolean = false): ConvertedNodes {
        val skipped = ArrayList<SkippedNode>()
        val nodes = ArrayList<Map<String, Any?>>(entries.size)
        for (entry in entries) {
            @Suppress("UNCHECKED_CAST") val node = entry as? Map<String, Any?>
            val name = node?.get("name")?.takeIf { it is String || it is Number || it is Boolean }?.toString()?.takeIf(String::isNotBlank)
            val type = (node?.get("type") as? String)?.takeIf(String::isNotBlank)
            when {
                node == null -> skipped += SkippedNode(null, SkipReason.MALFORMED)
                name == null || type == null -> skipped += SkippedNode(name, SkipReason.INCOMPLETE)
                else -> nodes += canonical(node, name, type)
            }
        }
        if (nodes.isEmpty() && skipped.isNotEmpty() && !mayBeEmpty) throw SubscriptionImportException("节点缺少名称或协议类型")
        return ConvertedNodes(nodes, skipped)
    }

    /** The core skips a node whose name is a number and matches types with their exact case. */
    private fun canonical(node: Map<String, Any?>, name: String, type: String): Map<String, Any?> {
        val lower = type.trim().lowercase()
        if (node["name"] is String && lower == type) return node
        return LinkedHashMap(node).apply { put("name", name); put("type", lower) }
    }
}

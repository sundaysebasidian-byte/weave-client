package io.weave.client.subscription

import io.weave.client.subscription.convert.ClashNodes
import io.weave.client.subscription.convert.ConvertedNodes
import io.weave.client.subscription.convert.NodeDocuments
import io.weave.client.subscription.convert.QuotedNodeYaml
import io.weave.client.subscription.convert.SkippedNode

enum class SubscriptionFormat {
    URI_LIST,
    CLASH_YAML,
    SING_BOX_JSON,
    V2RAY_JSON,
    SIP008_JSON,
    WIREGUARD_CONF,
    OPENVPN_CONF,
}

data class ParsedSubscription(
    val format: SubscriptionFormat,
    val nodeCount: Int,
    val protocols: Set<String>,
    val nodes: List<ParsedNode>,
    /** Entries that could not be used. Everything else was imported. */
    val skipped: List<SkippedNode> = emptyList(),
)

data class ParsedNode(
    val name: String,
    val protocol: String,
)

open class SubscriptionImportException(
    message: String,
    cause: Throwable? = null,
) : IllegalArgumentException(message, cause)

/**
 * Entry point to everything a subscription can contain.
 *
 * Formats, protocols and core-specific keys live in the `convert` package; this class turns their
 * result into the metadata shown to the user and the node-only YAML that is stored. Control-plane
 * sections of an imported configuration never get past it, and messages never quote its contents.
 */
class SubscriptionPayloadParser {
    internal class Import(val parsed: ParsedSubscription, val payload: String)

    fun parse(input: String): ParsedSubscription {
        val (format, converted) = NodeDocuments.read(input)
        return metadata(format, converted)
    }

    fun normalizeForMihomo(input: String): String = convert(input).payload

    internal fun convert(input: String, change: (ConvertedNodes) -> ConvertedNodes = { it }): Import {
        val (format, original) = NodeDocuments.read(input)
        val converted = change(original)
        val payload = if (format == SubscriptionFormat.CLASH_YAML) ClashYamlCodec.write(mapOf("proxies" to converted.nodes))
            else QuotedNodeYaml.write(converted.nodes)
        return Import(metadata(format, converted), payload)
    }

    /** Only actual node objects, never source control-plane sections, enter the saved provider. */
    internal fun prepareClashNodes(converted: ConvertedNodes, materialized: Boolean): Import {
        var emittedAnchor = false
        fun noteAnchor() { emittedAnchor = true }
        val payload = ClashYamlCodec.write(mapOf("proxies" to converted.nodes), if (materialized) ::noteAnchor else null)
        if (emittedAnchor) {
            // A repeated child or an override may share collection objects. Expand actual
            // serialized aliases using the original bounded reader, then write independent data.
            val detached = ClashYamlCodec.nodes(ClashYamlCodec.read(payload))
            return Import(
                metadata(SubscriptionFormat.CLASH_YAML, ConvertedNodes(detached, converted.skipped)),
                ClashYamlCodec.write(mapOf("proxies" to detached)),
            )
        }
        return Import(metadata(SubscriptionFormat.CLASH_YAML, converted), payload)
    }

    /** The nodes of a stored subscription. Records from older builds may still be in their source format. */
    internal fun runtimeNodes(input: String): List<Map<String, Any?>> {
        val root = ClashSubscriptionDocument.readRootWithKey(ClashSubscriptionDocument.unwrap(input), "proxies")
        return (if (root != null) ClashNodes.read(root) else NodeDocuments.read(input).second).nodes
    }

    private fun metadata(format: SubscriptionFormat, converted: ConvertedNodes): ParsedSubscription {
        val nodes = converted.nodes.map { ParsedNode(it["name"].toString(), it["type"].toString()) }
        return ParsedSubscription(format, nodes.size, nodes.mapTo(sortedSetOf()) { it.protocol }, nodes, converted.skipped)
    }

    internal fun rejectHtml(payload: String) = NodeDocuments.rejectWebPage(payload)
}

internal fun canWriteYamlHost(value: String): Boolean = value.isNotBlank() && value.none { char ->
    char.isISOControl() || char == '\u2028' || char == '\u2029' || char == '{' || char == '}'
}

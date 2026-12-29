package io.weave.client.core.engine

/** The same server offered by more than one subscription. The first subscription's node is kept. */
internal class DuplicateNode(val keptSubscription: String, val keptName: String, val subscription: String, val name: String)

internal object NodeDuplicates {
    /** Names differ between providers and a Tailscale directory is Weave's own; neither changes the connection. */
    private val IGNORED = setOf("name", "state-dir")

    fun find(subscriptions: List<Pair<String, List<Map<String, Any?>>>>): List<DuplicateNode> {
        // Duplicates are emitted only across subscriptions, never within one.
        // A single provider cannot contribute any omissions, regardless of node count.
        if (subscriptions.size <= 1) return emptyList()
        val first = HashMap<String, Pair<String, String>>()
        return buildList {
            for ((id, nodes) in subscriptions) for (node in nodes) {
                // The other end of a dialer is a name inside one subscription, so it cannot be compared.
                if (node["dialer-proxy"] != null) continue
                val name = node["name"]?.toString() ?: continue
                val (keptId, keptName) = first.putIfAbsent(fingerprint(node), id to name) ?: continue
                if (keptId != id) add(DuplicateNode(keptId, keptName, id, name))
            }
        }
    }

    private fun fingerprint(node: Map<String, Any?>): String = buildString {
        // Only these top-level keys are ignored. Sort the retained entries
        // directly, rather than copying the provider's complete map and then sorting it.
        val fields = ArrayList<Map.Entry<String, Any?>>(node.size)
        for (entry in node.entries) if (entry.key !in IGNORED) fields.add(entry)
        fields.sortBy { it.key }
        append('{')
        for ((key, child) in fields) {
            writeKey(key)
            write(child)
            append(',')
        }
        append('}')
    }

    // Keys can come from arbitrary nested provider option maps. Frame them just as
    // scalar values are framed, and distinguish a missing value from literal "null".
    private fun StringBuilder.writeKey(key: String) {
        append(key.length).append(':').append(key).append('=')
    }

    /** Independent of key order and of whether a number was written with quotes. */
    private fun StringBuilder.write(value: Any?) {
        when (value) {
            is Map<*, *> -> {
                append('{')
                value.entries.sortedBy { it.key.toString() }.forEach { (key, child) ->
                    writeKey(key.toString())
                    write(child)
                    append(',')
                }
                append('}')
            }
            is List<*> -> { append('['); value.forEach { write(it); append(',') }; append(']') }
            null -> append('n')
            // The length keeps text that contains these separators apart from structure.
            else -> value.toString().let { append(it.length).append(':').append(it) }
        }
    }
}

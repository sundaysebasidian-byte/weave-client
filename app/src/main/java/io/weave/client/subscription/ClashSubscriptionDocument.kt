package io.weave.client.subscription

/** Recognize YAML block/flow and JSON Clash maps at the root, never nested decoy keys. */
internal object ClashSubscriptionDocument {
    private val marker = Regex("(?:^|[\\n\\r,{])[ \\t]*[\"']?(?:proxies|proxy-providers)[\"']?[ \\t]*:")

    /** A title such as "proxies: nearby servers" has a scalar, not a node collection. */
    fun hasNodeSectionLine(text: String): Boolean {
        // Both case-sensitive marker alternatives contain this literal. Avoid creating a
        // matcher or trimmed line for ordinary captions, rules and URI-list rows.
        if ("prox" !in text) return false
        return text.lineSequence().any { raw ->
            if ("prox" !in raw) return@any false
            val line = raw.trimStart()
            val key = marker.matchAt(line, 0) ?: return@any false
            val tail = line.substring(key.range.last + 1).trimStart()
            // YAML can name a collection with an anchor or refer to one with an alias.
            val value = if (tail.startsWith('&')) tail.dropWhile { !it.isWhitespace() }.trimStart() else tail
            when (value.firstOrNull()) {
                null, '#', '[', '{' -> true
                '*' -> value.length > 1 && !value[1].isWhitespace()
                else -> false
            }
        }
    }

    fun readRootWithKey(
        text: String,
        key: String,
        read: (String) -> Map<String, Any?> = ClashYamlCodec::read,
    ): Map<String, Any?>? = readRoot(text, read)?.takeIf { it.containsKey(key) }

    fun readRoot(text: String, read: (String) -> Map<String, Any?> = ClashYamlCodec::read): Map<String, Any?>? {
        if (!hasMarker(text)) return null
        return read(text)
    }

    // Most non-YAML inputs are long Base64 envelopes or URI lists. Both keys contain
    // this literal prefix; skip the full regular expression when it cannot match.
    private fun hasMarker(text: String): Boolean =
        ':' in text && "prox" in text && marker.containsMatchIn(text)

    fun unwrap(input: String): String {
        val plain = input.trim().removePrefix("\uFEFF")
        if (':' in plain) return plain
        val decoded = runCatching {
            decodeWholeSubscriptionEnvelope(plain)
        }.getOrNull()?.trim()?.removePrefix("\uFEFF") ?: return plain
        return decoded.takeIf(::hasMarker) ?: plain
    }
}

/** Reuse already compact payloads. Allocate a replacement only after finding whitespace. */
internal fun String.withoutSubscriptionWhitespace(): String {
    val firstWhitespace = indexOfFirst(Char::isWhitespace)
    if (firstWhitespace < 0) return this
    // Keep the small path unchanged. Larger folded envelopes need an exact capacity:
    // counting retained characters prevents over-allocation for mostly-whitespace input.
    if (length >= 4096) {
        var retained = firstWhitespace
        for (index in firstWhitespace + 1 until length) {
            if (!this[index].isWhitespace()) retained++
        }
        if (retained == 0) return ""
        return buildString(retained) {
            var start = 0
            for (index in firstWhitespace until this@withoutSubscriptionWhitespace.length) {
                if (this@withoutSubscriptionWhitespace[index].isWhitespace()) {
                    if (start < index) append(this@withoutSubscriptionWhitespace, start, index)
                    start = index + 1
                }
            }
            if (start < this@withoutSubscriptionWhitespace.length) {
                append(this@withoutSubscriptionWhitespace, start, this@withoutSubscriptionWhitespace.length)
            }
        }
    }
    return buildString {
        append(this@withoutSubscriptionWhitespace, 0, firstWhitespace)
        for (index in firstWhitespace + 1 until this@withoutSubscriptionWhitespace.length) {
            val char = this@withoutSubscriptionWhitespace[index]
            if (!char.isWhitespace()) append(char)
        }
    }
}

package io.weave.client.subscription

/** Recognize YAML block/flow and JSON Clash maps at the root, never nested decoy keys. */
internal object ClashSubscriptionDocument {
    private val marker = Regex("(?:^|[\\n\\r,{])[ \\t]*[\"']?(?:proxies|proxy-providers)[\"']?[ \\t]*:")

    /** A title such as "proxies: nearby servers" has a scalar, not a node collection. */
    fun hasNodeSectionLine(text: String): Boolean = text.lineSequence().any { raw ->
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

    fun readRootWithKey(
        text: String,
        key: String,
        read: (String) -> Map<String, Any?> = ClashYamlCodec::read,
    ): Map<String, Any?>? = readRoot(text, read)?.takeIf { it.containsKey(key) }

    fun readRoot(text: String, read: (String) -> Map<String, Any?> = ClashYamlCodec::read): Map<String, Any?>? {
        if (!marker.containsMatchIn(text)) return null
        return read(text)
    }

    fun unwrap(input: String): String {
        val plain = input.trim().removePrefix("\uFEFF")
        if (marker.containsMatchIn(plain) || plain.contains(':')) return plain
        val compact = plain.withoutSubscriptionWhitespace()
        val decoded = runCatching {
            decodeSubscriptionEnvelope(compact)
        }.getOrNull()?.trim()?.removePrefix("\uFEFF") ?: return plain
        return decoded.takeIf { marker.containsMatchIn(it) } ?: plain
    }
}

/** Reuse already compact payloads. Allocate a replacement only after finding whitespace. */
internal fun String.withoutSubscriptionWhitespace(): String {
    val firstWhitespace = indexOfFirst(Char::isWhitespace)
    if (firstWhitespace < 0) return this
    return buildString {
        append(this@withoutSubscriptionWhitespace, 0, firstWhitespace)
        for (index in firstWhitespace + 1 until this@withoutSubscriptionWhitespace.length) {
            val char = this@withoutSubscriptionWhitespace[index]
            if (!char.isWhitespace()) append(char)
        }
    }
}

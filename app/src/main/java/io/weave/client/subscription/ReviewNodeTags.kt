package io.weave.client.subscription

internal object ReviewNodeTags {
    const val MAX_PER_SOURCE = 512
    private val separators = setOf(' '.code, '-'.code, '.'.code, '_'.code, '·'.code)
    private fun validId(id: String): Boolean =
        id.length in 1..96 && id.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '-' }

    /** A label only. No whitespace separators, directions, terminal controls, or markup syntax. */
    fun normalize(raw: String): String? {
        val value = raw.trim(' ')
        if (value.isEmpty()) return null
        require(value.codePointCount(0, value.length) <= 32)
        var index = 0
        var visible = false
        while (index < value.length) {
            val point = Character.codePointAt(value, index)
            val letterOrDigit = Character.isLetterOrDigit(point)
            visible = visible || letterOrDigit
            require(letterOrDigit || Character.getType(point) == Character.NON_SPACING_MARK.toInt() ||
                point in separators)
            index += Character.charCount(point)
        }
        require(visible)
        return value
    }

    /** Null labels count as a distinct state: opening a mixed batch must never suggest a shared tag. */
    fun initialBatchDraft(labels: List<String?>): String {
        val first = labels.firstOrNull() ?: return ""
        return if (labels.all { it == first }) first else ""
    }

    fun batchChanges(labels: List<String?>, requested: String?, edited: Boolean): Boolean =
        edited && labels.any { it != requested }

    fun encode(tags: Map<String, String>): String {
        require(tags.size <= MAX_PER_SOURCE)
        return tags.toSortedMap().entries.joinToString("\n") { (id, label) ->
            require(validId(id) && normalize(label) == label)
            "$id\t$label"
        }
    }

    fun decode(encoded: String): Map<String, String> {
        if (encoded.isEmpty()) return emptyMap()
        require(encoded.length <= MAX_PER_SOURCE * 163)
        val result = LinkedHashMap<String, String>()
        encoded.lineSequence().forEach { row ->
            val separator = row.indexOf('\t')
            require(separator >= 0)
            val id = row.substring(0, separator)
            val label = row.substring(separator + 1)
            require(validId(id) && normalize(label) == label &&
                result.size < MAX_PER_SOURCE && result.put(id, label) == null)
        }
        return result
    }

    /** Never guess which stored ID owns a raw provider entry. */
    fun orderedIdentities(nodes: List<StoredNode>, body: List<*>): List<StoredNode>? {
        if (nodes.size != body.size) return null
        val seenIds = HashSet<String>()
        for ((index, item) in body.withIndex()) {
            if (item !is Map<*, *> || nodes[index].name != item["name"] ||
                !validId(nodes[index].id) || !seenIds.add(nodes[index].id) ||
                !nodes[index].protocol.equals(item["type"] as? String, ignoreCase = true)
            ) return null
        }
        return nodes
    }
}

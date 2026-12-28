package io.weave.client.core.engine

// Keep the exact existing escaping set shared with the single-node exactRegex path.
internal const val PROVIDER_REGEX_META_CHARACTERS = "\\.^$|?*+()[]{}"

/** One ordered regular-expression string, with each original provider/name escaped literally. */
internal fun providerExclusionRegex(names: Map<String, List<String>>): String? {
    var result: StringBuilder? = null
    for ((id, entries) in names) {
        if (entries.isEmpty()) continue
        val out = result?.also { it.append('|') } ?: StringBuilder("^(?:").also { result = it }
        out.appendProviderLiteral(mihomoNodePrefix(id))
        out.append("(?:")
        for ((index, name) in entries.withIndex()) {
            if (index != 0) out.append('|')
            out.appendProviderLiteral(name)
        }
        out.append(')')
    }
    return result?.append(")$")?.toString()
}

private fun StringBuilder.appendProviderLiteral(value: String) {
    for (character in value) {
        if (character in PROVIDER_REGEX_META_CHARACTERS) append('\\')
        append(character)
    }
}

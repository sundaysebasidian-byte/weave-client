package io.weave.client.data

/** Local caption, not a stable identity or an authentication input. */
internal object GrantDisplayName {
    fun accepts(text: String): Boolean {
        if (text.length > 96 || text.codePointCount(0, text.length) > 48) return false
        var offset = 0
        while (offset < text.length) {
            val code = text.codePointAt(offset)
            when (Character.getType(code)) {
                Character.CONTROL.toInt(), Character.SURROGATE.toInt(),
                Character.LINE_SEPARATOR.toInt(), Character.PARAGRAPH_SEPARATOR.toInt() -> return false
                Character.FORMAT.toInt() -> if (code != 0x200C && code != 0x200D) return false
            }
            offset += Character.charCount(code)
        }
        return true
    }

    fun normalize(text: String): String? = text.takeIf(::accepts)?.trim()
}

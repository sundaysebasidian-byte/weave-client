package io.weave.client.domain

/**
 * Nodes that Weave left out, for a message to the user.
 *
 * Status messages are plain text and the VPN process has no access to the app language, so the
 * notice travels as [encode] and becomes a sentence where it is shown.
 */
data class SkippedNodeNotice(
    val count: Int,
    /** The first few names, in display form. */
    val names: String,
    /** The subscription that was just imported, or null when the core refused nodes on connecting. */
    val subscription: String? = null,
) {
    val summary: String get() = if (names.isEmpty()) "$count" else "$count ($names)"

    fun encode(): String = listOf(PREFIX, "$count", names, subscription.orEmpty()).joinToString("$SEPARATOR")

    companion object {
        private const val PREFIX = "skipped-nodes"
        private const val SEPARATOR = '\u001F'
        private const val SHOWN = 3

        fun of(count: Int, names: List<String>): SkippedNodeNotice? {
            if (count == 0) return null
            val shown = names.take(SHOWN).joinToString(" · ") { it.replace(SEPARATOR, ' ') }
            return SkippedNodeNotice(count, if (count > SHOWN && shown.isNotEmpty()) "$shown …" else shown)
        }

        fun decode(message: String): SkippedNodeNotice? {
            val parts = message.split(SEPARATOR)
            if (parts.size != 4 || parts[0] != PREFIX) return null
            return SkippedNodeNotice(parts[1].toIntOrNull() ?: return null, parts[2], parts[3].ifEmpty { null })
        }
    }
}

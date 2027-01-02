package io.weave.client.ui.update

/** In-process, bounded, public-metadata cache. Callers serialize accesses and validate every page. */
internal class ConditionalFeedPageCache<T : Any>(private val capacity: Int) {
    init { require(capacity > 0) }

    sealed interface Reply<out T> {
        data class Fresh<T>(val value: T, val etag: String?, val retain: Boolean) : Reply<T>
        data object Unchanged : Reply<Nothing>
    }

    private data class Entry<T>(val etag: String, val value: T)
    private var scope: String? = null
    private val entries = LinkedHashMap<Int, Entry<T>>(capacity, 0.75f, true)

    fun beginScope(scope: String) {
        if (this.scope != scope) {
            entries.clear()
            this.scope = scope
        }
    }

    suspend fun get(page: Int, fetch: suspend (validator: String?) -> Reply<T>): T {
        require(page > 0 && scope != null)
        val cached = entries[page]
        return when (val reply = fetch(cached?.etag)) {
            Reply.Unchanged -> cached?.value ?: throw FeedFailure("INVALID_FEED")
            is Reply.Fresh -> {
                entries.remove(page)
                val validator = reply.etag
                if (reply.retain && validator != null && validValidator(validator)) {
                    entries[page] = Entry(validator, reply.value)
                    if (entries.size > capacity) entries.remove(entries.keys.first())
                }
                reply.value
            }
        }
    }

    private fun validValidator(value: String): Boolean {
        if (value.length !in 2..256) return false
        val quoted = value.removePrefix("W/")
        return quoted.length >= 2 && quoted.first() == '"' && quoted.last() == '"' &&
            quoted.substring(1, quoted.lastIndex).all { it in '!'..'~' && it != '"' }
    }
}

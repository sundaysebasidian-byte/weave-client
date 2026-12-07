package io.weave.client.apps

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** Picker-scoped. Null caches a disappeared or unreadable icon until the picker reopens. */
internal class PickerIconCache<K, V : Any>(
    private val maxEntries: Int,
    private val dispatcher: CoroutineDispatcher,
    private val read: (K) -> V?,
) {
    private val entries = object : LinkedHashMap<K, Any>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, Any>): Boolean =
            size > maxEntries
    }

    /** First paint of a recycled row can use a warm icon without scheduling a coroutine. */
    fun cachedImage(key: K): V? = decoded(synchronized(entries) { entries[key] })

    @Suppress("UNCHECKED_CAST")
    private fun decoded(value: Any?): V? = if (value === Missing) null else value as V?

    suspend fun get(key: K): V? {
        val cached = synchronized(entries) { entries[key] }
        if (cached != null) {
            return decoded(cached)
        }
        return withContext(dispatcher) {
            read(key).also { value -> synchronized(entries) { entries[key] = value ?: Missing } }
        }
    }

    private object Missing
}

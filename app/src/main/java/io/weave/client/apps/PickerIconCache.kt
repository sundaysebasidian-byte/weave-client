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

    suspend fun get(key: K): V? {
        val cached = synchronized(entries) { entries[key] }
        if (cached != null) {
            // Only decoded icons and the missing sentinel are ever stored.
            @Suppress("UNCHECKED_CAST")
            return if (cached === Missing) null else cached as V
        }
        return withContext(dispatcher) {
            read(key).also { value -> synchronized(entries) { entries[key] = value ?: Missing } }
        }
    }

    private object Missing
}

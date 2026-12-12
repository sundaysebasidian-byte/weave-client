package io.weave.client.apps

import kotlinx.coroutines.CompletableDeferred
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

    // Both maps share the short entries lock; worker reads and waits must stay outside it.
    private val inFlight = HashMap<K, CompletableDeferred<V?>>()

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
            var owner = false
            val request = synchronized(entries) {
                // A queued row may have warmed while waiting for a worker.
                entries[key]?.let { return@withContext decoded(it) }
                inFlight.getOrPut(key) {
                    owner = true
                    CompletableDeferred()
                }
            }
            if (!owner) return@withContext request.await()

            val result = runCatching { read(key) }
            synchronized(entries) {
                inFlight.remove(key)
                result.onSuccess { entries[key] = it ?: Missing }
            }
            // Retire the request before waking waiters, including an immediate retry after failure.
            result.fold(request::complete, request::completeExceptionally)
            result.getOrThrow()
        }
    }

    private object Missing
}

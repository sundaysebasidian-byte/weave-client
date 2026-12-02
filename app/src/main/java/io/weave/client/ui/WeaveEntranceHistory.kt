package io.weave.client.ui

/** The shared history stores fixed chrome keys and fixed row slots, never user data or IDs. */
internal class WeaveEntranceHistory {
    private val played = HashSet<String>()
    @Synchronized fun claim(key: String): Boolean = played.add(key)
}

internal enum class EntranceRowSlots(screen: String, count: Int) {
    ROUTES("routes", 14), SUBSCRIPTIONS("subscriptions", 6);

    private val keys = List(count) { "$screen/row-slot/$it" }
    fun key(index: Int): String? = keys.getOrNull(index)
}

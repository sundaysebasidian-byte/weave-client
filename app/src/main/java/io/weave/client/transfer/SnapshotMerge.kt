package io.weave.client.transfer

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64

/** Preserve local ordering. New keys follow in backup order. Ambiguous selectors require explicit replacement. */
internal fun <K, T : Any> mergeBySelector(
    local: List<T>, incoming: List<T>, preferIncoming: Boolean,
    key: (T) -> K, replace: (T, T) -> T,
): List<T> {
    val rows = local.associateByTo(linkedMapOf(), key)
    require(rows.size == local.size)
    val seen = hashSetOf<K>()
    for (item in incoming) {
        val id = key(item)
        require(seen.add(id))
        val old = rows[id]
        if (old == null) rows[id] = item
        else if (preferIncoming) rows[id] = replace(old, item)
    }
    return rows.values.toList()
}

internal fun contentDigest(entries: Map<String, String>): String {
    val digest = MessageDigest.getInstance("SHA-256")
    fun add(value: String) {
        val bytes = value.toByteArray()
        digest.update(ByteBuffer.allocate(4).putInt(bytes.size).array())
        digest.update(bytes)
    }
    entries.toSortedMap().forEach { (name, value) ->
        add(name)
        add(value)
    }
    return Base64.getEncoder().encodeToString(digest.digest())
}

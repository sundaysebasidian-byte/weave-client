package io.weave.client.transfer

import io.weave.client.routing.LocalRouteRule
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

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

/**
 * Rules are matched by what they select, but keep an id through edits. A rule whose value was edited
 * after the backup therefore comes back as a second rule, which needs an id of its own.
 */
internal fun mergeLocalRules(
    local: List<LocalRouteRule>, incoming: List<LocalRouteRule>, preferIncoming: Boolean,
): List<LocalRouteRule> {
    val used = hashSetOf<String>()
    // Existing rows come first, so only appended rules can be given a new id.
    return mergeBySelector(local, incoming, preferIncoming, { it.type to it.value }) { old, new -> new.copy(id = old.id) }
        .map { rule -> if (used.add(rule.id)) rule else rule.copy(id = UUID.randomUUID().toString().also(used::add)) }
}

internal fun contentDigest(entries: Map<String, String>): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val length = ByteBuffer.allocate(4)
    fun add(value: String) {
        val bytes = value.toByteArray()
        length.putInt(0, bytes.size)
        digest.update(length.array())
        digest.update(bytes)
    }
    entries.toSortedMap().forEach { (name, value) ->
        add(name)
        add(value)
    }
    return Base64.getEncoder().encodeToString(digest.digest())
}

package io.weave.client.subscription

import io.weave.client.lowerHex
import java.security.MessageDigest
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

/** Only this safe summary crosses into UI; candidate credentials remain in repository memory. */
data class SubscriptionUpdatePreview(
    val token: String,
    val subscriptionId: String,
    val before: Int,
    val after: Int,
    val addedNames: List<String>,
    val removedNames: List<String>,
    val removedNodeIds: Set<String>,
    val audit: SubscriptionAudit,
)

/** Consume matching occurrences individually: duplicate labels must not hide removals. */
internal fun <T, U, K> unmatchedOccurrences(
    items: List<T>,
    other: List<U>,
    key: (T) -> K,
    otherKey: (U) -> K,
): List<T> {
    if (items.isEmpty()) return emptyList()
    if (other.isEmpty()) return items.toList()
    val remaining = HashMap<K, Int>()
    for (item in other) {
        val value = otherKey(item)
        remaining[value] = (remaining[value] ?: 0) + 1
    }
    return items.filter { item ->
        val value = key(item)
        val count = remaining[value] ?: 0
        if (count == 0) true else { remaining[value] = count - 1; false }
    }
}

/** Exact identities, including duplicate occurrences: only actual removals need a live pin read. */
internal fun removedByRefresh(before: List<StoredNode>, after: List<ParsedNode>): List<StoredNode> {
    if (before.isEmpty()) return emptyList()
    // The common unchanged/append/insert case requires neither a count map nor a list of pairs.
    if (after.size >= before.size) {
        var i = 0
        for (candidate in after) {
            val old = before[i]
            if (old.name == candidate.name && old.protocol == candidate.protocol && ++i == before.size)
                return emptyList()
        }
    }
    val numbered = before.numberedAs(after)
    if (numbered.isEmpty()) return emptyList()
    if (after.isEmpty()) return numbered.toList()
    // Only this concrete fallback uses two exact string keys; the generic occurrence matcher
    // remains unchanged for callers with different key types.
    val remaining = HashMap<String, MutableMap<String, Int>>()
    for (node in after) {
        val names = remaining.getOrPut(node.protocol) { HashMap() }
        names[node.name] = (names[node.name] ?: 0) + 1
    }
    return numbered.filter { node ->
        val names = remaining[node.protocol] ?: return@filter true
        val count = names[node.name] ?: 0
        if (count == 0) true else { names[node.name] = count - 1; false }
    }
}

internal fun subscriptionRevision(record: StoredSubscription, payload: String, source: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val metadata = record.toString()
    if (metadata.length <= 1024 && source.length <= 1024 && payload.length <= 1024) {
        digest.update(metadata.toByteArray(Charsets.UTF_8))
        digest.update(0.toByte())
        digest.update(source.toByteArray(Charsets.UTF_8))
        digest.update(0.toByte())
        return digest.digest(payload.toByteArray(Charsets.UTF_8)).lowerHex()
    }
    // Keep the exact replacement behavior of String.toByteArray even for unpaired surrogates.
    val encoder = Charsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPLACE)
        .onUnmappableCharacter(CodingErrorAction.REPLACE)
    val bytes = ByteBuffer.allocate(4096)
    fun field(value: String) {
        val input = CharBuffer.wrap(value)
        encoder.reset()
        do {
            val result = encoder.encode(input, bytes, true)
            digest.update(bytes.array(), 0, bytes.position())
            bytes.clear()
        } while (result.isOverflow)
        check(encoder.flush(bytes).isUnderflow)
        digest.update(bytes.array(), 0, bytes.position())
        bytes.clear()
    }
    field(metadata)
    digest.update(0.toByte())
    field(source)
    digest.update(0.toByte())
    field(payload)
    return digest.digest().lowerHex()
}

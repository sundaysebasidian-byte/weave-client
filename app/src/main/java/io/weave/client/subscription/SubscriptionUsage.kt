package io.weave.client.subscription

import java.math.BigDecimal

/** Null fields clear obsolete provider headers; a null metadata object preserves them. */
data class SubscriptionRemoteMetadata(val usage: SubscriptionUsage?, val updateIntervalHours: Int?)

/**
 * Parsed `subscription-userinfo` response header, e.g.
 * `upload=455727941; download=6174315083; total=1073741824000; expire=1671815872`.
 * Providers send integers, decimals or exponent notation; anything unparsable is ignored.
 */
data class SubscriptionUsage @JvmOverloads constructor(
    val uploadBytes: Long,
    val downloadBytes: Long,
    val totalBytes: Long,
    val expireEpochSeconds: Long?,
    /** Local-only companion flag. Older records keep their original four-field encoding. */
    val incompleteCounters: Boolean = false,
) {
    val usedBytes: Long get() = saturatingAdd(uploadBytes, downloadBytes)
    val expireAtMillis: Long?
        get() = expireEpochSeconds?.takeIf { it in 1..(Long.MAX_VALUE / 1000) }?.times(1000)

    fun encode(): String = "$uploadBytes,$downloadBytes,$totalBytes,${expireEpochSeconds ?: 0}"

    companion object {
        private const val MAX_HEADER_LENGTH = 512

        fun parse(
            header: String?, requireCounters: Boolean = false, previousExpiry: Long? = null,
        ): SubscriptionUsage? {
            if (header == null || header.length > MAX_HEADER_LENGTH || header.isBlank()) return null
            var upload = 0L
            var download = 0L
            var total = 0L
            // Quota-only HEAD responses can omit expiry. An explicit zero still removes it.
            var expire: Long? = previousExpiry.takeIf { requireCounters }
            var fields = 0
            var start = 0
            while (start < header.length) {
                val fieldStart = start
                var separator = -1
                while (start < header.length && header[start] != ';' && header[start] != ',') {
                    if (separator < 0 && header[start] == '=') separator = start
                    start++
                }
                val end = start
                start++ // The delimiter, if any; empty fields remain ignored.
                if (separator <= fieldStart) continue
                val flag = headerField(header, fieldStart, separator)
                if (flag == 0) continue
                if (requireCounters && (fields and flag) != 0) return null
                val amount = parseAmount(header.substring(separator + 1, end))
                if (amount == null) {
                    if (requireCounters) return null
                    continue
                }
                fields = fields or flag
                when (flag) {
                    1 -> upload = amount
                    2 -> download = amount
                    4 -> total = amount
                    8 -> expire = amount
                }
            }
            val complete = (fields and 7) == 7
            if (requireCounters && !complete) return null
            return if (fields != 0) SubscriptionUsage(upload, download, total, expire?.takeIf { it > 0 },
                incompleteCounters = total > 0 && !complete) else null
        }

        // Provider headers usually have ASCII keys. Trim the same Unicode whitespace
        // as before; unusual Unicode case mappings still use the exact lowercase path.
        private fun headerField(header: String, start: Int, end: Int): Int {
            var first = start
            var last = end
            while (first < last && header[first].isWhitespace()) first++
            while (last > first && header[last - 1].isWhitespace()) last--
            for (index in first until last) if (header[index].code >= 128) {
                return when (header.substring(first, last).lowercase()) {
                    "upload" -> 1
                    "download" -> 2
                    "total" -> 4
                    "expire" -> 8
                    else -> 0
                }
            }
            val size = last - first
            return when {
                size == 6 && header.regionMatches(first, "upload", 0, size, ignoreCase = true) -> 1
                size == 8 && header.regionMatches(first, "download", 0, size, ignoreCase = true) -> 2
                size == 5 && header.regionMatches(first, "total", 0, size, ignoreCase = true) -> 4
                size == 6 && header.regionMatches(first, "expire", 0, size, ignoreCase = true) -> 8
                else -> 0
            }
        }

        fun decode(value: String?): SubscriptionUsage? {
            if (value == null) return null
            StoredUsageDecoder.decodeAscii(value)?.let { return it }
            // Signed and non-ASCII digits from older snapshots keep the exact legacy parser.
            val parts = value.split(',').map { it.toLongOrNull() ?: return null }
            if (parts.size != 4 || parts.any { it < 0 }) return null
            return SubscriptionUsage(parts[0], parts[1], parts[2], parts[3].takeIf { it > 0 })
        }

        private fun parseAmount(raw: String): Long? {
            val value = raw.trim()
            // Provider byte counts are usually unsigned ASCII integers; keep the full decimal fallback.
            if (value.isNotEmpty() && value.all { it in '0'..'9' }) {
                value.toLongOrNull()?.let { return it }
            }
            val decimal = value.toBigDecimalOrNull() ?: return null
            if (decimal.signum() < 0) return null
            if (decimal.signum() == 0) return 0L
            // Bound order of magnitude in O(1) before compareTo/toLong(): ART's BigDecimal.toLong()
            // materializes 10^scale for large negative exponents instead of short-circuiting.
            val integerDigits = decimal.precision().toLong() - decimal.scale().toLong()
            if (integerDigits <= 0L) return 0L
            if (integerDigits > 19L) return Long.MAX_VALUE
            return if (decimal > BigDecimal.valueOf(Long.MAX_VALUE)) Long.MAX_VALUE else decimal.toLong()
        }

        private fun saturatingAdd(a: Long, b: Long): Long =
            if (Long.MAX_VALUE - a < b) Long.MAX_VALUE else a + b
    }
}

/** `profile-update-interval` is a whole number of hours; clamp to a sane window. */
object ProfileUpdateInterval {
    internal fun valid(hours: Int) = hours in 1..24 * 30
    fun parse(header: String?): Int? = header?.trim()?.toIntOrNull()?.takeIf(::valid)
}

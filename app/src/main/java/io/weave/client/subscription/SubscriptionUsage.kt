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
            var recognized = false
            val fields = mutableSetOf<String>()
            for (field in header.split(';', ',')) {
                val separator = field.indexOf('=')
                if (separator <= 0) continue
                val key = field.substring(0, separator).trim().lowercase()
                if (key != "upload" && key != "download" && key != "total" && key != "expire") continue
                if (requireCounters && key in fields) return null
                val amount = parseAmount(field.substring(separator + 1))
                if (amount == null) {
                    if (requireCounters) return null
                    continue
                }
                fields.add(key)
                when (key) {
                    "upload" -> upload = amount
                    "download" -> download = amount
                    "total" -> total = amount
                    "expire" -> expire = amount
                }
                recognized = true
            }
            val complete = fields.containsAll(listOf("upload", "download", "total"))
            if (requireCounters && !complete) return null
            return if (recognized) SubscriptionUsage(upload, download, total, expire?.takeIf { it > 0 },
                incompleteCounters = total > 0 && !complete) else null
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

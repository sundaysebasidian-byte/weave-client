package io.weave.client.subscription

/** Preserve the first insertion order and the last value for repeated fields. */
internal inline fun readSubscriptionQuery(
    raw: String?, decodeKey: (String) -> String, decodeValue: (String) -> String,
): Map<String, String> {
    if (raw.isNullOrEmpty()) return emptyMap()
    return buildMap {
        var start = 0
        while (start < raw.length) {
            val delimiter = raw.indexOf('&', start)
            val end = if (delimiter < 0) raw.length else delimiter
            var separator = start
            while (separator < end && raw[separator] != '=') separator++
            if (separator in start + 1 until end) {
                put(decodeKey(raw.substring(start, separator)), decodeValue(raw.substring(separator + 1, end)))
            }
            start = end + 1
        }
    }
}

package io.weave.client.subscription.convert

import io.weave.client.subscription.decodeSubscriptionEnvelope
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import org.yaml.snakeyaml.reader.StreamReader

// Providers are loose about types: a port may be "443", a flag may be 1 and a list may be one
// string. Every reader goes through these accessors instead of handling that on its own.

internal typealias Fields = Map<String, Any?>

internal fun Fields.text(vararg keys: String): String? = keys.firstNotNullOfOrNull { fieldText(this[it]) }

internal fun fieldText(value: Any?): String? = when (value) {
    is String -> value.takeIf(String::isNotBlank)
    is Int, is Long, is Boolean -> value.toString()
    is Double -> if (value == Math.rint(value) && Math.abs(value) < 1e15) value.toLong().toString() else value.toString()
    else -> null
}

internal fun Fields.int(vararg keys: String): Int? = text(*keys)?.trim()?.toIntOrNull()

internal fun Fields.flag(vararg keys: String): Boolean = text(*keys)?.let(::isTrue) == true

@Suppress("UNCHECKED_CAST")
internal fun Fields.obj(key: String): Fields? = this[key] as? Fields

@Suppress("UNCHECKED_CAST")
internal fun Fields.objects(key: String): List<Fields> =
    (this[key] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>() as List<Fields>

/** A list, or one string that separates its members with commas. */
internal fun Fields.strings(vararg keys: String): List<String> {
    for (key in keys) {
        var result: ArrayList<String>? = null
        when (val value = this[key]) {
            is List<*> -> for (item in value) {
                if (item !is String && item !is Number) continue
                val text = item.toString().trim()
                if (text.isEmpty()) continue
                if (result == null) result = ArrayList(minOf(value.size, 8))
                result.add(text)
            }
            else -> {
                val valueText = text(key) ?: continue
                var start = 0
                while (true) {
                    val separator = valueText.indexOf(',', start)
                    var left = start
                    var right = if (separator < 0) valueText.length else separator
                    while (left < right && valueText[left].isWhitespace()) left++
                    while (right > left && valueText[right - 1].isWhitespace()) right--
                    if (left < right) {
                        if (result == null) result = ArrayList(2)
                        result.add(valueText.substring(left, right))
                    }
                    if (separator < 0) break
                    start = separator + 1
                }
            }
        }
        if (result != null) return result
    }
    return emptyList()
}

/** HTTP header names have no fixed spelling in configuration files. */
internal fun Fields.headers(): Map<String, String> = buildMap {
    for ((key, value) in this@headers) {
        val text = (if (value is List<*>) value.firstOrNull() else value) as? String ?: continue
        if (text.isNotBlank()) put(if (key.equals("host", true)) "Host" else key, text)
    }
}

internal fun isTrue(value: String): Boolean = value == "1" || value.equals("true", true) || value.equals("yes", true)

/** `+` means a space only in a query, never in a user name, password or label. */
internal fun percentDecode(value: String, form: Boolean = false): String {
    if ('%' !in value && (!form || '+' !in value)) return value
    return runCatching {
        URLDecoder.decode(if (form) value else value.replace("+", "%2B"), StandardCharsets.UTF_8.name())
    }.getOrDefault(value)
}

internal fun decodeBase64Text(value: String): String? = runCatching {
    // Some generators percent-encode the padding of an otherwise ordinary Base64 component.
    decodeSubscriptionEnvelope(percentDecode(value.trim()))
}.getOrNull()

/** Drops what neither YAML nor a protocol field can carry, such as control characters. */
internal fun readableText(value: String): String {
    if (value.all { it in ' '..'~' }) return value
    return buildString(value.length) {
        var index = 0
        while (index < value.length) {
            val point = value.codePointAt(index)
            index += Character.charCount(point)
            if (point == '\n'.code || point == '\r'.code || point == 0x85 || point == 0x2028 || point == 0x2029) continue
            if (StreamReader.isPrintable(point)) appendCodePoint(point)
        }
    }
}

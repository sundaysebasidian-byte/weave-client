package io.weave.client.core.diagnostics

object PriorRedactor {
    private val IPV4 = Regex("""\b(\d{1,3})\.(\d{1,3})\.\d{1,3}\.\d{1,3}\b""")
    // Includes compressed forms ("2001:db8::1"); a timestamp glued to a letter is not matched.
    private val IPV6 = Regex("""(?<![\w:])(?=[0-9a-fA-F:]*[0-9a-fA-F])(?:[0-9a-fA-F]{0,4}:){2,7}[0-9a-fA-F]{0,4}(?![\w:])""")
    private val URL_QUERY = Regex("""(?i)(https?://[^\s?#]+)[?#]\S*""")
    private val CREDENTIAL = Regex("""(?i)(password|passwd|token|uuid|secret|key)=\S+""")

    private val URL_USER_INFO = Regex("""(?i)(https?://)[^\s/@?#]+@""")
    private val AUTHORIZATION = Regex("""(?i)(authorization\s*:\s*(?:bearer|basic)\s+)\S+""")

    fun redact(value: String): String {
        // Earlier replacements never introduce a marker absent from the original row.
        // Keep the replacement order: URL userinfo/query before credentials, then IPs.
        // Each regex runs only when a necessary condition for a match holds in the original row;
        // replacements only shorten or mask text, so they never create a new match.
        val colon = ':' in value
        val equals = '=' in value
        // The case-insensitive keywords are ASCII. Platform regex case folding can also map a
        // few non-ASCII letters (Kelvin sign, long s) onto them, so such rows keep the regex.
        val asciiOnly = isAscii(value)
        var redacted = value
        if (colon) {
            if ("//" in value) {
                if ('@' in value) redacted = redacted.replace(URL_USER_INFO, "$1")
                if ('?' in value || '#' in value) redacted = redacted.replace(URL_QUERY, "$1?…")
            }
            if (!asciiOnly || value.contains("authorization", ignoreCase = true)) {
                redacted = redacted.replace(AUTHORIZATION, "$1[redacted]")
            }
        }
        if (equals && (!asciiOnly || hasCredentialKey(value))) redacted = redacted.replace(CREDENTIAL, "$1=[redacted]")
        if (hasDigitDotDigit(value)) redacted = redacted.replace(IPV4, "$1.$2.x.x")
        if (colon && hasHexGroupBetweenColons(value)) redacted = redacted.replace(IPV6, "[ipv6]")
        return redacted
    }

    private val CREDENTIAL_KEYS = arrayOf("password", "passwd", "token", "uuid", "secret", "key")

    private fun isAscii(value: String): Boolean {
        for (index in value.indices) if (value[index].code > 0x7F) return false
        return true
    }

    /** Some '=' directly follows one of the credential keys, ignoring ASCII case. */
    private fun hasCredentialKey(value: String): Boolean {
        var equals = value.indexOf('=')
        while (equals >= 0) {
            for (key in CREDENTIAL_KEYS) {
                val start = equals - key.length
                if (start >= 0 && value.regionMatches(start, key, 0, key.length, ignoreCase = true)) return true
            }
            equals = value.indexOf('=', equals + 1)
        }
        return false
    }

    /** An IPv4 match needs a digit on both sides of some '.'; regex digits include all Nd digits. */
    private fun hasDigitDotDigit(value: String): Boolean {
        var dot = value.indexOf('.', 1)
        while (dot in 1 until value.length - 1) {
            if (Character.isDigit(value[dot - 1]) && Character.isDigit(value[dot + 1])) return true
            dot = value.indexOf('.', dot + 1)
        }
        return false
    }

    /** An IPv6 match needs ':' followed by at most four hex digits and another ':'. */
    private fun hasHexGroupBetweenColons(value: String): Boolean {
        var colon = value.indexOf(':')
        while (colon >= 0) {
            var next = colon + 1
            while (next < value.length && next - colon <= 5 && isHex(value[next])) next++
            if (next < value.length && next - colon <= 5 && value[next] == ':') return true
            colon = value.indexOf(':', colon + 1)
        }
        return false
    }

    private fun isHex(c: Char): Boolean = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'
}

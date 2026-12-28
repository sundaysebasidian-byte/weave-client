package io.weave.client.subscription.convert

import io.weave.client.subscription.readSubscriptionQuery

/**
 * `scheme://user@host:port/path?query#label`, read the way clients write it.
 *
 * `java.net.URI` refuses raw spaces, braces, underscores in host names and Hysteria port ranges,
 * all of which occur in working subscriptions, so the parts are separated here instead.
 */
internal class ShareLink private constructor(
    val scheme: String,
    /** Everything between `://` and the label. */
    val body: String,
    /** Still percent-encoded: only a literal colon separates user from password. */
    val userInfo: String?,
    val host: String,
    val portText: String?,
    val path: String,
    val rawQuery: String,
    val label: String,
) {
    /** Keys are lower case, since generators disagree about `serviceName` or `allowInsecure`. */
    val query: Fields by lazy(LazyThreadSafetyMode.NONE) {
        readSubscriptionQuery(
            rawQuery,
            // Links copied from a web page can still contain HTML entities.
            { percentDecode(it, form = true).removePrefix("amp;").lowercase() },
            { percentDecode(it, form = true) },
        )
    }

    val port: Int? get() = portText?.toIntOrNull()?.takeIf { it in 1..65535 }
    val name: String get() = label.ifBlank { "$scheme 节点" }
    val user: String get() = percentDecode(userInfo.orEmpty())

    /** User and password; a single Base64 value holding both is also common. */
    fun login(): Pair<String, String?> {
        val raw = userInfo.orEmpty()
        if (':' !in raw) {
            decodeBase64Text(raw)?.takeIf { ':' in it && it.none(Char::isISOControl) }?.let {
                return it.substringBefore(':') to it.substringAfter(':')
            }
            return percentDecode(raw) to null
        }
        return percentDecode(raw.substringBefore(':')) to percentDecode(raw.substringAfter(':'))
    }

    companion object {
        private val SCHEME = Regex("[A-Za-z][A-Za-z0-9+.-]*")

        fun schemeOf(line: String): String? {
            val end = line.indexOf("://")
            if (end !in 1..32) return null
            return line.substring(0, end).takeIf(SCHEME::matches)?.lowercase()
        }

        fun parse(line: String): ShareLink? {
            val scheme = schemeOf(line) ?: return null
            val rest = line.substring(line.indexOf("://") + 3)
            val hash = rest.indexOf('#')
            val body = if (hash < 0) rest else rest.substring(0, hash)
            val label = if (hash < 0) "" else percentDecode(rest.substring(hash + 1))
            val beforeQuery = body.substringBefore('?')
            // Unescaped Base64 user names may contain a slash, and paths may contain an @.
            val slash = beforeQuery.indexOf('/')
            var at = if (slash < 0) beforeQuery.lastIndexOf('@') else beforeQuery.lastIndexOf('@', slash)
            if (at < 0) at = beforeQuery.lastIndexOf('@')
            val address = beforeQuery.substring(at + 1)
            val authority = address.substringBefore('/')
            val (host, port) = splitAuthority(authority)
            return ShareLink(
                scheme, body, if (at < 0) null else beforeQuery.substring(0, at), host, port,
                address.substring(authority.length), body.substringAfter('?', ""), label,
            )
        }

        fun splitAuthority(authority: String): Pair<String, String?> {
            if (authority.startsWith('[')) {
                val end = authority.indexOf(']')
                if (end < 0) return "" to null
                val suffix = authority.substring(end + 1)
                // A bracketed host may have no port, or a colon-delimited port/range.
                // Discarding another suffix would silently substitute the protocol's default port.
                if (suffix.isNotEmpty() && !suffix.startsWith(':')) return "" to null
                return authority.substring(1, end) to suffix.takeIf { it.isNotEmpty() }?.drop(1)
            }
            val colon = authority.lastIndexOf(':')
            if (colon < 0) return percentDecode(authority) to null
            return percentDecode(authority.substring(0, colon)) to authority.substring(colon + 1)
        }
    }
}

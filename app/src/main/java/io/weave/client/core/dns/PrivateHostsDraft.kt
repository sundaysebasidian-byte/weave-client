package io.weave.client.core.dns

import io.weave.client.routing.LocalRouteRuleValidator
import java.util.Locale

/** Read-only grammar. The result deliberately cannot hold the user's input or change policy. */
internal data class PrivateHostsDraft(val staticCount: Int, val resolverCount: Int) {
    val count get() = staticCount + resolverCount

    class Invalid(val line: Int) : IllegalArgumentException()

    companion object {
        const val MAX_LENGTH = 8192
        private val nameLabel = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
        private val fields = Regex("[ \\t]+")
        private val resolver = Regex("""(tls|https)://(\[[0-9a-fA-F:]+\]|[0-9.]+)(?::([1-9][0-9]{0,4}))?(/dns-query)?""")

        fun parse(input: String): PrivateHostsDraft {
            if (input.length > MAX_LENGTH) throw Invalid(0)
            val seen = HashSet<String>()
            var addresses = 0
            var resolvers = 0
            for ((index, row) in input.lineSequence().withIndex()) {
                val text = row.trim(' ', '\t')
                if (text.isEmpty()) continue
                val columns = text.split(fields, limit = 3)
                if (columns.size != 2) throw Invalid(index + 1)
                val (rawName, value) = columns
                val name = rawName.lowercase(Locale.ROOT).removeSuffix(".")
                if (rawName.any { it.code >= 128 } || name.length > 253 ||
                    !(name.endsWith(".home.arpa") || name.endsWith(".test")) ||
                    !name.split('.').all(nameLabel::matches) || !seen.add(name) || seen.size > 32
                ) throw Invalid(index + 1)
                when {
                    privateAddress(value) -> addresses++
                    privateResolver(value) -> resolvers++
                    else -> throw Invalid(index + 1)
                }
            }
            return PrivateHostsDraft(addresses, resolvers)
        }

        private fun privateAddress(text: String): Boolean {
            val v4 = LocalRouteRuleValidator.parseIpv4Address(text, text.length)
            if (v4 != null) return v4 ushr 24 == 10 || v4 ushr 20 == 0xac1 || v4 ushr 16 == 0xc0a8
            val v6 = LocalRouteRuleValidator.parseIpv6Address(text) ?: return false
            return v6[0].toInt() and 0xfe == 0xfc
        }

        private fun privateResolver(text: String): Boolean {
            val (scheme, host, port, path) = resolver.matchEntire(text)?.destructured ?: return false
            return privateAddress(host.removeSurrounding("[", "]")) &&
                (port.isEmpty() || port.toInt() in 1..65535) &&
                if (scheme == "https") path == "/dns-query" else path.isEmpty()
        }
    }
}

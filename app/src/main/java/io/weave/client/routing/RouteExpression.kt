package io.weave.client.routing

/** Only compile generated predicates: never forward an arbitrary core regex or config directive. */
internal class RouteExpression private constructor(private val root: Term) {
    fun matches(host: String, protocol: String?, port: Int?): Boolean =
        root.test(host, protocol, port)
    fun rule(action: String): String = "${root.core},$action"

    private class Term(val core: String, val test: (String, String?, Int?) -> Boolean)

    companion object {
        private val range = Regex("""([1-9][0-9]{0,4})(?:-([1-9][0-9]{0,4}))?""")
        // Fixed-width, anchored DNS labels only. No quantifiers, groups, alternations or backreferences.
        private val regexTokens = listOf("[a-z0-9]", "[a-z]", "[0-9]", """\.""")
        private class FixedDomainPattern(private val slots: CharArray, private val width: Int) {
            fun matches(host: String): Boolean {
                if (host.length != width) return false
                for (index in 0 until width) {
                    val c = host[index]
                    val same = when (val slot = slots[index]) {
                        '\u0000' -> c in 'a'..'z' || c in '0'..'9'
                        '\u0001' -> c in 'a'..'z'
                        '\u0002' -> c in '0'..'9'
                        else -> c == slot
                    }
                    if (!same) return false
                }
                return true
            }
        }
        private fun domainRegex(pattern: String): FixedDomainPattern? {
            if (!pattern.startsWith('^') || !pattern.endsWith('$') || pattern.length !in 4..128) return null
            var i = 1
            var labelWidth = 0
            var labels = 1
            val slots = CharArray(pattern.length)
            var width = 0
            while (i < pattern.lastIndex) {
                val token = regexTokens.firstOrNull { pattern.startsWith(it, i) }
                if (token == """\.""") {
                    if (labelWidth == 0) return null
                    labels++
                    labelWidth = 0
                    slots[width++] = '.'
                } else {
                    val c = pattern[i]
                    if (token == null && c !in 'a'..'z' && c !in '0'..'9' && c != '-') return null
                    if (++labelWidth > 63) return null
                    slots[width++] = when (token) {
                        "[a-z0-9]" -> '\u0000'
                        "[a-z]" -> '\u0001'
                        "[0-9]" -> '\u0002'
                        else -> c
                    }
                }
                i += token?.length ?: 1
            }
            return if (labels < 2 || labelWidth == 0) null else FixedDomainPattern(slots, width)
        }

        fun parse(value: String): RouteExpression? {
            if (value.length !in 1..LocalRouteRuleValidator.MAX_VALUE_LENGTH ||
                value.any { it !in ' '..'~' || it == ',' }) return null
            return try { RouteExpression(Parser(value).read()) } catch (_: IllegalArgumentException) { null }
        }
    }

    private class Parser(val s: String) {
        var i = 0
        var nodes = 0
        fun read(): Term = disjunction(0).also { spaces(); require(i == s.length) }
        private fun spaces() { while (i < s.length && s[i] == ' ') i++ }
        private fun take(c: Char): Boolean { spaces(); if (s.getOrNull(i) != c) return false; i++; return true }
        private fun node(core: String, test: (String, String?, Int?) -> Boolean): Term {
            require(++nodes <= 24)
            return Term(core, test)
        }
        private fun disjunction(depth: Int): Term {
            var result = conjunction(depth)
            while (take('|')) {
                val l = result; val r = conjunction(depth)
                result = node("OR,((${l.core}),(${r.core}))") { h,n,p -> l.test(h,n,p) || r.test(h,n,p) }
            }
            return result
        }
        private fun conjunction(depth: Int): Term {
            var result = unary(depth)
            while (take('&')) {
                val l = result; val r = unary(depth)
                result = node("AND,((${l.core}),(${r.core}))") { h,n,p -> l.test(h,n,p) && r.test(h,n,p) }
            }
            return result
        }
        private fun unary(depth: Int): Term {
            require(depth <= 6)
            if (take('!')) {
                val child = unary(depth + 1)
                return node("NOT,((${child.core}))") { h,n,p -> !child.test(h,n,p) }
            }
            if (take('(')) return disjunction(depth + 1).also { require(take(')')) }
            spaces()
            val start = i
            while (i < s.length && s[i] !in " &|!()") i++
            require(start < i)
            val token = s.substring(start, i)
            return when {
                token == "tcp" || token == "udp" ->
                    node("NETWORK,${token.uppercase()}") { _, n, _ -> token.equals(n, true) }
                token.startsWith("port:") -> {
                    val m = requireNotNull(range.matchEntire(token.removePrefix("port:")))
                    val lo = m.groupValues[1].toInt()
                    val hi = m.groupValues[2].ifEmpty { lo.toString() }.toInt()
                    require(lo in 1..65535 && hi in lo..65535)
                    node("DST-PORT," + if (lo == hi) "$lo" else "$lo-$hi") { _, _, p -> p != null && p in lo..hi }
                }
                token.startsWith("re:") -> {
                    val expr = token.removePrefix("re:")
                    val regex = requireNotNull(domainRegex(expr))
                    node("DOMAIN-REGEX,$expr") { h, _, _ -> h.length <= 253 && regex.matches(h) }
                }
                else -> {
                    val sub = token.startsWith("*.")
                    val suffix = token.startsWith("+.")
                    val host = if (sub || suffix) token.substring(2) else token
                    require(LocalRouteRuleValidator.isDomain(host))
                    when {
                        sub -> node("AND,((DOMAIN-SUFFIX,$host),(NOT,((DOMAIN,$host))))") { h, _, _ ->
                            h != host && domainSuffixMatches(h, host)
                        }
                        suffix -> node("DOMAIN-SUFFIX,$host") { h, _, _ -> domainSuffixMatches(h, host) }
                        else -> node("DOMAIN,$host") { h, _, _ -> h == host }
                    }
                }
            }
        }
    }
}

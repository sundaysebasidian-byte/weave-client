package io.weave.client.core.engine

import android.content.Context
import io.weave.client.data.ProfileRecord
import io.weave.client.routing.RuleSetBehavior
import io.weave.client.routing.RuleSetException
import io.weave.client.routing.RuleSetParser
import io.weave.client.subscription.ClashYamlCodec
import io.weave.client.subscription.SubscriptionImportException
import io.weave.client.subscription.convert.ClashNodes
import org.json.JSONObject

/** [path] names the setting only, never its value. */
internal class OverrideProblem(val path: String) : IllegalArgumentException("Invalid override: $path")

/**
 * The user's own part of the core configuration, in the core's YAML format. It is merged into every
 * configuration that Weave generates, so updating a subscription does not touch it.
 *
 * Only settings that cannot weaken the tunnel are accepted: the TUN, the controller, listeners,
 * sharing and the mode stay with Weave. Everything else is reported in [ignored].
 */
internal class ConfigOverride private constructor(
    private val general: Map<String, Any>,
    private val dns: Map<String, Any>,
    private val policies: Map<String, List<String>>,
    private val fakeIpFilter: List<String>,
    private val hosts: Map<String, Any>,
    private val proxies: List<Map<String, Any?>>,
    private val groups: List<Map<String, Any?>>,
    private val providers: Map<String, Pair<RuleSetBehavior, List<String>>>,
    private val rules: List<Rule>,
    val ignored: List<String>,
) {
    /** Everything after the type is kept as written, except for the names that Weave translates. */
    private class Rule(val type: String, val payload: String, val exit: String, val option: String?)

    /** What the surrounding configuration calls the things that an override may refer to. */
    interface Names {
        fun group(name: String): String?
        fun subscription(name: String): String?
        val subscriptions: List<String>
    }

    /** Number of entries per section, in the order they are written. */
    val summary: List<Pair<String, Int>>
        get() = listOf(
            "general" to general.size, "dns" to dns.size + policies.size + fakeIpFilter.size, "hosts" to hosts.size,
            "proxies" to proxies.size, "proxy-groups" to groups.size, "rule-providers" to providers.size, "rules" to rules.size,
        ).filter { it.second > 0 }

    private val own: Set<String> = (proxies + groups).mapTo(hashSetOf()) { it["name"] as String }

    /** Names used as an exit that are neither defined here nor built in: Weave's custom groups. */
    val outerGroups: Set<String>
        get() = (rules.map(Rule::exit) + groups.flatMap { it.names("proxies") } + proxies.mapNotNull { it["dialer-proxy"] as? String })
            .filterTo(linkedSetOf()) { it !in own && it !in BUILT_IN }

    val usedSubscriptions: Set<String> get() = groups.flatMapTo(linkedSetOf()) { it.names("use") }
    val usesAllSubscriptions: Boolean get() = groups.any { it["include-all-providers"] == true }

    private fun exit(name: String, names: Names, path: String): String = when (name) {
        in own -> OWN + name
        in BUILT_IN -> name
        else -> names.group(name) ?: throw OverrideProblem("$path: $name")
    }

    fun rules(names: Names): List<String> = rules.mapIndexed { index, rule ->
        val payload = if (rule.type == "RULE-SET") OWN + rule.payload else rule.payload
        listOfNotNull(rule.type, payload, exit(rule.exit, names, "rules[$index]"), rule.option).joinToString(",")
    }

    /** Adds everything but the rules to a complete configuration written by [MihomoConfigAssembler]. */
    fun merge(yaml: String, names: Names): String {
        val out = StringBuilder(yaml)
        general.forEach { (key, value) ->
            val line = Regex("(?m)^${Regex.escape(key)}: .*$").find(out)
            if (line != null) out.replace(line.range.first, line.range.last + 1, "$key: ${flow(value)}")
            else out.insert(out.startOf("dns:"), "$key: ${flow(value)}\n")
        }
        if (dns.isNotEmpty() || policies.isNotEmpty() || fakeIpFilter.isNotEmpty()) mergeDns(out)
        if (hosts.isNotEmpty()) out.insert(out.startOf("dns:"), "hosts: ${flow(hosts)}\n")
        if (proxies.isNotEmpty()) out.addItems("proxies:", proxies.map { proxy ->
            val dialer = proxy["dialer-proxy"] as? String
            proxy + ("name" to OWN + proxy["name"]) +
                (if (dialer == null) emptyMap() else mapOf("dialer-proxy" to exit(dialer, names, "proxies")))
        })
        if (groups.isNotEmpty()) out.addItems("proxy-groups:", groups.mapIndexed { index, group ->
            val path = "proxy-groups[$index]"
            val sources = if (group["include-all-providers"] == true) names.subscriptions
                else group.names("use").map { names.subscription(it) ?: throw OverrideProblem("$path.use: $it") }
            val members = group.names("proxies").map { exit(it, names, path) }
            if (sources.isEmpty() && members.isEmpty()) throw OverrideProblem(path)
            (group - "include-all-providers" - "use" - "proxies") + ("name" to OWN + group["name"]) +
                (if (sources.isEmpty()) emptyMap() else mapOf("use" to sources)) +
                (if (members.isEmpty()) emptyMap() else mapOf("proxies" to members))
        })
        if (providers.isNotEmpty()) {
            val block = providers.entries.joinToString("") { (name, set) ->
                "  ${quote(OWN + name)}: ${flow(mapOf("type" to "inline", "behavior" to set.first.mihomo, "payload" to set.second))}\n"
            }
            val existing = out.endOfLine("rule-providers:")
            if (existing >= 0) out.insert(existing, block) else out.insert(out.startOf("proxy-groups:"), "rule-providers:\n$block")
        }
        return out.toString()
    }

    private fun mergeDns(out: StringBuilder) {
        val start = out.endOfLine("dns:")
        var end = start
        while (end < out.length && out[end] == ' ') end = out.indexOf("\n", end).let { if (it < 0) out.length else it + 1 }
        val lines = out.substring(start, end).trimEnd('\n').lines().toMutableList()
        dns.forEach { (key, value) ->
            lines.removeAll { it.startsWith("  $key: ") }
            lines += "  $key: ${flow(value)}"
        }
        // With real addresses only there is no such list, and nothing to exclude from it.
        val filter = lines.indexOf("  fake-ip-filter:")
        if (filter >= 0 && fakeIpFilter.isNotEmpty()) {
            // For large user lists, check exact existing YAML lines once, then insert
            // all new items at their original position without repeatedly shifting the tail.
            val existing = if (fakeIpFilter.size >= 32) lines.toHashSet() else null
            val additions = fakeIpFilter.mapNotNull { value ->
                val line = "    - ${quote(value)}"
                line.takeUnless { existing?.contains(it) ?: (it in lines) }
            }
            lines.addAll(filter + 1, additions)
        }
        if (policies.isNotEmpty()) {
            if ("  nameserver-policy:" !in lines) lines += "  nameserver-policy:"
            for (key in policies.keys) {
                val at = lines.indexOfFirst { it == "    $key:" || it == "    ${quote(key)}:" }
                if (at >= 0) do lines.removeAt(at) while (at < lines.size && lines[at].startsWith("      "))
            }
            val at = lines.indexOf("  nameserver-policy:") + 1
            policies.entries.toList().asReversed().forEach { (key, servers) -> lines.add(at, "    ${quote(key)}: ${flow(servers)}") }
        }
        out.replace(start, end, lines.joinToString("\n", postfix = "\n"))
    }

    companion object {
        const val OWN = "own."
        const val LIMIT = 256 * 1024
        private val BUILT_IN = setOf("DIRECT", "REJECT", "REJECT-DROP", "DEFAULT")
        private val GENERAL_FLAGS = setOf("unified-delay", "tcp-concurrent", "disable-keep-alive")
        private val GENERAL_SECONDS = setOf("keep-alive-idle", "keep-alive-interval")
        private val DNS_FLAGS = setOf("prefer-h3", "use-hosts", "use-system-hosts")
        private val GROUP_TYPES = setOf("select", "url-test", "fallback", "load-balance")
        private val STRATEGIES = setOf("consistent-hashing", "round-robin", "sticky-sessions")
        private val GROUP_TEXTS = setOf("filter", "exclude-filter", "exclude-type", "expected-status")
        private val GROUP_NUMBERS = setOf("interval", "tolerance", "timeout", "max-failed-times")
        private val ADDRESS_RULES = setOf("GEOIP", "IP-CIDR", "IP-CIDR6", "IP-SUFFIX", "IP-ASN", "RULE-SET")
        private val LOGICAL_RULES = setOf("AND", "OR", "NOT")
        private val RULES = ADDRESS_RULES + setOf(
            "DOMAIN", "DOMAIN-SUFFIX", "DOMAIN-KEYWORD", "DOMAIN-WILDCARD", "DOMAIN-REGEX", "GEOSITE", "DST-PORT", "SRC-PORT", "NETWORK",
        )
        private val DNS_NAME = Regex("[A-Za-z0-9_+*.:,!@-]{1,300}")
        private val HOST_NAME = Regex("[A-Za-z0-9_+*.-]{1,253}")
        private val HOST_VALUE = Regex("[A-Za-z0-9_.:-]{1,253}")
        private val INNER_RULE = Regex("\\(([A-Z0-9-]+),")

        fun parse(text: String): ConfigOverride {
            if (text.length > LIMIT) throw OverrideProblem("YAML")
            val root = try { ClashYamlCodec.read(text) } catch (_: SubscriptionImportException) { throw OverrideProblem("YAML") }
            val ignored = ArrayList<String>()
            val general = LinkedHashMap<String, Any>()
            val dns = LinkedHashMap<String, Any>()
            val policies = LinkedHashMap<String, List<String>>()
            var fakeIpFilter = emptyList<String>()
            for ((key, value) in root) when (key) {
                in GENERAL_FLAGS -> general[key] = value.flag(key)
                in GENERAL_SECONDS -> general[key] = value.number(key, 5..3600)
                "dns" -> for ((name, child) in value.map(key)) when (name) {
                    in DNS_FLAGS -> dns[name] = child.flag("dns.$name")
                    "cache-algorithm" -> dns[name] = child.oneOf(setOf("lru", "arc"), "dns.$name")
                    "fake-ip-filter" -> fakeIpFilter = child.list("dns.$name").map { it.matching(DNS_NAME, "dns.$name") }.distinct()
                    "nameserver-policy" -> for ((domain, servers) in child.map("dns.$name")) {
                        val path = "dns.$name.$domain"
                        policies[domain.matching(DNS_NAME, "dns.$name")] = servers.list(path).also { list ->
                            // The same check as for DNS in the settings: encrypted servers only.
                            try { MihomoFeatureCompiler.customDnsEndpoints(list.joinToString("\n")) }
                            catch (_: IllegalArgumentException) { throw OverrideProblem(path) }
                        }
                    }
                    else -> ignored += "dns.$name"
                }
                "hosts", "proxies", "proxy-groups", "rule-providers", "rules" -> Unit
                else -> ignored += key
            }
            val hosts = root["hosts"]?.map("hosts")?.entries?.associate { (name, value) ->
                val addresses = value.list("hosts.$name").map { it.matching(HOST_VALUE, "hosts.$name") }
                name.matching(HOST_NAME, "hosts") to (addresses.singleOrNull() ?: addresses)
            }.orEmpty()
            val proxies = if (root["proxies"] == null) emptyList() else {
                val read = try { ClashNodes.read(mapOf("proxies" to root["proxies"])) } catch (_: SubscriptionImportException) { throw OverrideProblem("proxies") }
                read.skipped.firstOrNull()?.let { throw OverrideProblem("proxies: ${it.name}") }
                read.nodes.map { TailscaleState.isolate("override", it) }
            }
            val groups = root["proxy-groups"].objects("proxy-groups").mapIndexed { index, group -> group(group, "proxy-groups[$index]", ignored) }
            val names = (proxies + groups).map { it["name"] as String }
            names.groupingBy { it }.eachCount().entries.firstOrNull { it.value > 1 || it.key in BUILT_IN }?.let { throw OverrideProblem("name: ${it.key}") }
            val providers = root["rule-providers"]?.map("rule-providers")?.entries?.associate { (name, value) ->
                val path = "rule-providers.$name"
                val set = value.map(path)
                // Weave downloads remote lists itself, checks them and keeps the last good version.
                if (set["type"] != null && set["type"] != "inline") throw OverrideProblem("$path.type")
                val behavior = RuleSetBehavior.entries.firstOrNull { it.mihomo == set["behavior"] } ?: throw OverrideProblem("$path.behavior")
                name to (behavior to try { RuleSetParser.parse(set["payload"].list(path).joinToString("\n"), behavior) } catch (_: RuleSetException) {
                    throw OverrideProblem("$path.payload")
                })
            }.orEmpty()
            val rules = root["rules"]?.list("rules").orEmpty().mapIndexedNotNull { index, line ->
                val rule = rule(line, "rules[$index]")
                if (rule == null) ignored += "rules[$index]"
                else if (rule.type == "RULE-SET" && rule.payload !in providers) throw OverrideProblem("rules[$index]: ${rule.payload}")
                rule
            }
            return ConfigOverride(general, dns, policies, fakeIpFilter, hosts, proxies, groups, providers, rules, ignored)
        }

        private fun group(value: Map<String, Any?>, path: String, ignored: MutableList<String>): Map<String, Any?> = buildMap {
            put("name", value["name"].text("$path.name"))
            put("type", value["type"].oneOf(GROUP_TYPES, "$path.type"))
            for ((key, child) in value) when (key) {
                "name", "type" -> Unit
                "proxies", "use" -> put(key, child.list("$path.$key"))
                "include-all", "include-all-providers" -> if (child.flag("$path.$key")) put("include-all-providers", true)
                "lazy" -> put(key, child.flag("$path.$key"))
                "strategy" -> put(key, child.oneOf(STRATEGIES, "$path.$key"))
                "url" -> put(key, child.text("$path.$key").also { if (!it.startsWith("http://") && !it.startsWith("https://")) throw OverrideProblem("$path.$key") })
                in GROUP_NUMBERS -> put(key, child.number("$path.$key", 0..86_400))
                in GROUP_TEXTS -> put(key, child.text("$path.$key"))
                else -> ignored += "$path.$key"
            }
            if (get("type") != "select" && "url" !in this) put("url", MihomoConfigAssembler.HEALTH_CHECK_URL)
            if (get("type") != "select" && "interval" !in this) put("interval", 300)
        }

        /** Null for the catch-all rule: the default exit is chosen on the connection page. */
        private fun rule(line: String, path: String): Rule? {
            val type = line.substringBefore(',').trim().uppercase()
            if (type == "MATCH" || type == "FINAL") return null
            var rest = line.substringAfter(',', "").trim()
            var option: String? = null
            if (type in ADDRESS_RULES && rest.endsWith(",no-resolve")) {
                option = "no-resolve"
                rest = rest.removeSuffix(",no-resolve").trim()
            }
            val split = rest.lastIndexOf(',')
            if (split <= 0) throw OverrideProblem(path)
            val payload = rest.substring(0, split).trim()
            val exit = rest.substring(split + 1).trim()
            val valid = when (type) {
                // A process or rule set inside a condition would be silently wrong, so only plain conditions pass.
                in LOGICAL_RULES -> payload.startsWith("((") && payload.endsWith("))") && payload.count { it == '(' } == payload.count { it == ')' } &&
                    INNER_RULE.findAll(payload).map { it.groupValues[1] }.toList().let { inner ->
                        inner.isNotEmpty() && inner.all { it in LOGICAL_RULES || it in RULES && it != "RULE-SET" }
                    }
                "DOMAIN-REGEX" -> true
                in RULES -> ',' !in payload
                else -> false
            }
            if (!valid || exit.isEmpty() || line.any(Char::isISOControl)) throw OverrideProblem(path)
            return Rule(type, payload, exit, option)
        }

        private fun Map<String, Any?>.names(key: String): List<String> = (this[key] as? List<*>).orEmpty().map(Any?::toString)

        private fun Any?.flag(path: String): Boolean = this as? Boolean ?: throw OverrideProblem(path)
        private fun Any?.number(path: String, range: IntRange): Int = (this as? Int)?.takeIf(range::contains) ?: throw OverrideProblem(path)
        private fun Any?.text(path: String): String =
            (this as? String ?: (this as? Number)?.toString())?.takeIf { it.isNotBlank() && it.length <= 2048 && it.none(Char::isISOControl) }
                ?: throw OverrideProblem(path)
        private fun Any?.oneOf(values: Set<String>, path: String): String = (this as? String)?.takeIf(values::contains) ?: throw OverrideProblem(path)
        private fun String.matching(pattern: Regex, path: String): String = takeIf(pattern::matches) ?: throw OverrideProblem(path)
        private fun Any?.list(path: String): List<String> =
            (this as? List<*> ?: listOf(this)).map { it.text(path) }.ifEmpty { throw OverrideProblem(path) }
        @Suppress("UNCHECKED_CAST")
        private fun Any?.map(path: String): Map<String, Any?> = this as? Map<String, Any?> ?: throw OverrideProblem(path)
        private fun Any?.objects(path: String): List<Map<String, Any?>> =
            if (this == null) emptyList() else (this as? List<*> ?: throw OverrideProblem(path)).mapIndexed { index, item -> item.map("$path[$index]") }

        private fun StringBuilder.startOf(header: String): Int = if (startsWith("$header\n")) 0 else {
            val at = indexOf("\n$header\n")
            check(at >= 0) { "Missing $header" }
            at + 1
        }

        /** Just after the line, or -1. Nested keys are indented, so the text at a line start is unique. */
        private fun StringBuilder.endOfLine(header: String): Int =
            if (startsWith("$header\n")) header.length + 1 else indexOf("\n$header\n").let { if (it < 0) -1 else it + header.length + 2 }

        /** Items of one YAML list share their indentation, which depends on who wrote the list. */
        private fun StringBuilder.addItems(header: String, items: List<Map<String, Any?>>) {
            val at = endOfLine(header)
            check(at > 0) { "Missing $header" }
            val indent = if (this[at] == ' ') "  " else ""
            insert(at, items.joinToString("") { "$indent- ${flow(it)}\n" })
        }

        private fun flow(value: Any?): String = when (value) {
            is Map<*, *> -> value.entries.joinToString(", ", "{", "}") { (key, child) -> "${quote(key as String)}: ${flow(child)}" }
            is List<*> -> value.joinToString(", ", "[", "]", transform = ::flow)
            is String -> quote(value)
            else -> value.toString()
        }

        internal fun quote(value: String): String = buildString {
            append('"')
            for (char in value) when {
                char == '"' || char == '\\' -> append('\\').append(char)
                char.code < 0x20 || char.code in 0x7f..0x9f || char.code == 0x2028 || char.code == 0x2029 -> append("\\u%04x".format(char.code))
                else -> append(char)
            }
            append('"')
        }
    }
}

/** Keeps the text as the user wrote it, comments included. */
internal class ConfigOverrideStore(context: Context) {
    data class Saved(val text: String, val enabled: Boolean)

    private val record = ProfileRecord(context, "config_override_v1")

    fun read(): Saved? = record.read()?.let(::decode)

    fun save(saved: Saved?) = record.write(saved?.takeIf { it.text.isNotBlank() }?.let(::encode))

    companion object {
        fun encode(saved: Saved): JSONObject = JSONObject().put("enabled", saved.enabled).put("text", saved.text)
        fun decode(json: JSONObject) = Saved(json.getString("text"), json.getBoolean("enabled"))
    }
}

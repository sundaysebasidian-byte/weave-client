package io.weave.client.routing

import io.weave.client.core.engine.MihomoFeatureCompiler
import io.weave.client.domain.DnsProfile
import io.weave.client.domain.NetworkPreferences
import io.weave.client.domain.ProxyNode
import io.weave.client.subscription.ClashYamlCodec

/** Only typed additions; neither the YAML nor its provider/controller sections reach the runtime. */
internal data class ClashRouteOverlay(
    val groups: List<CustomProxyGroup>,
    val rules: List<LocalRouteRule>,
    val dns: List<DnsOverride>,
    val omitted: Int,
) {
    data class Selection(val groups: Boolean = true, val rules: Boolean = true, val dns: Boolean = true)

    fun selected(selection: Selection): ClashRouteOverlay = copy(
        groups = if (selection.groups) groups else emptyList(),
        rules = if (selection.rules) rules.filter { selection.groups || it.groupId == null } else emptyList(),
        dns = if (selection.dns) dns else emptyList(),
    )

    companion object {
        const val LIMIT = 128 * 1024
        private val portRange = Regex("[1-9][0-9]{0,4}(-[1-9][0-9]{0,4})?")
        private val rulesByName = mapOf("DOMAIN" to LocalRuleType.DOMAIN, "DOMAIN-SUFFIX" to LocalRuleType.DOMAIN_SUFFIX,
            "DOMAIN-KEYWORD" to LocalRuleType.DOMAIN_KEYWORD, "IP-CIDR" to LocalRuleType.IP_CIDR, "IP-CIDR6" to LocalRuleType.IP_CIDR6)

        fun parse(text: String, nodes: List<ProxyNode>, preferences: NetworkPreferences): ClashRouteOverlay {
            require(text.length in 1..LIMIT)
            val root = ClashYamlCodec.read(text)
            val catalogue = indexClashOverlayNodes(nodes)
            val rawGroups = root["proxy-groups"] as? List<*> ?: emptyList<Any>()
            val rawRules = root["rules"] as? List<*> ?: emptyList<Any>()
            val rawDns = root["dns"] as? Map<*, *> ?: emptyMap<Any, Any>()
            require(rawGroups.size <= 256 && rawRules.size <= 4096)
            val names = rawGroups.mapNotNull { (it as? Map<*, *>)?.get("name") as? String }.groupingBy { it }.eachCount()
            val ids = names.filter { (name, count) ->
                count == 1 && name !in setOf("DEFAULT", "DIRECT", "REJECT") && name !in catalogue
            }.mapValues { java.util.UUID.randomUUID().toString() }
            val candidates = rawGroups.mapNotNull { value ->
                val row = value as? Map<*, *> ?: return@mapNotNull null
                if (row.keys.any { it !in setOf("name", "type", "proxies") }) return@mapNotNull null
                val name = row["name"] as? String ?: return@mapNotNull null
                val id = ids[name] ?: return@mapNotNull null
                val strategy = CustomGroupStrategy.entries.singleOrNull { it.mihomoType == row["type"] } ?: return@mapNotNull null
                val members = row["proxies"] as? List<*> ?: return@mapNotNull null
                if (members.size !in 1..CustomProxyGroupValidator.MAX_MEMBERS) return@mapNotNull null
                val nested = members.all { it is String && it in ids }
                val children = if (nested) members.map { ids.getValue(it as String) } else emptyList()
                val refs = if (nested) emptyList() else members.map { key ->
                    val node = catalogue[key] ?: return@mapNotNull null
                    NodeRef(node.subscriptionId, node.id)
                }
                val group = CustomProxyGroup(id, name, strategy, refs, childGroups = children)
                runCatching { CustomProxyGroupValidator.normalize(group) }.getOrNull()?.takeIf { it == group }
            }
            // Resolve forward references as one graph. Never flatten a child or keep a partial group.
            val graph = groupGraph(candidates, nodes)
            val groups = candidates.filter { graph.resolve(it.id) != null }
            val targets = groups.associate { it.name to it.id }
            val rules = rawRules.mapNotNull { raw ->
                val parts = (raw as? String)?.split(',', limit = 5)?.map(String::trim) ?: return@mapNotNull null
                if (parts.size !in 3..4) return@mapNotNull null
                val type = parts[0]
                if (parts.size == 4 && (parts[3] != "no-resolve" || type !in setOf("IP-CIDR", "IP-CIDR6"))) {
                    return@mapNotNull null
                }
                val predicate = when (type) {
                    "DST-PORT" -> if (parts[1].matches(portRange)) "port:${parts[1]}" else return@mapNotNull null
                    "NETWORK" -> parts[1].lowercase().takeIf { it == "tcp" || it == "udp" } ?: return@mapNotNull null
                    else -> null
                }
                val kind = if (predicate != null) LocalRuleType.EXPRESSION else rulesByName[type] ?: return@mapNotNull null
                val group = targets[parts[2]]
                val action = if (group != null) LocalRuleAction.REJECT else
                    LocalRuleAction.entries.singleOrNull { it.name == parts[2] } ?: return@mapNotNull null
                runCatching { LocalRouteRuleValidator.normalize(LocalRouteRule(type = kind, value = predicate ?: parts[1],
                    action = action, groupId = group)) }.getOrNull()
            }
            val policies = rawDns["nameserver-policy"] as? Map<*, *> ?: emptyMap<Any, Any>()
            val filters = rawDns["fake-ip-filter"] as? List<*> ?: emptyList<Any>()
            val resolvers = DnsProfile.entries.filterNot { it == DnsProfile.CUSTOM }.associateBy {
                MihomoFeatureCompiler.encryptedNameServers(preferences.copy(dnsProfile = it))
            }
            val overrides = linkedMapOf<String, DnsOverride>()
            var accepted = 0
            fun suffix(raw: Any?): String? {
                if (raw !is String || !raw.startsWith("+.")) return null
                return runCatching { normalizedSuffix(raw) }.getOrNull()
            }
            for ((selector, endpoints) in policies) {
                val domain = suffix(selector) ?: continue
                val addresses = if (endpoints is List<*>) endpoints else listOf(endpoints)
                val resolver = resolvers.entries.singleOrNull { it.key == addresses }?.value
                val custom = if (resolver != null) "" else addresses.takeIf { list -> list.all { it is String } }
                    ?.joinToString("\n")?.let(DnsOverride::normalizedServers) ?: continue
                overrides[domain] = DnsOverride(domain, resolver ?: DnsProfile.CUSTOM, false, custom)
                accepted++
            }
            if (rawDns["fake-ip-filter-mode"] in listOf(null, "blacklist")) {
                for (selector in filters) {
                    val domain = suffix(selector) ?: continue
                    overrides[domain] = overrides[domain]?.copy(realAddress = true) ?: DnsOverride(domain, null, true)
                    accepted++
                }
            }
            val other = root.keys.count { it !in setOf("proxy-groups", "rules", "dns") } +
                rawDns.keys.count { it !in setOf("nameserver-policy", "fake-ip-filter") }
            val omitted = other + rawGroups.size - groups.size + rawRules.size - rules.size + policies.size + filters.size - accepted
            return ClashRouteOverlay(groups, rules, overrides.values.toList(), omitted)
        }
    }
}

/** Retain only the unique node per exact name; null records an ambiguous name. */
internal fun indexClashOverlayNodes(nodes: List<ProxyNode>): Map<String, ProxyNode?> {
    val byName = HashMap<String, ProxyNode?>()
    for (node in nodes) {
        val name = node.name
        byName[name] = if (byName.containsKey(name)) null else node
    }
    return byName
}

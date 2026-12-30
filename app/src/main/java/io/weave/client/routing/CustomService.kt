package io.weave.client.routing

import io.weave.client.domain.RouteTarget
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

data class CustomService(
    val id: String,
    val name: String,
    val icon: ServiceCategory,
    val entries: List<String>,
    val target: RouteTarget? = null,
) {
    init {
        require(UUID.fromString(id).toString() == id)
        require(name.isNotBlank() && name.length <= 48 && name.none { it.isISOControl() })
        require(entries.size in 1..MAX_ENTRIES && entries.distinct().size == entries.size)
        require(entries.all { normalize(it) == it })
    }

    fun rules(exit: String): List<String> = entries.map {
        when {
            '/' !in it -> "DOMAIN-SUFFIX,$it,$exit"
            ':' in it -> "IP-CIDR6,$it,$exit,no-resolve"
            else -> "IP-CIDR,$it,$exit,no-resolve"
        }
    }

    fun match(host: String): String? {
        val v4 = LocalRouteRuleValidator.parseIpv4Address(host, host.length)
        val v6 = if (':' in host) LocalRouteRuleValidator.parseIpv6Address(host) else null
        return entries.firstOrNull {
            if ('/' !in it) domainSuffixMatches(host, it)
            else networkContains(it, v4, v6)
        }
    }

    companion object {
        const val MAX_SERVICES = 16
        const val MAX_ENTRIES = 128

        fun normalize(input: String): String {
            if ('/' !in input) return normalizedSuffix(input)
            val value = input.trim().lowercase()
            LocalRouteRuleValidator.validate(if (':' in value) LocalRuleType.IP_CIDR6 else LocalRuleType.IP_CIDR, value)
            return value
        }
    }
}

internal data class ServiceBook(val exits: ServiceExits = emptyMap(), val custom: List<CustomService> = emptyList()) {
    init {
        require(custom.size <= CustomService.MAX_SERVICES)
        require(custom.distinctBy { it.id }.size == custom.size && custom.distinctBy { it.name.lowercase() }.size == custom.size)
    }

    // Old readers enumerate only the six known keys in serviceExits.
    fun encode(): JSONObject = ServiceExitCodec.encode(exits).apply {
        if (custom.isNotEmpty()) put("custom", JSONArray().apply {
            for (service in custom) put(JSONObject().put("id", service.id).put("name", service.name)
                .put("icon", service.icon.id).put("entries", JSONArray(service.entries))
                .put("target", service.target?.let(ServiceExitCodec::encodeTarget)))
        })
    }

    companion object {
        fun decode(data: JSONObject): ServiceBook {
            val rows = if (data.has("custom")) data.getJSONArray("custom") else JSONArray()
            require(rows.length() <= CustomService.MAX_SERVICES)
            return ServiceBook(ServiceExitCodec.decode(data), List(rows.length()) { index ->
                val row = rows.getJSONObject(index)
                val entries = row.getJSONArray("entries")
                require(entries.length() <= CustomService.MAX_ENTRIES)
                CustomService(row.getString("id"), row.getString("name"), requireNotNull(ServiceCategory.of(row.getString("icon"))),
                    List(entries.length()) { entries.getString(it) },
                    if (row.has("target")) ServiceExitCodec.decodeTarget(row.getJSONObject("target")) else null)
            })
        }
    }
}

internal data class CustomConflict(val id: String, val builtin: ServiceCategory?, val earlier: String?, val count: Int, val example: String)

internal fun ServiceBook.conflicts(catalog: ServiceCatalog, local: List<LocalRouteRule>): List<CustomConflict> = buildList {
    val active = custom.filter { it.target != null }
    for ((index, service) in active.withIndex()) {
        val target = requireNotNull(service.target)
        val covered = mutableMapOf<Pair<ServiceCategory?, String?>, MutableList<String>>()
        val prior = active.take(index)
        for (entry in service.entries) {
            val ip = entry.takeIf { '/' in it }?.substringBefore('/')
            val host = if (ip == null) entry else ""
            val rule = LocalRuleMatcher.firstMatch(host, ip, local)
            // These three sources are ordered. A decisive earlier match, even
            // when it agrees with the target, must not scan lower-priority lists.
            val key = if (rule != null) {
                if (ServiceConflicts.sameExit(rule, target)) continue
                null to null
            } else {
                val builtin = ServiceCategory.entries.firstOrNull {
                    it in exits && (if (ip == null) catalog.match(it, host) else catalog.matchAddress(it, ip)) != null
                }
                if (builtin != null) {
                    if (ServiceConflicts.sameExit(exits.getValue(builtin), target)) continue
                    builtin to null
                } else {
                    val earlier = prior.firstOrNull { it.match(ip ?: host) != null } ?: continue
                    if (ServiceConflicts.sameExit(requireNotNull(earlier.target), target)) continue
                    null to earlier.name
                }
            }
            covered.getOrPut(key) { mutableListOf() }.add(entry)
        }
        covered.forEach { (winner, rows) -> add(CustomConflict(service.id, winner.first, winner.second, rows.size, rows.first())) }
    }
}

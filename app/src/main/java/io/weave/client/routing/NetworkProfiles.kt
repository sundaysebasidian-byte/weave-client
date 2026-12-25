package io.weave.client.routing

import io.weave.client.core.engine.MihomoFeatureCompiler
import io.weave.client.core.engine.AutomaticGroupConfig
import io.weave.client.domain.AutomaticStrategy
import io.weave.client.domain.DnsProfile
import io.weave.client.domain.NetworkPreferences
import io.weave.client.domain.StrategyScope
import io.weave.client.subscription.SubscriptionUrlPolicy
import java.util.UUID

enum class LinkClass { ANY, WIFI, CELLULAR, TRUSTED, METERED, OTHER }

data class NetworkScene(
    val strategy: AutomaticStrategy,
    val dns: DnsProfile?,
    val scope: StrategyScope,
    val domesticDirect: Boolean,
    val intervalSeconds: Int,
) {
    init {
        require(dns != DnsProfile.CUSTOM)
        require(intervalSeconds in listOf(0, 60, 180, 300, 900))
    }

    fun apply(base: NetworkPreferences) = base.copy(
        automaticStrategy = strategy,
        dnsProfile = dns ?: base.dnsProfile,
        strategyScope = scope,
        domesticDirect = domesticDirect,
    )
}

enum class DestinationAction { DEFAULT, REJECT, DIRECT, GROUP }

data class AppDomainRule(
    val app: String, val domain: String, val action: DestinationAction,
    val link: LinkClass = LinkClass.ANY, val group: String? = null, val until: Long = 0,
    val created: RuleClock? = null,
    val type: LocalRuleType = LocalRuleType.DOMAIN_SUFFIX,
    val pinned: io.weave.client.domain.RouteTarget? = null,
) {
    init {
        require(app.length <= 255 && (packagePattern.matches(app) || app.isEmpty() && domain.isNotEmpty() && (until > 0 || pinned != null)))
        when (type) {
            LocalRuleType.DOMAIN_SUFFIX -> require(domain.isEmpty() || domain == normalizedSuffix(domain))
            LocalRuleType.DOMAIN, LocalRuleType.IP_CIDR, LocalRuleType.IP_CIDR6 ->
                require(LocalRouteRuleValidator.normalize(LocalRouteRule(type = type, value = domain, action = LocalRuleAction.DEFAULT)).value == domain)
            else -> throw IllegalArgumentException()
        }
        if (created != null) require(until - created.wall in 1..MAX_RULE_DURATION)
        require((action == DestinationAction.GROUP) == (group != null))
        if (group != null) require(UUID.fromString(group).toString() == group)
        require(until >= 0)
        if (pinned != null) {
            require(action == DestinationAction.REJECT && pinned.kind in
                setOf(io.weave.client.domain.RouteKind.FIXED, io.weave.client.domain.RouteKind.AUTO))
        }
    }

    val selector get() = Triple(app, type to domain, link) to (until > 0)

    fun compile(uid: Int, available: Set<String>, pinnedOutlet: String? = null): String {
        require(uid > 0 || app.isEmpty())
        val target = pinnedOutlet ?: when (action) {
            DestinationAction.GROUP -> if (group in available) "group.$group" else "REJECT"
            else -> action.name
        }
        if (domain.isEmpty()) return "UID,$uid,$target"
        val predicate = type.name.replace('_', '-') + "," + domain
        val suffix = if (type == LocalRuleType.IP_CIDR || type == LocalRuleType.IP_CIDR6) ",no-resolve" else ""
        return if (app.isEmpty()) "$predicate,$target$suffix"
        else "AND,((UID,$uid),($predicate$suffix)),$target"
    }

    companion object { private val packagePattern = Regex("[a-zA-Z][a-zA-Z0-9_]*(?:[.][a-zA-Z0-9_]+)*") }
}

internal fun normalizedSuffix(input: String): String {
    val suffix = input.trim().lowercase().removePrefix("+.").removePrefix(".").removeSuffix(".")
    LocalRouteRuleValidator.validate(LocalRuleType.DOMAIN_SUFFIX, suffix)
    require(suffix.first() != '.' && !suffix.all { it.isDigit() || it == '.' })
    return suffix
}

/** [servers] holds the encrypted addresses of a CUSTOM resolver, one per line. */
data class DnsOverride(
    val domain: String, val resolver: DnsProfile?, val realAddress: Boolean, val servers: String = "",
) {
    init {
        require(domain == normalizedSuffix(domain))
        require(resolver != null || realAddress)
        require((resolver == DnsProfile.CUSTOM) == servers.isNotEmpty())
        if (servers.isNotEmpty()) require(MihomoFeatureCompiler.customDnsEndpoints(servers).joinToString("\n") == servers)
    }

    fun nameServers(preferences: NetworkPreferences): List<String> = MihomoFeatureCompiler.policyNameServers(
        preferences.copy(dnsProfile = requireNotNull(resolver),
            customDnsEndpoint = servers.ifEmpty { preferences.customDnsEndpoint }),
    )

    companion object {
        /** Null while the typed addresses are not usable. */
        fun normalizedServers(input: String): String? = try {
            MihomoFeatureCompiler.customDnsEndpoints(input).joinToString("\n")
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

data class NetworkProfiles(
    val scenes: Map<LinkClass, NetworkScene> = emptyMap(),
    val appRules: List<AppDomainRule> = emptyList(),
    val dns: List<DnsOverride> = emptyList(),
    val healthUrl: String = "",
    val tolerance: Int = 80,
    val quietHours: Boolean = false,
    val sampleMiB: Int = 1,
    val quietStart: Int = 23,
    val quietEnd: Int = 7,
) {
    init {
        require(quietStart in 0..23 && quietEnd in 0..23 && quietStart != quietEnd)
        require(scenes.keys.none { it == LinkClass.ANY || it == LinkClass.OTHER })
        require(appRules.size <= MAX_APP_RULES && appRules.distinctBy { it.selector }.size == appRules.size)
        require(dns.size <= MAX_DNS_RULES && dns.distinctBy { it.domain }.size == dns.size)
        require(tolerance in 0..1000 && sampleMiB in listOf(0, 1, 2, 4))
        require(validHealthUrl(healthUrl))
    }

    companion object {
        internal const val MAX_APP_RULES = 256
        internal const val MAX_DNS_RULES = 64
        private val healthAddress = Regex("https://[a-zA-Z0-9.-]*[a-zA-Z]/[a-zA-Z0-9/_~.-]*")

        internal fun validHealthUrl(address: String): Boolean {
            if (address.isEmpty()) return true
            if (address.length > 256 || !healthAddress.matches(address)) return false
            return try {
                val host = SubscriptionUrlPolicy().validate(address).host
                '.' in host
            } catch (_: IllegalArgumentException) {
                false
            }
        }
    }

    fun nextBoundary(now: java.time.ZonedDateTime): Long? {
        if (!quietHours) return null
        return listOf(quietStart, quietEnd).minOf { hour ->
            fun at(day: java.time.LocalDate) = day.atTime(hour, 0).atZone(now.zone)
            val today = at(now.toLocalDate())
            val next = if (today.isAfter(now)) today else at(now.toLocalDate().plusDays(1))
            next.toInstant().toEpochMilli()
        }
    }

    fun resolve(link: LinkClass, now: Long, hour: Int, clock: RuleClock? = null): ActiveNetworkProfile {
        val inheritsWifi = link == LinkClass.TRUSTED || link == LinkClass.METERED
        val selected = scenes[link] ?: if (inheritsWifi) scenes[LinkClass.WIFI] else null
        val rules = appRules.filter {
            (it.until == 0L || it.until > now && (clock == null || it.remaining(clock) > 0)) &&
                (it.link == link || it.link == LinkClass.ANY || inheritsWifi && it.link == LinkClass.WIFI)
        }.sortedWith(
            compareByDescending<AppDomainRule> { it.domain.length }
                .thenByDescending { it.type == LocalRuleType.DOMAIN }
                .thenByDescending { it.until > 0 }
                .thenByDescending { it.link == link }
                .thenBy { it.link == LinkClass.ANY },
        ).distinctBy { Triple(it.app, it.type, it.domain) }
        val inQuietPeriod = if (quietStart < quietEnd) hour in quietStart until quietEnd
            else hour >= quietStart || hour < quietEnd
        val interval = if (quietHours && inQuietPeriod) 900 else selected?.intervalSeconds ?: 0
        return ActiveNetworkProfile(selected, rules, dns, healthUrl, tolerance, interval)
    }
}

data class ActiveNetworkProfile(
    val scene: NetworkScene? = null,
    val rules: List<AppDomainRule> = emptyList(),
    val dns: List<DnsOverride> = emptyList(),
    val url: String = "",
    val tolerance: Int = 80,
    val interval: Int = 0,
) {
    fun tune(base: AutomaticGroupConfig) = base.copy(
        intervalSeconds = interval.takeIf { it > 0 } ?: base.intervalSeconds,
        tolerance = base.tolerance?.let { tolerance },
    )
}

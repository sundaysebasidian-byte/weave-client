package io.weave.client.ui

import io.weave.client.core.diagnostics.RuleUse
import io.weave.client.core.vpn.InstalledRuleStats
import io.weave.client.routing.LocalRouteRule
import io.weave.client.routing.LocalRuleCompiler

/** Require an uninterrupted hour on this installed ruleset, not merely an old VPN session. */
internal fun unusedRule(
    row: RuleUse, stats: InstalledRuleStats?, now: Long, rules: List<LocalRouteRule>,
    revision: String = LocalRuleCompiler.revision(rules),
): LocalRouteRule? {
    if (stats == null || stats.revision != revision || stats.startedElapsed <= 0 || now - stats.startedElapsed < 3_600_000L ||
        stats.first < 0 || row.hits != 0L || row.hitAt != 0L || !row.checked) return null
    val id = stats.ids.getOrNull(row.index - stats.first) ?: return null
    return rules.singleOrNull { it.id == id && it.enabled }
}

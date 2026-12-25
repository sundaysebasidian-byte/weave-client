package io.weave.client.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.weave.client.core.engine.ManualScenario
import io.weave.client.core.quality.ThroughputSamples
import io.weave.client.core.quality.AndroidProbeHistory
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.weave.client.R
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.Subscription
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ManualScenarioPanel(subscription: Subscription, nodes: List<ProxyNode>, health: SubscriptionHealthState) {
    val copy = rememberAppOwnedCopy()
    var opened by remember(subscription.id) { mutableStateOf(false) }
    TextButton(onClick = { opened = !opened }, modifier = Modifier.flushStart()) { Text("手动推荐") }
    if (!opened) return
    var selected by remember(subscription.id) { mutableStateOf(ManualScenario.AI) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        ManualScenario.entries.forEach { scenario ->
            FilterChip(selected == scenario, { selected = scenario }, { Text(copy(scenario.caption), translate = false) })
        }
    }
    if (selected == ManualScenario.VIDEO || selected == ManualScenario.DOWNLOAD) {
        ThroughputChoice(subscription, nodes, selected, copy("缺少实测依据"))
        return
    }
    val checked = health.checkedAtMillis
    val expires = subscription.quota?.expireAtMillis
    val now = System.currentTimeMillis()
    val until = if (checked != null && checked in (now - ManualScenario.FRESH_MS + 1)..now)
        minOf(checked + ManualScenario.FRESH_MS, expires ?: Long.MAX_VALUE) else now
    var elapsed by remember(checked, expires, subscription.id) { mutableStateOf(false) }
    LaunchedEffect(until) {
        val left = until - System.currentTimeMillis()
        if (left > 0) delay(left)
        elapsed = true
    }
    val quota = subscription.quota
    val available = !elapsed && until > now && subscription.enabled && subscription.hasRuntimePayload &&
        health.subscriptionId == subscription.id && !health.running && health.error == null &&
        (subscription.updatedAtMillis ?: 0L) <= (checked ?: 0L) &&
        !(quota != null && quota.totalBytes > 0 && quota.usedBytes >= quota.totalBytes)
    val shortlist = if (!available) null else {
        val scope = remember(nodes, subscription.id, selected, health.nodes) { Any() }
        val project = remember(scope) { { check: () -> Unit ->
            val unique = uniqueScenarioNodeNames(nodes, subscription.id, check)
            selected.shortlist(health.nodes, unique)
        } }
        rememberNodeProjection(maxOf(nodes.size, health.nodes.size), scope, project)
    }
    val result = shortlist?.firstOrNull()
    val displayName = remember(result, nodes) { result?.let { row ->
        nodes.find { it.name == row.name }?.alias ?: row.name
    } }
    Text(result?.let { "$displayName · ${it.successfulSamples}/${it.samples} · p50 ${it.latencyMs} ms · p95 ${it.p95LatencyMs} ms" +
        (if (selected == ManualScenario.GAMING) " · Δ ${it.jitterMs} ms" else "") } ?: copy("缺少实测依据"), translate = false)
    Text("推荐仅依据延迟和稳定性。", style = MaterialTheme.typography.bodySmall)
    if (result != null && (selected == ManualScenario.AI || selected == ManualScenario.GAMING)) {
        ScenarioCheck(subscription.id, shortlist.map { it.name }, selected)
    }
}

/** A third matching name is still ambiguous. Names from another provider do not affect this one. */
internal fun uniqueScenarioNodeNames(nodes: List<ProxyNode>, provider: String, check: () -> Unit): Set<String> {
    val unique = HashSet<String>()
    val duplicates = HashSet<String>()
    for ((index, node) in nodes.withIndex()) {
        if (index % 128 == 0) check()
        if (node.subscriptionId == provider && node.name !in duplicates && !unique.add(node.name)) {
            duplicates.add(node.name)
            unique.remove(node.name)
        }
    }
    return unique
}


@Composable
private fun ThroughputChoice(subscription: Subscription, nodes: List<ProxyNode>, scenario: ManualScenario, missing: String) {
    val context = LocalContext.current
    var choice by remember(subscription, nodes, scenario) { mutableStateOf<ThroughputSamples.Choice?>(null) }
    LaunchedEffect(subscription, nodes, scenario) {
        val quota = subscription.quota
        if (!subscription.enabled || !subscription.hasRuntimePayload ||
            (quota != null && quota.totalBytes > 0 && quota.usedBytes >= quota.totalBytes)) return@LaunchedEffect
        while (true) {
            val now = System.currentTimeMillis()
            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                ThroughputSamples.choose(subscription, nodes, AndroidProbeHistory.transport(context), scenario, now)
            }
            val expiry = minOf(result?.expires ?: 0L, quota?.expireAtMillis ?: Long.MAX_VALUE)
            choice = result?.takeIf { expiry > now }
            if (choice == null) break
            delay(minOf(10_000L, expiry - now))
        }
    }
    Text(choice?.let { "${it.node.alias ?: it.node.name} · ${"%.1f".format(it.mbps)} Mbps × ${it.count}" } ?: missing, translate = false)
    Text(stringResource(R.string.net_speed_help), style = MaterialTheme.typography.bodySmall, translate = false)
}

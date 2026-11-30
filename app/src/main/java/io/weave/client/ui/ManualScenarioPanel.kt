package io.weave.client.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import io.weave.client.core.engine.ManualScenario
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.Subscription
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ManualScenarioPanel(subscription: Subscription, nodes: List<ProxyNode>, health: SubscriptionHealthState) {
    val copy = rememberAppOwnedCopy()
    var opened by remember(subscription.id) { mutableStateOf(false) }
    TextButton(onClick = { opened = !opened }) { Text("手动推荐") }
    if (!opened) return
    var selected by remember(subscription.id) { mutableStateOf(ManualScenario.AI) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        ManualScenario.entries.forEach { scenario ->
            FilterChip(selected == scenario, { selected = scenario }, { Text(copy(scenario.caption), translate = false) })
        }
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
    val result = if (!available || selected == ManualScenario.VIDEO || selected == ManualScenario.DOWNLOAD) null else {
        val scope = remember(nodes, subscription.id, selected, health.nodes) { Any() }
        val project = remember(scope) { { check: () -> Unit ->
            val unique = uniqueScenarioNodeNames(nodes, subscription.id, check)
            selected.candidate(health.nodes, unique)
        } }
        rememberNodeProjection(maxOf(nodes.size, health.nodes.size), scope, project)
    }
    Text(result?.let { "${it.name} · ${it.successfulSamples}/${it.samples} · p50 ${it.latencyMs} ms · p95 ${it.p95LatencyMs} ms" +
        (if (selected == ManualScenario.GAMING) " · Δ ${it.jitterMs} ms" else "") } ?: copy("缺少实测依据"), translate = false)
    Text("仅参考探测延迟；服务可用性、UDP 和带宽未验证。", style = MaterialTheme.typography.bodySmall)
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

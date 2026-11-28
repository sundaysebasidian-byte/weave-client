package io.weave.client.ui

import io.weave.client.core.dns.DnsProbeQuality
import io.weave.client.core.dns.DnsProbeResult
import io.weave.client.core.dns.dnsQualityOrder
import io.weave.client.domain.DnsProfile

internal data class DnsProbePanelRows(val profiles: List<DnsProfile>, val slowestMs: Int?)

private val standardProfiles = DnsProfile.entries.filterNot { it == DnsProfile.CUSTOM }
private val unmeasured = DnsProbeQuality(0, 0, null, null)

/** Only complete runs rank rows. Build one quality per measured profile, not two per comparison. */
internal fun dnsProbePanelRows(running: Boolean, results: Map<DnsProfile, DnsProbeResult>): DnsProbePanelRows {
    val profiles = if (DnsProfile.CUSTOM in results) DnsProfile.entries else standardProfiles
    var slowest: Int? = null
    for (result in results.values) {
        val latency = result.latencyMs ?: continue
        if (result.available && (slowest == null || latency > slowest)) slowest = latency
    }
    if (running || results.isEmpty()) return DnsProbePanelRows(profiles, slowest)
    val qualities = results.mapValues { (_, it) -> DnsProbeQuality(it.attempts, it.answered, it.latencyMs, it.jitterMs) }
    return DnsProbePanelRows(profiles.sortedWith { left, right ->
        dnsQualityOrder.compare(qualities[left] ?: unmeasured, qualities[right] ?: unmeasured)
    }, slowest)
}

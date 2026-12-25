package io.weave.client.core.diagnostics

import io.weave.client.routing.LocalRouteRuleValidator
import java.time.Instant

/**
 * Existing answers only. A fresh DNS request could follow a changed real-IP exception
 * or a hosts alias. Even a positive answer is only a candidate for Android's socket check.
 */
internal class RecordedFakeIps(record: NetworkRecord) {
    private data class Mapping(val ip: String, val at: Long)

    private val answers = HashMap<String, Mapping>()

    val isEmpty get() = answers.isEmpty()

    init {
        if (record.enabled) {
            val owners = HashMap<String, String>()
            val rejected = HashSet<String>()
            for (row in record.queries) {
                // The Android profile has no fake-ip-range6. Empty AAAA answers are normal.
                if (row.type != "A") continue
                val host = row.name.lowercase()
                val address = row.answers.singleOrNull()
                if (row.source != RecordedQuery.Source.FAKE_IP || row.outcome != RecordedQuery.Outcome.ANSWERED ||
                    row.at <= 0 || address == null || !isPoolAddress(address)
                ) {
                    rejected.add(host)
                    continue
                }
                val other = owners.putIfAbsent(address, host)
                if (other != null && other != host) {
                    rejected.add(host)
                    rejected.add(other)
                }
                val previous = answers[host]
                if (previous != null && previous.ip != address) rejected.add(host)
                if (previous == null || row.at < previous.at) answers[host] = Mapping(address, row.at)
            }
            rejected.forEach(answers::remove)
        }
    }

    fun destination(host: String, source: String, startedAt: Instant): String? {
        if (host.length !in 1..253 || host.any { it.code !in 33..126 } ||
            LocalRouteRuleValidator.parseIpv4Address(source, source.length) == null
        ) return null
        return answers[host.lowercase()]?.takeIf { Instant.ofEpochMilli(it.at) <= startedAt }?.ip
    }

    private fun isPoolAddress(address: String): Boolean =
        address.startsWith("198.18.") && LocalRouteRuleValidator.parseIpv4Address(address, address.length) != null
}

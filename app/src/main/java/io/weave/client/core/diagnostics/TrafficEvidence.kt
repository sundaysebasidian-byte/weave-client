package io.weave.client.core.diagnostics

import java.time.LocalDate
import java.util.UUID

internal enum class EvidenceRoute { DIRECT, REJECT, UNKNOWN }
internal enum class EvidenceRule { DOMAIN, IP, PROCESS, PORT, NETWORK, RULE_SET, LOGIC, MATCH, UNKNOWN }
internal enum class EvidenceAxis { ROUTE, RULE }

internal fun evidenceRoute(terminal: String?): EvidenceRoute = when (terminal) {
    "DIRECT", "WEAVE-DIRECT" -> EvidenceRoute.DIRECT
    "REJECT", "REJECT-DROP" -> EvidenceRoute.REJECT
    else -> EvidenceRoute.UNKNOWN
}

// Common native spellings avoid normalizing and allocating a second string per live connection.
internal fun evidenceRule(raw: String): EvidenceRule = when (raw) {
    "Domain", "DomainSuffix", "DomainKeyword", "GeoSite" -> EvidenceRule.DOMAIN
    "GeoIP", "IPCIDR", "IPASN" -> EvidenceRule.IP
    "ProcessName", "ProcessPath" -> EvidenceRule.PROCESS
    "RuleSet" -> EvidenceRule.RULE_SET
    "Match" -> EvidenceRule.MATCH
    else -> normalizedEvidenceRule(raw)
}

private fun normalizedEvidenceRule(raw: String): EvidenceRule = when (raw.lowercase(java.util.Locale.ROOT).replace("-", "")) {
    "domain", "domainsuffix", "domainkeyword", "domainregex", "domainwildcard", "geosite" -> EvidenceRule.DOMAIN
    "geoip", "ipcidr", "ipcidr6", "srcipcidr", "srcipcidr6", "ipasn", "ipsuffix", "srcipsuffix", "srcgeoip", "srcipasn" -> EvidenceRule.IP
    "processname", "processpath", "processnameregex", "processpathregex", "uid" -> EvidenceRule.PROCESS
    "srcport", "dstport", "inport" -> EvidenceRule.PORT
    "inname", "intype", "inuser", "network" -> EvidenceRule.NETWORK
    "ruleset" -> EvidenceRule.RULE_SET
    "and", "or", "not", "subrules" -> EvidenceRule.LOGIC
    "match", "final" -> EvidenceRule.MATCH
    else -> EvidenceRule.UNKNOWN
}

internal data class TrafficCount(val up: Long = 0, val down: Long = 0, val appearances: Long = 0) {
    operator fun plus(other: TrafficCount) = TrafficCount(addTrafficCount(up, other.up), addTrafficCount(down, other.down), addTrafficCount(appearances, other.appearances))
}

// All callers supply validated non-negative counters.
private fun addTrafficCount(a: Long, b: Long) = if (Long.MAX_VALUE - a < b) Long.MAX_VALUE else a + b

internal data class TrafficKey(val axis: EvidenceAxis, val name: String) {
    fun valid() = when (axis) {
        EvidenceAxis.ROUTE -> EvidenceRoute.entries.any { it.name == name }
        EvidenceAxis.RULE -> EvidenceRule.entries.any { it.name == name }
    }
}

internal data class ObservedCounter(
    val id: String, val lifetime: String, val route: EvidenceRoute, val rule: EvidenceRule, val up: Long, val down: Long,
)

/** In-memory comparison for a single resumed connection screen. Absolute counters are not exported. */
internal class TrafficCounter {
    private var previous = emptyMap<String, ObservedCounter>()
    private val routeKeys = EvidenceRoute.entries.map { TrafficKey(EvidenceAxis.ROUTE, it.name) }
    private val ruleKeys = EvidenceRule.entries.map { TrafficKey(EvidenceAxis.RULE, it.name) }
    private var timestamp: Long? = null

    fun reset() {
        previous = emptyMap()
        timestamp = null
    }

    fun sample(rows: Iterable<ObservedCounter>, elapsed: Long): Map<TrafficKey, TrafficCount> {
        val before = previous
        val gap = timestamp?.let { elapsed - it }
        previous = buildMap {
            for (row in rows) if (row.id.isNotBlank() && row.lifetime.isNotBlank() && row.up >= 0 && row.down >= 0) put(row.id, row)
        }
        timestamp = elapsed
        if (gap == null || gap !in 1..6_000) return emptyMap()
        // Up to 500 observed connections collapse into only twelve public categories. Do
        // not allocate a new immutable count for each row and each axis on every poll.
        var sums: LongArray? = null
        val ruleOffset = routeKeys.size
        for (current in previous.values) {
            val old = before[current.id]
            val up: Long
            val down: Long
            if (old == null) {
                up = 0
                down = 0
            } else {
                if (old.lifetime != current.lifetime || old.rule != current.rule || old.route != current.route ||
                    current.up < old.up || current.down < old.down) continue
                up = current.up - old.up
                down = current.down - old.down
                if (up == 0L && down == 0L) continue
            }
            val counts = sums ?: LongArray((routeKeys.size + ruleKeys.size) * 3).also { sums = it }
            collect(counts, current.route.ordinal, up, down, old == null)
            collect(counts, ruleOffset + current.rule.ordinal, up, down, old == null)
        }
        val counts = sums ?: return emptyMap()
        return buildMap {
            for (slot in 0 until ruleOffset + ruleKeys.size) {
                val i = slot * 3
                if (counts[i] != 0L || counts[i + 1] != 0L || counts[i + 2] != 0L) {
                    val key = if (slot < ruleOffset) routeKeys[slot] else ruleKeys[slot - ruleOffset]
                    put(key, TrafficCount(counts[i], counts[i + 1], counts[i + 2]))
                }
            }
        }
    }

    private fun collect(sums: LongArray, slot: Int, up: Long, down: Long, appeared: Boolean) {
        val i = slot * 3
        sums[i] = addTrafficCount(sums[i], up)
        sums[i + 1] = addTrafficCount(sums[i + 1], down)
        if (appeared) sums[i + 2]++
    }
}

internal data class TrafficDay(val epochDay: Long, val key: TrafficKey, val count: TrafficCount)
internal data class TrafficConsent(val token: UUID, val keepDays: Int)
internal data class TrafficHistory(val consent: TrafficConsent?, val days: List<TrafficDay> = emptyList()) {
    fun totals(): Map<Long, TrafficCount> = buildMap {
        for ((day, key, count) in days) if (key.axis == EvidenceAxis.ROUTE) {
            put(day, get(day)?.plus(count) ?: count)
        }
    }
}

internal object TrafficHistoryCodec {
    const val BYTE_CAP = 32 * 1024
    val periods = listOf(1, 7, 30)
    fun retain(history: TrafficHistory, today: Long): TrafficHistory {
        val consent = history.consent ?: return TrafficHistory(null)
        if (consent.keepDays !in periods) return TrafficHistory(null)
        return history.copy(days = history.days.asSequence().filter {
            it.epochDay in (today - consent.keepDays + 1)..today && it.key.valid() &&
                it.count.up >= 0 && it.count.down >= 0 && it.count.appearances >= 0
        }.distinctBy { it.epochDay to it.key }.sortedByDescending { it.epochDay }.toList())
    }

    fun encode(history: TrafficHistory): String? {
        val consent = history.consent ?: return null
        return buildString {
            append(consent.token).append('|').append(consent.keepDays).appendLine()
            for ((epoch, key, count) in history.days) {
                append(epoch).append('|').append(key.axis).append('|').append(key.name).append('|')
                append(count.up).append('|').append(count.down).append('|').append(count.appearances).appendLine()
            }
        }
    }

    fun decode(text: String): TrafficHistory {
        if (text.length > BYTE_CAP) return TrafficHistory(null)
        val rows = text.lineSequence().iterator()
        if (!rows.hasNext()) return TrafficHistory(null)
        val header = rows.next().split('|')
        if (header.size != 2) return TrafficHistory(null)
        val uuid = runCatching { UUID.fromString(header[0]) }.getOrNull()?.takeIf { it.toString() == header[0] }
            ?: return TrafficHistory(null)
        val keep = header[1].toIntOrNull()?.takeIf { it in periods } ?: return TrafficHistory(null)
        return TrafficHistory(TrafficConsent(uuid, keep), rows.asSequence().mapNotNull { row ->
            val f = row.split('|', limit = 7)
            if (f.size != 6) return@mapNotNull null
            val epoch = f[0].toLongOrNull() ?: return@mapNotNull null
            val axis = EvidenceAxis.entries.firstOrNull { it.name == f[1] } ?: return@mapNotNull null
            val up = f[3].toLongOrNull() ?: return@mapNotNull null
            val down = f[4].toLongOrNull() ?: return@mapNotNull null
            val count = f[5].toLongOrNull() ?: return@mapNotNull null
            TrafficDay(epoch, TrafficKey(axis, f[2]), TrafficCount(up, down, count))
        }.toList())
    }

    fun share(history: TrafficHistory): String = shareTotals(history.totals())

    fun shareTotals(totals: Map<Long, TrafficCount>): String = buildString {
        appendLine("Weave foreground sample totals")
        for ((day, total) in totals) {
            appendLine("${LocalDate.ofEpochDay(day)} up=${total.up} down=${total.down} observed_rows=${total.appearances}")
        }
    }
}

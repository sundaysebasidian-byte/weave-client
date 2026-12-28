package io.weave.client.core.diagnostics

import java.util.Locale

/**
 * A structural allowlist: only counts, fixed codes and rounded times are written. Host names,
 * addresses, apps, rule contents, node and subscription names have no path into this text.
 */
internal object NetworkReport {
    private val SAFE = Regex("[A-Za-z0-9.+-]{1,48}")
    private val TRANSPORTS = setOf("udp", "tcp", "dot", "doh", "doh3", "doq", "system", "dhcp", "rcode")

    fun build(
        version: String, coreCommit: String, api: Int, connected: Boolean,
        record: NetworkRecord, usage: RuleUsage?, diagnosis: ConnectionDiagnosis?,
    ): String = buildString {
        appendLine("Weave Android · network report v1")
        appendLine("app=${safe(version)}; core=${safe(coreCommit.take(12))}; api=$api; connected=$connected")
        appendLine("recording=${record.enabled}")
        val requests = record.requests
        appendLine("requests=${requests.size}; " + countsBy(requests, requestCodes) { it.outcome.ordinal } +
            "; unanswered=${requests.count { it.unanswered }}")
        reasons("request_failures", requests) { it.reason }
        appendLine("connect_ms " + spread(requests.filter { it.outcome == RecordedRequest.Outcome.CLOSED && it.dialMs > 0 }.map { it.dialMs }))
        val queries = record.queries
        appendLine("dns=${queries.size}; " + countsBy(queries, sourceCodes) { it.source.ordinal } + "; " + countsBy(queries, queryCodes) { it.outcome.ordinal })
        reasons("dns_failures", queries) { it.reason }
        queries.filter { it.source == RecordedQuery.Source.UPSTREAM }
            .groupBy { row -> row.transport.lowercase(Locale.ROOT).takeIf { it in TRANSPORTS } ?: "other" }
            .toSortedMap().forEach { (transport, rows) ->
                appendLine("dns_$transport count=${rows.size} " +
                    spread(rows.filter { it.outcome != RecordedQuery.Outcome.FAILED }.map { it.elapsedMs }))
            }
        if (usage != null) appendLine("rules=${usage.total}; used=${usage.usedTotal}; never_used=${(usage.total - usage.usedTotal).coerceAtLeast(0)}")
        if (diagnosis != null) {
            appendLine("diagnosis=${code(diagnosis.verdict)}; exit=${code(diagnosis.exit)}; local=${diagnosis.localValidated}; verified=${diagnosis.verified}")
            appendLine("steps dns=${step(diagnosis.dns)}; node=${step(diagnosis.node)}; target=${step(diagnosis.target)}")
        }
        append("No host names, addresses, apps, rule contents, node or subscription names.")
    }

    private fun safe(value: String) = value.takeIf(SAFE::matches) ?: "unknown"
    private fun code(value: Enum<*>) = value.name.lowercase(Locale.ROOT)

    private data class CountCode(val ordinal: Int, val code: String)
    private val requestCodes = RecordedRequest.Outcome.entries.map { CountCode(it.ordinal, code(it)) }.sortedBy { it.code }
    private val sourceCodes = RecordedQuery.Source.entries.map { CountCode(it.ordinal, code(it)) }.sortedBy { it.code }
    private val queryCodes = RecordedQuery.Outcome.entries.map { CountCode(it.ordinal, code(it)) }.sortedBy { it.code }
    private val reasonCodes = FailureReason.entries.map { CountCode(it.ordinal, it.code) }.sortedBy { it.code }

    private inline fun <T> countsBy(rows: List<T>, codes: List<CountCode>, ordinal: (T) -> Int): String {
        if (rows.isEmpty()) return "none"
        val counts = IntArray(codes.size)
        for (row in rows) counts[ordinal(row)]++
        return appendCounts(codes, counts)
    }

    private fun appendCounts(codes: List<CountCode>, counts: IntArray): String = buildString {
        for (entry in codes) {
            val count = counts[entry.ordinal]
            if (count == 0) continue
            if (isNotEmpty()) append("; ")
            append(entry.code).append('=').append(count)
        }
    }

    private inline fun <T> StringBuilder.reasons(label: String, rows: List<T>, reason: (T) -> FailureReason?) {
        var counts: IntArray? = null
        for (row in rows) {
            val value = reason(row) ?: continue
            val current = counts ?: IntArray(reasonCodes.size).also { counts = it }
            current[value.ordinal]++
        }
        counts?.let { appendLine("$label " + appendCounts(reasonCodes, it)) }
    }

    private fun spread(values: List<Long>): String {
        if (values.isEmpty()) return "p50=unknown p95=unknown"
        val sorted = values.sorted()
        fun at(percent: Int) = sorted[((sorted.size * percent + 99) / 100 - 1).coerceIn(0, sorted.lastIndex)]
        return "p50=${at(50)} p95=${at(95)}"
    }

    private fun step(step: DiagnosisStep) = when (step.state) {
        DiagnosisStep.State.OK -> "ok/${step.elapsedMs}ms"
        DiagnosisStep.State.FAILED -> "failed/${step.reason?.code ?: "other"}"
        DiagnosisStep.State.SKIPPED -> "skipped"
    }
}

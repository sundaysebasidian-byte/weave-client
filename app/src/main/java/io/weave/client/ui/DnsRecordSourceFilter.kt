package io.weave.client.ui
import io.weave.client.core.diagnostics.RecordedQuery

/** Scope the visible recording only; no DNS lookup and no change to a captured record. */
internal enum class DnsRecordSourceFilter {
    ALL, UPSTREAM, LOCAL, UNKNOWN;
    fun accepts(source: RecordedQuery.Source): Boolean = when (this) {
        ALL -> true
        UPSTREAM -> source == RecordedQuery.Source.UPSTREAM
        LOCAL -> source == RecordedQuery.Source.CACHE || source == RecordedQuery.Source.FAKE_IP ||
            source == RecordedQuery.Source.HOSTS
        UNKNOWN -> source == RecordedQuery.Source.UNKNOWN
    }
}

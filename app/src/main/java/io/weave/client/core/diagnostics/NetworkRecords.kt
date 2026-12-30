package io.weave.client.core.diagnostics

import androidx.compose.runtime.Immutable
import org.json.JSONArray
import org.json.JSONObject

/** Rows live in the core's memory only, and only while the user is recording. */
@Immutable
internal data class RecordedRequest(
    val seq: Long,
    val at: Long,
    val durationMs: Long,
    val dialMs: Long,
    val network: String,
    val host: String,
    val port: Int,
    val uid: Int,
    val process: String,
    val rule: String,
    val chain: List<String>,
    val upload: Long,
    val download: Long,
    val outcome: Outcome,
    val reason: FailureReason?,
) {
    enum class Outcome { CLOSED, FAILED, REJECTED }

    val destination: String get() = if (port > 0) ConnectionEndpoint.withPort(host, port.toString()) else host

    /** The connection opened, but the far end never sent a byte back. */
    val unanswered: Boolean get() = outcome == Outcome.CLOSED && network == "tcp" && upload > 0L && download == 0L
}

@Immutable
internal data class RecordedQuery(
    val seq: Long,
    val at: Long,
    val elapsedMs: Long,
    val name: String,
    val type: String,
    val source: Source,
    val server: String,
    val transport: String,
    val answers: List<String>,
    val outcome: Outcome,
    val reason: FailureReason?,
) {
    enum class Source { UPSTREAM, CACHE, FAKE_IP, HOSTS, UNKNOWN }
    enum class Outcome { ANSWERED, EMPTY, FAILED }
}

/** The core sends a code instead of error text, which could name a server. */
internal enum class FailureReason(val code: String) {
    TIMEOUT("timeout"), REFUSED("refused"), DNS("dns"), UNREACHABLE("unreachable"),
    RESET("reset"), CERTIFICATE("certificate"), TLS("tls"),
    NXDOMAIN("nxdomain"), SERVFAIL("servfail"),
    STATUS("status"), LINE("line"), REJECTED("rejected"), CONTROL("control"), UNSUPPORTED("unsupported"), OTHER("other");

    companion object {
        fun of(code: String): FailureReason? = if (code.isEmpty()) null else entries.find { it.code == code } ?: OTHER
    }
}

@Immutable
internal data class NetworkRecord(
    val enabled: Boolean = false,
    val requests: List<RecordedRequest> = emptyList(),
    val queries: List<RecordedQuery> = emptyList(),
) {
    /**
     * Android's resolver sends lookups on behalf of apps, so a query does not say who asked.
     * The apps that later connected to the same name are the closest thing that can be observed.
     */
    val uidsByHost: Map<String, List<Int>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        // Most host names have one observed app. Only promote to a set when a
        // second distinct owner is actually seen; preserve host and UID insertion order.
        val byHost = LinkedHashMap<String, Any>()
        for (row in requests) {
            if (row.uid > 0 && row.host.isNotBlank()) {
                val host = row.host.lowercase()
                @Suppress("UNCHECKED_CAST")
                when (val owners = byHost[host]) {
                    null -> byHost[host] = row.uid
                    is Int -> if (owners != row.uid) {
                        byHost[host] = LinkedHashSet<Int>().apply { add(owners); add(row.uid) }
                    }
                    else -> (owners as LinkedHashSet<Int>).add(row.uid)
                }
            }
        }
        byHost.mapValues { (_, owners) ->
            @Suppress("UNCHECKED_CAST")
            if (owners is Int) listOf(owners) else (owners as LinkedHashSet<Int>).toList()
        }
    }

    companion object {
        private const val LIMIT = 500

        fun parse(json: JSONObject) = NetworkRecord(
            enabled = json.optBoolean("enabled"),
            requests = json.optJSONArray("requests").rows(LIMIT) { row ->
                RecordedRequest(
                    seq = row.optLong("seq"),
                    at = row.optLong("at"),
                    durationMs = row.optLong("durationMs").coerceAtLeast(0),
                    dialMs = row.optLong("dialMs").coerceAtLeast(0),
                    network = row.text("network").lowercase().take(8),
                    host = row.text("host").take(255),
                    port = row.optInt("port").takeIf { it in 1..65535 } ?: 0,
                    uid = row.optInt("uid", 0),
                    process = row.text("process").take(120),
                    rule = connectionRuleLabel(row.text("rule"), row.text("payload")),
                    chain = row.optJSONArray("chains").summary(),
                    upload = row.optLong("upload").coerceAtLeast(0),
                    download = row.optLong("download").coerceAtLeast(0),
                    outcome = when (row.text("outcome")) {
                        "closed" -> RecordedRequest.Outcome.CLOSED
                        "rejected" -> RecordedRequest.Outcome.REJECTED
                        else -> RecordedRequest.Outcome.FAILED
                    },
                    reason = FailureReason.of(row.text("reason")),
                )
            }.distinctBy { it.seq },
            queries = json.optJSONArray("queries").rows(LIMIT) { row ->
                RecordedQuery(
                    seq = row.optLong("seq"),
                    at = row.optLong("at"),
                    elapsedMs = row.optLong("elapsedMs").coerceAtLeast(0),
                    name = row.text("name").take(255),
                    type = row.text("type").take(12),
                    source = when (row.text("source")) {
                        "upstream" -> RecordedQuery.Source.UPSTREAM
                        "cache" -> RecordedQuery.Source.CACHE
                        "fakeip" -> RecordedQuery.Source.FAKE_IP
                        "hosts" -> RecordedQuery.Source.HOSTS
                        // An absent or unrecognized producer code is not remote DNS evidence.
                        else -> RecordedQuery.Source.UNKNOWN
                    },
                    server = row.text("server").take(240),
                    transport = row.text("transport").take(12),
                    answers = row.optJSONArray("answers").summary(),
                    outcome = when (row.text("outcome")) {
                        "answered" -> RecordedQuery.Outcome.ANSWERED
                        "empty" -> RecordedQuery.Outcome.EMPTY
                        else -> RecordedQuery.Outcome.FAILED
                    },
                    reason = FailureReason.of(row.text("reason")),
                )
            }.distinctBy { it.seq },
        )
    }
}

@Immutable
internal data class RuleUse(
    val index: Int, val label: String, val exit: String, val hits: Long, val hitAt: Long, val checked: Boolean,
)

@Immutable
internal data class RuleUsage(val total: Int, val usedTotal: Int, val used: List<RuleUse>, val unused: List<RuleUse>) {
    companion object {
        private const val LIMIT = 400

        fun parse(json: JSONObject): RuleUsage {
            fun list(key: String) = json.optJSONArray(key).rows(LIMIT) { row ->
                RuleUse(
                    index = row.optInt("index"),
                    label = connectionRuleLabel(row.text("type"), row.text("payload")),
                    exit = row.text("proxy").take(160),
                    hits = row.optLong("hits").coerceAtLeast(0),
                    hitAt = row.optLong("hitAt").coerceAtLeast(0),
                    checked = row.optBoolean("checked"),
                )
            }.distinctBy { it.index }
            return RuleUsage(
                json.optInt("total").coerceAtLeast(0), json.optInt("usedTotal").coerceAtLeast(0), list("used"), list("unused"),
            )
        }
    }
}

internal inline fun <T> JSONArray?.rows(limit: Int, read: (JSONObject) -> T): List<T> {
    if (this == null) return emptyList()
    val out = ArrayList<T>(minOf(length(), limit))
    for (index in 0 until minOf(length(), limit)) optJSONObject(index)?.let { out.add(read(it)) }
    return out
}

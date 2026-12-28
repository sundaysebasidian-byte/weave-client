package io.weave.client.core.diagnostics

data class PriorConnection(
    val id: String,
    val uid: Int,
    val process: String,
    val network: String,
    /** Hostname or IP:port; shown only on screen, never persisted or exported. */
    val destination: String,
    val rule: String,
    val chain: List<String>,
    val uploadBytes: Long,
    val downloadBytes: Long,
    val startedAt: String,
    val hasMeasuredCounters: Boolean = false,
    val observedTerminal: String? = null,
    val observedRule: String = "",
    val bytesPerSecond: Long? = null,
) {
    internal val startedAtInstant = ConnectionStartTime.parse(startedAt)
}

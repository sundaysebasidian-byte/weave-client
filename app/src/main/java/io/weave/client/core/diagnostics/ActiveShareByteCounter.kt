package io.weave.client.core.diagnostics

/** A lower bound until every active row supplies a nonnegative byte count. */
internal class ActiveShareByteCounter {
    var bytes = 0L
        private set
    var complete = true
        private set

    fun include(raw: Any?) {
        val value = when (raw) {
            is Int -> raw.toLong()
            is Long -> raw
            else -> null
        }
        when {
            value == null || value < 0 -> complete = false
            value > Long.MAX_VALUE - bytes -> { bytes = Long.MAX_VALUE; complete = false }
            else -> bytes += value
        }
    }
}

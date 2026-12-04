package io.weave.client.ui

/** The meter is comparative, not a threshold or score. Missing/failed samples have no bar. */
internal fun observedLatencyFraction(millis: Int?, successful: Int, scaleMillis: Int?): Float? {
    if (millis == null || millis < 0 || successful <= 0 || scaleMillis == null || scaleMillis < millis) return null
    return if (scaleMillis == 0) 0f else millis.toFloat() / scaleMillis
}

/** Use the recorded monotonic durations, not rounded display milliseconds. */
internal fun observedHeadersShare(nanos: Long, headersNanos: Long): Float? {
    if (nanos <= 0 || headersNanos !in 0..nanos) return null
    return (headersNanos.toDouble() / nanos.toDouble()).toFloat()
}

internal enum class BrowserEvidence {
    RUNNING, UNKNOWN, NOT_TESTED, OBSERVED,
}

internal fun browserEvidence(
    running: Boolean,
    failed: Boolean,
    supported: Boolean?,
    count: Int,
): BrowserEvidence = when {
    running -> BrowserEvidence.RUNNING
    failed -> BrowserEvidence.UNKNOWN
    supported == null -> BrowserEvidence.NOT_TESTED
    !supported || count <= 0 -> BrowserEvidence.UNKNOWN
    else -> BrowserEvidence.OBSERVED
}

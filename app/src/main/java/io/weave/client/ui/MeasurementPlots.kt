package io.weave.client.ui

import androidx.compose.ui.text.style.TextDirection
import io.weave.client.core.quality.ProbeHistory
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.hypot

/** Clockwise from twelve o'clock, with the same order as the five labels. */
internal fun evidenceAt(dx: Float, dy: Float, radius: Float, tolerance: Float, rtl: Boolean): Int? {
    val distance = hypot(dx, dy)
    if (!distance.isFinite() || radius <= 0 || distance == 0f || kotlin.math.abs(distance - radius) > tolerance) return null
    val angle = Math.toDegrees(atan2((if (rtl) -dx else dx).toDouble(), -dy.toDouble()))
    return (((angle + 360) % 360) * PRIVACY_EVIDENCE_AREAS / 360).toInt()
}

internal fun preferredEvidence(tones: List<EvidenceTone>): Int? =
    tones.indices.filter { tones[it] != EvidenceTone.QUIET }.minByOrNull {
        when (tones[it]) {
            EvidenceTone.EXPOSURE -> 0
            EvidenceTone.ATTENTION -> 1
            EvidenceTone.FAILED -> 2
            EvidenceTone.UNKNOWN -> 3
            EvidenceTone.RUNNING -> 4
            EvidenceTone.OBSERVED -> 5
            EvidenceTone.QUIET -> 6
        }
    }

internal data class ProbeDay(val x: Float, val median: Int?, val rate: Double?)

internal fun probeDays(rows: List<ProbeHistory.Daily>, today: Long, rtl: Boolean): List<ProbeDay> {
    val dated = rows.filter { it.attempts > 0 && it.day <= today && today - it.day in 0L..29L }.associateBy { today - it.day }
    if (dated.isEmpty()) return emptyList()
    val span = if (dated.keys.any { it >= 7 }) 30 else 7
    return List(span) { i ->
        val row = dated[(span - 1L) - i]
        val rate = row?.let { it.successes.coerceIn(0, it.attempts).toDouble() / it.attempts }
        ProbeDay(dayCenter(i, span, rtl), row?.median?.takeIf { it >= 0 && row.successes > 0 }, rate)
    }
}

internal fun meterFraction(value: Double?, peak: Double): Float? {
    if (value == null || !value.isFinite() || value < 0 || !peak.isFinite() || peak <= 0) return null
    return (value / peak).coerceIn(0.0, 1.0).toFloat()
}

internal data class Validity(val fraction: Float, val days: Long, val tone: WeaveStatusTone)

internal fun validity(start: Long, end: Long, now: Long): Validity? {
    if (end <= start) return null
    // Unsigned differences also cover a date range spanning both Long extrema.
    val remaining = end.toULong() - now.coerceIn(start, end).toULong()
    val days = (remaining / 86_400_000uL).toLong()
    val tone = when {
        now !in start..end -> WeaveStatusTone.CRITICAL
        days < 14 -> WeaveStatusTone.CAUTION
        else -> WeaveStatusTone.POSITIVE
    }
    return Validity((remaining.toDouble() / (end.toULong() - start.toULong()).toDouble()).toFloat(), days, tone)
}

internal data class LimitMeter(val fraction: Float, val tone: WeaveStatusTone)

internal fun limitMeter(used: Long?, limit: Long): LimitMeter? {
    if (used == null || used < 0 || limit <= 0) return null
    val tone = when {
        used >= limit -> WeaveStatusTone.CRITICAL
        used >= limit - limit / 5 -> WeaveStatusTone.CAUTION
        else -> WeaveStatusTone.POSITIVE
    }
    return LimitMeter((used.toDouble() / limit).coerceAtMost(1.0).toFloat(), tone)
}

internal fun compactReading(number: Double, decimals: Int): String {
    if (!number.isFinite() || number < 0) return "—"
    if (number >= 1e8) return String.format(Locale.ROOT, "%.2e", number)
    val text = String.format(Locale.ROOT, "%.${decimals}f", number)
    return if (decimals == 0) text else text.trimEnd('0').trimEnd('.')
}

/** Keep the amount and its unit in reading order, without changing localized status text. */
internal fun readingDirection(value: String): TextDirection =
    if (value.firstOrNull()?.isDigit() == true && value.all { it.code < 128 }) TextDirection.Ltr
    else TextDirection.Content

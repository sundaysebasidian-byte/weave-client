package io.weave.client.core.dns

internal data class DnsProbeQuality(val attempts: Int, val answered: Int, val medianMs: Int?, val jitterMs: Int?) {
    companion object {
        fun from(samples: List<Int?>): DnsProbeQuality {
            val values = IntArray(samples.size)
            var count = 0
            var delta = 0L
            for (sample in samples) {
                if (sample == null || sample <= 0) continue
                if (count > 0) delta += kotlin.math.abs(sample.toLong() - values[count - 1])
                values[count++] = sample
            }
            // Jitter uses encounter order, so sort only after accumulating differences.
            values.sort(0, count)
            val median = when {
                count == 0 -> null
                count % 2 == 1 -> values[count / 2]
                else -> ((values[count / 2 - 1].toLong() + values[count / 2]) / 2).toInt()
            }
            val jitter = if (count < 2) null else (delta / (count - 1)).toInt()
            return DnsProbeQuality(samples.size, count, median, jitter)
        }
    }
}

internal val dnsQualityOrder = compareByDescending<DnsProbeQuality> { it.answered }
    .thenBy { it.medianMs ?: Int.MAX_VALUE }
    .thenBy { it.jitterMs ?: Int.MAX_VALUE }

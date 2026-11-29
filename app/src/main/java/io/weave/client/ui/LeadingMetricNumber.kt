package io.weave.client.ui

/** Numeric direction for the rolling display, with the same prefix grammar as the text path. */
internal fun leadingMetricNumber(text: String): Double? {
    var digits = 0
    var magnitude = 0L
    var divisor = 1L
    var hasDecimal = false
    for (char in text) {
        when (char) {
            ',' -> Unit // Preserve the original grouping-separator handling.
            '.' -> {
                if (hasDecimal) return null
                hasDecimal = true
            }
            in '0'..'9' -> {
                // At 15 digits both operands fit exactly in a double. Use the original parser
                // for wider and unusual values so decimal rounding never changes the animation.
                if (++digits > 15) return text.takeWhile { it.isDigit() || it == '.' || it == ',' }
                    .replace(",", "").toDoubleOrNull()
                magnitude = magnitude * 10 + (char - '0')
                if (hasDecimal) divisor *= 10
            }
            else -> {
                // A non-ASCII digit belongs to the old prefix, but Double parsing rejects it.
                if (char.isDigit()) return null
                break
            }
        }
    }
    return if (digits == 0) null else magnitude.toDouble() / divisor.toDouble()
}

/** Save the number already parsed for the last animation; plain layouts have no direction. */
internal class RollingReadingDirection(private val parse: (String) -> Double? = ::leadingMetricNumber) {
    private var previousText: String? = null
    private var previousNumber: Double? = null
    private var parsed = false

    fun update(text: String, rolling: Boolean): Boolean {
        val beforeText = previousText
        previousText = text
        if (!rolling) {
            parsed = false
            previousNumber = null
            return true
        }
        val after = parse(text)
        val before = if (beforeText == text) after else if (parsed) previousNumber else beforeText?.let(parse)
        previousNumber = after
        parsed = true
        return before == null || after == null || after >= before
    }
}

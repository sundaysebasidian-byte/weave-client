package io.weave.client.subscription

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class NodeMultiplierMarkerRegressionTest {
    // Exact former matcher, independent of the fast negative marker gate.
    private val formerPattern = java.util.regex.Pattern.compile(
        """(?<![A-Za-z0-9.])(?:([0-9]{1,5}(?:\.[0-9]{1,4})?)\s*[xX×倍]|[xX×]\s*([0-9]{1,5}(?:\.[0-9]{1,4})?))(?![A-Za-z0-9.])""",
    )

    private fun former(name: String): Double? {
        var value: Double? = null
        val match = formerPattern.matcher(name)
        while (match.find()) {
            val next = (match.group(1) ?: match.group(2))?.toDoubleOrNull() ?: return null
            if (next <= 0 || value != null && value != next) return null
            value = next
        }
        return value
    }

    @Test fun ordinaryAndAmbiguousLabelsRetainExactFormerResult() {
        val words = listOf("🇯🇵 東京 JP", "Singapore premium", "德国 法兰克福", "Oslo 3.14159",
            "1x Tokyo", "HK × 2.5000", "0x", "Tokyo 2 倍", "a2x", "Texas proxy x",
            "港 1.5倍 路由", "x4 and 2x", "x0.1", "100000x", "X 2 node", "😀 3×", "1.025x",
            "", "1.2345", "9", "０", "١", "\uD800", "\uDFFF", "\n", "\r", "\t", "\u000b", "\u0085",
            "\u2028", "a", ".", "x", "X", "×", "倍", "Ｘ", "K", "_", ":", "-", " ")
        for (word in words) assertEquals(former(word), nodeMultiplier(word))
        val random = Random(19992)
        repeat(10_000) {
            val text = buildString { repeat(random.nextInt(12)) { append(words[random.nextInt(words.size)]) } }
            assertEquals(former(text), nodeMultiplier(text))
        }
    }
}

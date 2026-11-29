package io.weave.client.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class LeadingMetricNumberTest {
    @Test fun consecutiveValuesParseOnlyOnceAndPlainLayoutsDoNotNeedADirection() {
        val seen = mutableListOf<String>()
        val owner = RollingReadingDirection { seen += it; leadingMetricNumber(it) }
        assertEquals(true, owner.update("12 MB", true))
        assertEquals(false, owner.update("6 MB", true))
        assertEquals(true, owner.update("25 MB", true))
        assertEquals(true, owner.update("90 MB", false))
        assertEquals(true, owner.update("18 MB", false))
        assertEquals(false, owner.update("15 MB", true))
        assertEquals(true, owner.update("—", true))
        assertEquals(true, owner.update("20 MB", true))
        assertEquals(listOf("12 MB", "6 MB", "25 MB", "15 MB", "18 MB", "—", "20 MB"), seen)
    }

    @Test fun observedNumberKeepsTheOriginalPrefixAndDoubleRounding() {
        val fixtures = listOf("8192 PB/s", "1024 KB/s", "1,024.5 MB/s", "3.", ".25 MB", "1..0", ".", "-7",
            " 23", "1e3", "99,2", "٠١٢ ms", "1٢ ms", "12.0١", "125\u00A0ms", "1.2345678901234", "9".repeat(400))
        val random = Random(1163)
        val alphabet = "0123456789.,"
        val input = fixtures + List(5000) {
            buildString { repeat(random.nextInt(40)) { append(alphabet[random.nextInt(alphabet.length)]) }; append(" KB") }
        }
        for (label in input) {
            val expected = label.takeWhile { it.isDigit() || it == '.' || it == ',' }.replace(",", "").toDoubleOrNull()
            assertEquals(label, expected?.toRawBits(), leadingMetricNumber(label)?.toRawBits())
        }
    }
}

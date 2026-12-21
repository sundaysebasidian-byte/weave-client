package io.weave.client.ui

import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Test

class TrafficCalendarProjectionTest {
    @Test
    fun indexMatchesLatestRecordedDayAcrossMonthsAndReadsInputOnce() {
        fun day(date: String) = LocalDate.parse(date).toEpochDay()
        val dates = listOf("2025-01-02", "2024-12-31", "2024-12-09", "2025-01-01", "2025-01-02").map(::day)
        var reads = 0
        val counted = Iterable { dates.asSequence().onEach { reads++ }.iterator() }
        val index = latestTrafficDayByMonth(counted)
        repeat(10) {
            assertEquals(day("2024-12-31"), index.getValue(YearMonth.of(2024, 12)))
            assertEquals(day("2025-01-02"), index.getValue(YearMonth.of(2025, 1)))
        }
        assertEquals(dates.size, reads)
        assertEquals(emptyMap<YearMonth, Long>(), latestTrafficDayByMonth(emptyList()))
    }
}

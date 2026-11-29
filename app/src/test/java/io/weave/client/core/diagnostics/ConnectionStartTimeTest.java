package io.weave.client.core.diagnostics;

import org.junit.Test;
import static org.junit.Assert.*;

public class ConnectionStartTimeTest {
    @Test public void sortsNewerFractionalSecondsFirst() {
        String exact = "2026-11-21T12:00:00Z";
        String fraction = "2026-11-21T12:00:00.000000001Z";
        assertTrue(ConnectionStartTime.parse(fraction).isAfter(ConnectionStartTime.parse(exact)));
        assertTrue(ConnectionStartTime.parse("2026-11-21T12:00:00.01Z")
            .isAfter(ConnectionStartTime.parse("2026-11-21T12:00:00.009Z")));
    }

    @Test public void fastUtcDatesMatchProlepticGregorianCalendarAndRejectInvalidDays() {
        int[] fixtureYears = {0, 1, 4, 100, 400, 999, 1582, 1900, 1969, 1970, 1999, 2000, 2100, 2400, 9999};
        for (int year : fixtureYears) for (int month = 1; month <= 12; month++) for (int day = 0; day <= 32; day++) {
            String stamp = String.format(java.util.Locale.ROOT, "%04d-%02d-%02dT10:11:12.000042Z", year, month, day);
            java.time.Instant expected;
            try {
                expected = java.time.LocalDate.of(year, month, day).atTime(10, 11, 12, 42_000)
                    .toInstant(java.time.ZoneOffset.UTC);
            } catch (java.time.DateTimeException missingDay) {
                expected = null;
            }
            assertEquals(stamp, expected, ConnectionStartTime.parse(stamp));
        }
        assertNull(ConnectionStartTime.parse("2000-00-31T00:00:00Z"));
        assertNull(ConnectionStartTime.parse("2000-13-01T00:00:00Z"));
    }

    @Test public void respectsOffsetsAndHandlesUnknownStarts() {
        assertEquals(ConnectionStartTime.parse("2026-11-21T04:00:00-08:00"),
            ConnectionStartTime.parse("2026-11-21T12:00:00Z"));
        assertNull(ConnectionStartTime.parse(""));
        assertNull(ConnectionStartTime.parse("unknown"));
    }
}

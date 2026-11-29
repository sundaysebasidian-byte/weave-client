package io.weave.client.core.diagnostics;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;

final class ConnectionStartTime {
    private static final int[] MONTH_START = {0, 31, 59, 90, 120, 151, 181, 212, 243, 273, 304, 334, 365};
    // Days in Gregorian years 0 through 1969 (including the leap day in year 0).
    private static final int EPOCH_ORIGIN = 719_528;

    private ConnectionStartTime() {}

    static Instant parse(String timestamp) {
        int length = timestamp.length();
        if (length == 0) return null;
        // Go RFC3339Nano UTC timestamps have a narrow, ASCII shape. Keep all
        // other forms on the existing ISO offset parser.
        if (length >= 20 && length <= 30 && timestamp.charAt(length - 1) == 'Z'
                && timestamp.charAt(4) == '-' && timestamp.charAt(7) == '-'
                && timestamp.charAt(10) == 'T' && timestamp.charAt(13) == ':'
                && timestamp.charAt(16) == ':' && (length == 20 || (length > 21 && timestamp.charAt(19) == '.'))) {
            int year = digits(timestamp, 0, 4);
            int month = digits(timestamp, 5, 2);
            int day = digits(timestamp, 8, 2);
            int hour = digits(timestamp, 11, 2);
            int minute = digits(timestamp, 14, 2);
            int second = digits(timestamp, 17, 2);
            int fraction = length == 20 ? 0 : digits(timestamp, 20, length - 21);
            if ((year | month | day | hour | minute | second | fraction) < 0
                    || hour > 23 || minute > 59 || second > 59) return null;
            for (int places = length == 20 ? 9 : length - 21; places < 9; places++) fraction *= 10;
            if (month < 1 || month > 12 || day < 1) return null;
            boolean leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0);
            int daysInMonth = MONTH_START[month] - MONTH_START[month - 1] + (month == 2 && leap ? 1 : 0);
            if (day > daysInMonth) return null;
            long epoch = epochDay(year, month, day, leap) * 86_400L;
            return Instant.ofEpochSecond(epoch + hour * 3600L + minute * 60L + second, fraction);
        }
        try {
            return OffsetDateTime.parse(timestamp).toInstant();
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    private static int epochDay(int year, int month, int day, boolean leap) {
        // For 0..9999, count multiples of 4, 100 and 400 strictly before this year.
        int leaps = (year + 3) / 4 - (year + 99) / 100 + (year + 399) / 400;
        return year * 365 + leaps + MONTH_START[month - 1] + (month > 2 && leap ? 1 : 0) + day - 1 - EPOCH_ORIGIN;
    }

    private static int digits(String text, int start, int count) {
        int value = 0;
        for (int i = start; i < start + count; i++) {
            int digit = text.charAt(i) - '0';
            if (digit < 0 || digit > 9) return -1;
            value = value * 10 + digit;
        }
        return value;
    }

}

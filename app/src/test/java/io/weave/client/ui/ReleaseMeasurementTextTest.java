package io.weave.client.ui;

import java.text.DecimalFormatSymbols;
import java.util.Locale;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

public class ReleaseMeasurementTextTest {
    @Test public void unchangedLiveReadingReusesInput() {
        String incoming = new String("7.25 Mbps · 96 KiB · <1 ms");
        DecimalFormatSymbols symbols = DecimalFormatSymbols.getInstance(Locale.ROOT);
        assertSame(incoming, ReleaseMeasurementText.reading(incoming, symbols, false));
    }

    @Test public void nonCanonicalDigitsAndSeparatorsStillApply() {
        DecimalFormatSymbols symbols = DecimalFormatSymbols.getInstance(Locale.ROOT);
        symbols.setDecimalSeparator(',');
        assertEquals("1,5 MB/s", ReleaseMeasurementText.reading("1.5 MB/s", symbols, false));
        symbols.setZeroDigit('٠');
        assertEquals("١,٥ MB/s", ReleaseMeasurementText.reading("1.5 MB/s", symbols, false));
        assertEquals("\u2066١,٥\u00a0MB/s · ٢\u00a0ms\u2069",
                ReleaseMeasurementText.reading("1.5 MB/s · 2 ms", symbols, true));
    }

    @Test public void canonicalGlyphsInRtlStillIsolateAndBindUnits() {
        DecimalFormatSymbols symbols = DecimalFormatSymbols.getInstance(Locale.ROOT);
        assertEquals("\u20667.2\u00a0MB/s\u2069", ReleaseMeasurementText.reading("7.2 MB/s", symbols, true));
        assertEquals("—", ReleaseMeasurementText.reading("—", symbols, true));
    }
}

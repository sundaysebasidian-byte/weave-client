package io.weave.client.ui;

import java.text.Bidi;
import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class ConnectionTrafficLabelTest {
    private static String visual(String input, int direction) {
        Bidi bidi = new Bidi(input, direction);
        byte[] levels = new byte[input.length()];
        Character[] chars = new Character[input.length()];
        for (int i = 0; i < input.length(); i++) {
            levels[i] = (byte) bidi.getLevelAt(i);
            chars[i] = input.charAt(i);
        }
        Bidi.reorderVisually(levels, 0, chars, 0, chars.length);
        StringBuilder visible = new StringBuilder();
        for (char c : chars) {
            if (c != '\u2066' && c != '\u2069') visible.append(c == '\u00A0' ? ' ' : c);
        }
        return visible.toString();
    }

    @Test public void asymmetricUploadAndDownloadKeepOwnUnitInRtl() {
        String label = ConnectionTrafficLabel.format("128 B", "4.0 KB");
        assertEquals("↓ 4.0 KB · ↑ 128 B", visual(label, Bidi.DIRECTION_RIGHT_TO_LEFT));
    }

    @Test public void rtlSummaryKeepsTheFilteredCountAndEachAmountInReadingOrder() {
        String label = LiveConnectionPresentationKt.connectionSummaryLabel(
                new kotlin.Pair<>(128L, 4096L), 10, 2, 3, true);
        assertEquals("3/12 · ↓ 4.0 KB · ↑ 128 B", visual(label, Bidi.DIRECTION_RIGHT_TO_LEFT));
    }

    @Test public void englishOrderingAndValuesStayUnchanged() {
        String label = ConnectionTrafficLabel.format("128 B", "4.0 KB");
        assertEquals("↑ 128 B · ↓ 4.0 KB", visual(label, Bidi.DIRECTION_LEFT_TO_RIGHT));
    }

    @Test public void directBufferPreservesAllUtf16UnitsAndOnlyReplacesAsciiSpaces() {
        String[] samples = {"", "0 B/s", "  ", "4.0 KB/s", "\u00a0", "中文🙂", "مرحبا",
                "a\t b", "\u2066\u2069", "\ud801", "\udc00", "\u0000"};
        for (String up : samples) for (String down : samples) {
            String expected = "\u2066↑\u00a0" + up.replace(' ', '\u00a0') + "\u2069 · " +
                    "\u2066↓\u00a0" + down.replace(' ', '\u00a0') + "\u2069";
            assertEquals(expected, ConnectionTrafficLabel.format(up, down));
        }
        java.util.Random random = new java.util.Random(198);
        for (int i = 0; i < 1024; i++) {
            StringBuilder first = new StringBuilder(), second = new StringBuilder();
            for (int j = 0, n = random.nextInt(64); j < n; j++)
                first.append((char) (random.nextInt(4) == 0 ? ' ' : random.nextInt(65536)));
            for (int j = 0, n = random.nextInt(64); j < n; j++)
                second.append((char) (random.nextInt(4) == 0 ? ' ' : random.nextInt(65536)));
            String up = first.toString(), down = second.toString();
            String expected = "\u2066↑\u00a0" + up.replace(' ', '\u00a0') + "\u2069 · " +
                    "\u2066↓\u00a0" + down.replace(' ', '\u00a0') + "\u2069";
            assertEquals(expected, ConnectionTrafficLabel.format(up, down));
        }
    }
}

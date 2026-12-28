package io.weave.client.ui;

/** Isolates the display-only arrow, amount and unit as one left-to-right token. */
final class ConnectionTrafficLabel {
    private ConnectionTrafficLabel() {}

    static String format(String upload, String download) {
        // Four control/arrow units on each side, plus the three-character separator.
        // Both groups contain non-Latin-1 arrows and controls. Fill the final
        // UTF-16 buffer directly instead of widening a builder and appending per char.
        char[] text = new char[upload.length() + download.length() + 11];
        int pos = appendGroup(text, 0, '↑', upload);
        text[pos++] = ' ';
        text[pos++] = '·';
        text[pos++] = ' ';
        appendGroup(text, pos, '↓', download);
        return new String(text);
    }

    private static int appendGroup(char[] text, int pos, char arrow, String amountWithUnit) {
        text[pos++] = '\u2066';
        text[pos++] = arrow;
        text[pos++] = '\u00A0';
        // Copy and normalize in one pass; the final buffer never holds an
        // intermediate unnormalized amount and small labels avoid a second scan.
        for (int i = 0, end = amountWithUnit.length(); i < end; i++) {
            char ch = amountWithUnit.charAt(i);
            text[pos++] = ch == ' ' ? '\u00A0' : ch;
        }
        text[pos++] = '\u2069';
        return pos;
    }
}

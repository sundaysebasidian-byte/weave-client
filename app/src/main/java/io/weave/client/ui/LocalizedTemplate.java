package io.weave.client.ui;

import java.util.ArrayList;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parse an APK-owned template once. Neither rendered text nor substituted user data is retained. */
final class LocalizedTemplate {
    private static final Pattern NAMED_SLOT = Pattern.compile("[{]([A-Za-z_][A-Za-z0-9_]*)[}]");
    private final String source;
    private final String[] parts; // Alternating literal, slot, ending in a literal.

    LocalizedTemplate(String source) {
        this.source = source;
        Matcher matcher = NAMED_SLOT.matcher(source);
        if (!matcher.find()) {
            parts = null;
            return;
        }
        ArrayList<String> pieces = new ArrayList<>();
        int start = 0;
        do {
            pieces.add(source.substring(start, matcher.start()));
            pieces.add(matcher.group(1));
            start = matcher.end();
        } while (matcher.find());
        pieces.add(source.substring(start));
        parts = pieces.toArray(new String[0]);
    }

    String render(Function<String, String> value) {
        if (parts == null) return source;
        StringBuilder result = new StringBuilder(source.length());
        for (int i = 1; i < parts.length; i += 2) {
            result.append(parts[i - 1]).append(value.apply(parts[i]));
        }
        return result.append(parts[parts.length - 1]).toString();
    }
}

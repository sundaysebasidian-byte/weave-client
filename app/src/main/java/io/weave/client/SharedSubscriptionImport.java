package io.weave.client;

import java.util.Locale;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** Selects an ACTION_SEND payload without treating a shared file name as inline content. */
final class SharedSubscriptionImport {
    private static final String BASE_NAME = "[\\p{L}\\p{M}\\p{N}\\p{So}\\p{Sk}\\p{Pd}\\u200D_.()\\[\\] ,'’]+";
    private static final Pattern YAML_NAME = Pattern.compile(BASE_NAME + "\\.ya?ml", Pattern.CASE_INSENSITIVE);
    private static final Pattern JSON_NAME = Pattern.compile(BASE_NAME + "\\.json", Pattern.CASE_INSENSITIVE);

    private SharedSubscriptionImport() {}

    static <T> T select(
            String mimeType,
            boolean readGranted,
            String text,
            Function<String, T> parseText,
            Supplier<T> readDocument) {
        if (text == null) return readDocument.get();
        if (readGranted && isDocumentMetadata(mimeType, text.trim())) {
            T document = readDocument.get();
            if (document != null) return document;
        }
        return parseText.apply(text);
    }

    private static boolean isDocumentMetadata(String mimeType, String title) {
        if (mimeType == null) return false;
        // MIME type tokens are case-insensitive; parameters do not change the base type.
        int end = mimeType.indexOf(';');
        String base = (end < 0 ? mimeType : mimeType.substring(0, end)).trim().toLowerCase(Locale.ROOT);
        return switch (base) {
            case "application/yaml", "application/x-yaml", "text/yaml", "text/x-yaml" ->
                    title.isEmpty() || YAML_NAME.matcher(title).matches();
            case "application/json" -> title.isEmpty() || JSON_NAME.matcher(title).matches();
            case "text/plain" -> title.isEmpty();
            default -> false;
        };
    }
}

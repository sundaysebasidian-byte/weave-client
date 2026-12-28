package io.weave.client.data;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Projects the recovery vault's fixed categories into the existing diagnostic field. */
final class SupportFailureCodes {
    private static final String VALIDATION = "candidate_validation_failed";
    private static final String SHARING_RELOAD = "disabled_sharing_reload_failed";
    private static final String STALE_PROFILE = "stale_profile";
    private static final String PREVIOUS_RESTORED = "candidate_start_failed;previous_runtime_restored";
    private static final String BOTH_FAILED = "candidate_and_rollback_failed";
    private static final Pattern STARTUP = Pattern.compile("(?i)\\bS\\d{2}(?::[A-Z]{2}\\d{1,3})?\\b");

    private SupportFailureCodes() {}

    static String project(String failure, Set<String> runtimeCodes) {
        if (failure == null) return "unavailable";
        if (failure.equals(PREVIOUS_RESTORED)) return PREVIOUS_RESTORED;
        if (failure.equals(BOTH_FAILED)) return BOTH_FAILED;
        int separator = failure.indexOf(':');
        if (separator >= 0) {
            String stage = failure.substring(0, separator);
            if (stage.equals(VALIDATION) || stage.equals(SHARING_RELOAD) || stage.equals(STALE_PROFILE)) {
                String code = failure.substring(separator + 1);
                return runtimeCodes.contains(code) ? failure : stage;
            }
        }
        var startup = STARTUP.matcher(failure);
        return startup.find() ? startup.group().toUpperCase(Locale.ROOT) : "unavailable";
    }
}

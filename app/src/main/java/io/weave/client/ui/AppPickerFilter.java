package io.weave.client.ui;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/** Filters routed packages while retaining launcher order. */
final class AppPickerFilter {
    static final int MAX_BATCH_SIZE = 128;

    private AppPickerFilter() {}

    static <A, R> List<A> unrouted(List<A> apps, List<R> routes,
            Function<A, String> appPackage, Function<R, String> routePackage) {
        if (apps.isEmpty()) return new ArrayList<>();
        // The picker owns its result even when every installed app should be shown.
        if (routes.isEmpty()) return new ArrayList<>(apps);
        Set<String> routed = new HashSet<>();
        for (R route : routes) routed.add(routePackage.apply(route));

        // Usually each distinct route removes one installed app. This is only a
        // capacity hint: stale routes and repeated launcher rows still work.
        List<A> result = new ArrayList<>(Math.max(0, apps.size() - routed.size()));
        for (A app : apps) {
            if (!routed.contains(appPackage.apply(app))) result.add(app);
        }
        return result;
    }
}

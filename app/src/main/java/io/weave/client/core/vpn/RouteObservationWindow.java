package io.weave.client.core.vpn;

/** Bounded route rechecks; an unavailable system snapshot is not evidence of loss. */
final class RouteObservationWindow {
    enum Outcome { CHECK_AGAIN, INCONCLUSIVE, RECONNECT }

    private static final int MAX_OBSERVATIONS = 4;
    private int observations;
    private int consecutiveMisses;

    long delayMillis() {
        // Keep the original 500ms/2000ms sample times for unambiguous routes.
        return observations == 0 ? 500L : 1_500L;
    }

    Outcome record(boolean confirmedMissing) {
        observations++;
        consecutiveMisses = confirmedMissing ? consecutiveMisses + 1 : 0;
        if (consecutiveMisses == 2) return Outcome.RECONNECT;
        return observations < MAX_OBSERVATIONS ? Outcome.CHECK_AGAIN : Outcome.INCONCLUSIVE;
    }
}

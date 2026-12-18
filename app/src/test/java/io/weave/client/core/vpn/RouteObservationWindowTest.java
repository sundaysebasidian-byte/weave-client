package io.weave.client.core.vpn;

import org.junit.Test;
import static io.weave.client.core.vpn.RouteObservationWindow.Outcome.CHECK_AGAIN;
import static io.weave.client.core.vpn.RouteObservationWindow.Outcome.INCONCLUSIVE;
import static io.weave.client.core.vpn.RouteObservationWindow.Outcome.RECONNECT;
import static org.junit.Assert.assertEquals;

public final class RouteObservationWindowTest {
    @Test public void confirmedLossKeepsOriginalObservationTiming() {
        RouteObservationWindow window = new RouteObservationWindow();
        assertEquals(500L, window.delayMillis());
        assertEquals(CHECK_AGAIN, window.record(true));
        assertEquals(1_500L, window.delayMillis());
        assertEquals(RECONNECT, window.record(true));
    }

    @Test public void oneUnknownDoesNotPreventLaterConfirmedLoss() {
        RouteObservationWindow window = new RouteObservationWindow();
        assertEquals(CHECK_AGAIN, window.record(false));
        assertEquals(CHECK_AGAIN, window.record(true));
        assertEquals(RECONNECT, window.record(true));
    }

    @Test public void unknownBreaksConsecutiveMissesAndCannotRetryForever() {
        RouteObservationWindow window = new RouteObservationWindow();
        assertEquals(CHECK_AGAIN, window.record(true));
        assertEquals(CHECK_AGAIN, window.record(false));
        assertEquals(CHECK_AGAIN, window.record(true));
        assertEquals(INCONCLUSIVE, window.record(false));
    }

    @Test public void twoMissesMayBeConfirmedAtTheEndOfTheBudget() {
        RouteObservationWindow window = new RouteObservationWindow();
        assertEquals(CHECK_AGAIN, window.record(false));
        assertEquals(CHECK_AGAIN, window.record(false));
        assertEquals(CHECK_AGAIN, window.record(true));
        assertEquals(RECONNECT, window.record(true));
    }
}

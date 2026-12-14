package io.frankheat.gingersnap;

import org.junit.Test;
import static org.junit.Assert.*;

public class BrowserProxyRouteStateTest {
    @Test
    public void routeIsNotReadyUntilItsAcknowledgementArrives() {
        var state = new BrowserProxyRouteState();
        assertFalse(state.status().ready());
        var request = state.begin(8080, true);
        assertFalse(state.status().ready());
        assertTrue(state.complete(request, 8080, true));
        assertEquals(new BrowserProxyRouteState.Status(true, true, 8080), state.status());
    }

    @Test
    public void latePortAcknowledgementCannotReplaceTheNewRoute() {
        var state = new BrowserProxyRouteState();
        var first = state.begin(8080, true);
        var latest = state.begin(9090, true);
        assertFalse(state.complete(first, 9090, true));
        assertFalse(state.status().ready());
        assertTrue(state.complete(latest, 9090, true));
        assertFalse(state.complete(first, 8080, true));
        assertEquals(new BrowserProxyRouteState.Status(true, true, 9090), state.status());
    }

    @Test
    public void rapidModeRoundTripRejectsAnOldMatchingConfiguration() {
        var state = new BrowserProxyRouteState();
        var original = state.begin(8080, true);
        var direct = state.begin(8080, false);
        var latest = state.begin(8080, true);
        assertFalse(state.complete(original, 8080, true));
        assertFalse(state.complete(direct, 8080, true));
        assertFalse(state.status().ready());
        assertTrue(state.complete(latest, 8080, true));
    }

    @Test
    public void settingsChangedBeforeTheNextConfigurationRejectOldConfirmation() {
        var state = new BrowserProxyRouteState();
        var pending = state.begin(8080, true);
        assertFalse(state.complete(pending, 8080, false));
        assertFalse(state.complete(pending, 9090, true));
        assertFalse(state.status().ready());
        assertFalse(state.requested(9090, true));
    }

    @Test
    public void returningToARejectedRouteRequiresAReplacementAcknowledgement() {
        var state = new BrowserProxyRouteState();
        var firstDirect = state.begin(8080, false);
        assertFalse(state.complete(firstDirect, 8080, true));
        assertFalse(state.requested(8080, false));
        assertFalse(state.complete(firstDirect, 8080, false));

        var replacement = state.begin(8080, false);
        assertTrue(state.complete(replacement, 8080, false));
        assertEquals(new BrowserProxyRouteState.Status(true, false, 0), state.status());
    }

    @Test
    public void directRoutingUsesNoProxyPortAndOldReadyStateIsSuspended() {
        var state = new BrowserProxyRouteState();
        var proxy = state.begin(8080, true);
        state.complete(proxy, 8080, true);
        var direct = state.begin(8080, false);
        assertFalse(state.status().ready());
        assertFalse(state.complete(proxy, 8080, false));
        assertTrue(state.complete(direct, 8080, false));
        assertEquals(new BrowserProxyRouteState.Status(true, false, 0), state.status());
        assertTrue(state.requested(8080, false));
    }

    @Test
    public void disposalInvalidatesReadyStateAndEveryOutstandingCallback() {
        var state = new BrowserProxyRouteState();
        var pending = state.begin(8080, true);
        state.complete(pending, 8080, true);
        state.dispose();
        assertFalse(state.status().ready());
        assertFalse(state.complete(pending, 8080, true));
        assertFalse(state.requested(8080, true));
        try {
            state.begin(8080, true);
            fail();
        } catch (IllegalStateException expected) {
        }
    }
}

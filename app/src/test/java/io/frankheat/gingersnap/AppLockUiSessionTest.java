package io.frankheat.gingersnap;

import org.junit.Test;
import static org.junit.Assert.*;

public class AppLockUiSessionTest {
    @Test
    public void reservationSurvivesCallerRecreationBeforeTheGateIsCreated() {
        var ui = new AppLockUiSession();
        assertTrue(ui.reserve());
        assertFalse(ui.reserve());
        Object gate = new Object();
        assertTrue(ui.attach(gate));
        assertFalse(ui.reserve());
        assertTrue(ui.detach(gate, false));
        assertTrue(ui.reserve());
    }

    @Test
    public void duplicateActivityCannotReleaseTheOriginalGate() {
        var ui = new AppLockUiSession();
        Object original = new Object(), duplicate = new Object();
        assertTrue(ui.reserve());
        assertTrue(ui.attach(original));
        assertFalse(ui.attach(duplicate));
        assertFalse(ui.detach(duplicate, false));
        assertFalse(ui.reserve());
        assertTrue(ui.detach(original, false));
        assertTrue(ui.reserve());
    }

    @Test
    public void gateRotationTransfersTheReservationWithoutOpeningAnotherGate() {
        var ui = new AppLockUiSession();
        Object old = new Object(), replacement = new Object();
        assertTrue(ui.attach(old));
        assertFalse(ui.detach(old, true));
        assertFalse(ui.reserve());
        assertTrue(ui.attach(replacement));
        assertFalse(ui.reserve());
        assertTrue(ui.detach(replacement, false));
        assertTrue(ui.reserve());
    }

    @Test
    public void restoredGateCanAcquireOwnershipAndFailedLaunchCanBeRetried() {
        var ui = new AppLockUiSession();
        assertTrue(ui.reserve());
        ui.launchFailed();
        assertTrue(ui.reserve());
        Object restored = new Object();
        assertTrue(ui.attach(restored));
        ui.launchFailed();
        assertFalse(ui.reserve());
    }
}

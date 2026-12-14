package io.frankheat.gingersnap;

import org.junit.Test;
import static org.junit.Assert.*;

public class AppLockVisibilityTest {
    @Test
    public void openingAuthenticationIsNotLeavingTheApp() {
        var v = new AppLockVisibility();
        Object main = new Object(), gate = new Object();
        assertTrue(v.start(main));
        assertFalse(v.start(gate));
        assertFalse(v.stop(main, false));
        assertTrue(v.stop(gate, false));
        assertFalse(v.visible());
    }

    @Test
    public void successfulGateHandoffDoesNotStartTheBackgroundTimer() {
        var v = new AppLockVisibility();
        Object main = new Object(), gate = new Object();
        v.start(main);
        v.start(gate);
        v.stop(main, false);
        assertFalse(v.start(main));
        assertFalse(v.stop(gate, false));
        v.resume(main);
        assertTrue(v.isResumed(main));
    }

    @Test
    public void rotationDoesNotCountAsLeavingTheApp() {
        var v = new AppLockVisibility();
        Object old = new Object(), replacement = new Object();
        v.start(old);
        v.resume(old);
        assertFalse(v.stop(old, true));
        assertTrue(v.visible());
        assertFalse(v.isResumed(old));
        assertTrue(v.start(replacement));
        assertFalse(v.stop(old, false));
        assertTrue(v.stop(replacement, false));
    }

    @Test
    public void aPausedOrStoppedGateCannotCommitAuthentication() {
        var v = new AppLockVisibility();
        Object gate = new Object();
        v.start(gate);
        assertFalse(v.isResumed(gate));
        v.resume(gate);
        assertTrue(v.isResumed(gate));
        v.pause(gate);
        assertFalse(v.isResumed(gate));
        v.resume(gate);
        v.stop(gate, false);
        assertFalse(v.isResumed(gate));
    }

    @Test
    public void duplicateLifecycleEventsDoNotLeakVisibility() {
        var v = new AppLockVisibility();
        Object gate = new Object();
        assertTrue(v.start(gate));
        assertFalse(v.start(gate));
        assertTrue(v.stop(gate, false));
        assertFalse(v.stop(gate, false));
    }
}

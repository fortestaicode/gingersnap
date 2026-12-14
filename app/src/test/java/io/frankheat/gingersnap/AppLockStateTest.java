package io.frankheat.gingersnap;

import org.junit.Test;
import static org.junit.Assert.*;

public class AppLockStateTest {
    @Test
    public void coldStartIsLockedOnlyWhenEnabled() {
        var s = new AppLockState();
        assertTrue(s.locked(true, 0, 60000));
        assertFalse(s.locked(false, 0, 60000));
    }

    @Test
    public void gracePeriodUsesMonotonicTimeAndResetsOnReturn() {
        var s = new AppLockState();
        s.authenticate(s.epoch());
        s.background(100);
        assertFalse(s.locked(true, 60099, 60000));
        assertTrue(s.locked(true, 60100, 60000));
        s.foreground(true, 1000, 60000);
        assertFalse(s.locked(true, 1000000, 60000));
        s.background(1000000);
        assertFalse(s.locked(true, 1000001, 60000));
    }

    @Test
    public void timeoutRequiresAuthenticationAndForegroundDoesNotUnlock() {
        var s = new AppLockState();
        s.authenticate(s.epoch());
        s.background(1);
        s.foreground(true, 60001, 60000);
        assertTrue(s.locked(true, 60001, 60000));
        s.foreground(true, 60002, 60000);
        assertTrue(s.locked(true, 60002, 60000));
        assertTrue(s.authenticate(s.epoch()));
        assertFalse(s.locked(true, 60002, 60000));
    }

    @Test
    public void screenOffInvalidatesOutstandingAuthenticationEvenInsideGrace() {
        var s = new AppLockState();
        s.authenticate(s.epoch());
        s.background(1);
        long epoch = s.epoch();
        s.lock();
        assertFalse(s.authenticate(epoch));
        assertTrue(s.locked(true, 2, 60000));
        assertTrue(s.authenticate(s.epoch()));
        assertFalse(s.locked(true, 2, 60000));
    }

    @Test
    public void immediateLockAndRepeatedBackgroundCannotExtendTheTimeout() {
        var s = new AppLockState();
        s.authenticate(s.epoch());
        s.background(1);
        assertTrue(s.locked(true, 1, 0));
        s.background(50000);
        assertTrue(s.locked(true, 60001, 60000));
    }

    @Test
    public void resumingAnAlreadyLockedCallerDoesNotInvalidateTheActivePrompt() {
        var s = new AppLockState();
        long challenge = s.epoch();
        s.foreground(true, 0, 60000);
        s.foreground(true, 1, 60000);
        assertTrue(s.authenticate(challenge));
        assertFalse(s.locked(true, 1, 60000));
    }

    @Test
    public void anInFlightFreshSystemAuthenticationCanCompleteAfterTheGraceDeadline() {
        var s = new AppLockState();
        s.authenticate(s.epoch());
        long challenge = s.epoch();
        s.background(1);
        s.foreground(true, 60001, 60000);
        assertTrue(s.locked(true, 60001, 60000));
        assertTrue(s.authenticate(challenge));
        assertFalse(s.locked(true, 60001, 60000));
    }
}

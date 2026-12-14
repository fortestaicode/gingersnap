package io.frankheat.gingersnap;

/** Process-local authorization. Never persisted in an Activity bundle or preference. */
final class AppLockState {
    private boolean authenticated;
    private long backgroundAt = -1, epoch;

    boolean locked(boolean enabled, long now, long timeout) {
        return enabled && (!authenticated || backgroundAt >= 0 && now - backgroundAt >= timeout);
    }

    void foreground(boolean enabled, long now, long timeout) {
        if (authenticated && locked(enabled, now, timeout)) authenticated = false;
        backgroundAt = -1;
    }

    void background(long now) {
        if (backgroundAt < 0) backgroundAt = now;
    }

    void lock() {
        authenticated = false;
        epoch++;
    }

    long epoch() {
        return epoch;
    }

    boolean authenticate(long expected) {
        if (expected != epoch) return false;
        authenticated = true;
        backgroundAt = -1;
        return true;
    }
}

package io.frankheat.gingersnap;

/** One authentication surface per process, including the gap before its Activity is created. */
final class AppLockUiSession {
    private boolean reserved;
    private Object owner;

    boolean reserve() {
        if (reserved) return false;
        reserved = true;
        return true;
    }

    boolean attach(Object activity) {
        if (owner != null && owner != activity) return false;
        reserved = true;
        owner = activity;
        return true;
    }

    boolean detach(Object activity, boolean recreating) {
        if (owner != activity) return false;
        owner = null;
        if (!recreating) reserved = false;
        return !recreating;
    }

    boolean owns(Object activity) {
        return owner != null && owner == activity;
    }

    void launchFailed() {
        if (owner == null) reserved = false;
    }
}

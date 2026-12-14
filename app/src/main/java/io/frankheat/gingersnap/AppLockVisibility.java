package io.frankheat.gingersnap;

import java.util.HashSet;
import java.util.Set;

/** Whole-app visibility, including the authentication surface and configuration handoffs. */
final class AppLockVisibility {
    private boolean background = true;
    private final Set<Object> started = new HashSet<>(), resumed = new HashSet<>();

    boolean start(Object activity) {
        boolean entering = started.isEmpty();
        boolean added = started.add(activity);
        if (added) background = false;
        return added && entering;
    }

    boolean stop(Object activity, boolean recreating) {
        resumed.remove(activity);
        boolean leaving = started.remove(activity) && started.isEmpty() && !recreating;
        if (leaving) background = true;
        return leaving;
    }

    void resume(Object activity) {
        resumed.add(activity);
    }

    void pause(Object activity) {
        resumed.remove(activity);
    }

    boolean visible() {
        return !background;
    }

    boolean isResumed(Object activity) {
        return resumed.contains(activity);
    }
}

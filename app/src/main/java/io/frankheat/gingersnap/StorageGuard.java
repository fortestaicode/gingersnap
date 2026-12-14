package io.frankheat.gingersnap;

import java.io.IOException;
import java.util.*;
import java.util.function.LongSupplier;

/** Shared disk budget. Hysteresis avoids repeatedly resuming captures on an almost full volume. */
final class StorageGuard {
    static final long PAUSE_BYTES = 32L * 1024 * 1024, RESUME_BYTES = 64L * 1024 * 1024;
    static final String MESSAGE =
            "Insufficient device storage. Free space before capturing, downloading or running Intruder.";
    static volatile StorageGuard current;

    static final class Unavailable extends IOException {
        Unavailable() {
            super(MESSAGE);
        }
    }

    private final LongSupplier free;
    private final Runnable changed;
    private boolean blocked;
    private long nextCheck;

    StorageGuard(LongSupplier free, Runnable changed) {
        this.free = free;
        this.changed = changed;
    }

    boolean refresh(boolean force) {
        boolean notify = false, result;
        synchronized (this) {
            long now = System.nanoTime();
            if (!force && now < nextCheck) return blocked;
            nextCheck = now + 2_000_000_000L;
            long available;
            try {
                available = free.getAsLong();
            } catch (RuntimeException unavailable) {
                return blocked;
            }
            boolean next = blocked ? available < RESUME_BYTES : available < PAUSE_BYTES;
            if (next != blocked) {
                blocked = next;
                notify = true;
            }
            result = blocked;
        }
        if (notify) changed.run();
        return result;
    }

    private void failed() {
        boolean notify;
        synchronized (this) {
            notify = !blocked;
            blocked = true;
            nextCheck = System.nanoTime() + 5_000_000_000L;
        }
        if (notify) changed.run();
    }

    static boolean paused() {
        StorageGuard guard = current;
        return guard != null && guard.refresh(false);
    }

    static void requireWritable() throws Unavailable {
        if (paused()) throw new Unavailable();
    }

    static boolean report(Throwable failure) {
        if (!spaceFailure(failure)) return false;
        StorageGuard guard = current;
        if (guard != null) guard.failed();
        return true;
    }

    static boolean spaceFailure(Throwable failure) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        ArrayDeque<Throwable> pending = new ArrayDeque<>();
        if (failure != null) pending.add(failure);
        while (!pending.isEmpty() && seen.size() < 64) {
            Throwable item = pending.remove();
            if (!seen.add(item)) continue;
            if (item instanceof Unavailable
                    || item.getClass()
                            .getName()
                            .equals("android.database.sqlite.SQLiteFullException")) return true;
            String message = Objects.toString(item.getMessage(), "").toLowerCase(Locale.ROOT);
            if (message.contains("enospc")
                    || message.contains("no space left on device")
                    || message.contains("database or disk is full")
                    || message.contains("sqlite_full")
                    || message.contains("edquot")
                    || message.contains("disk quota exceeded")) return true;
            if (item.getCause() != null) pending.add(item.getCause());
            Collections.addAll(pending, item.getSuppressed());
        }
        return false;
    }
}

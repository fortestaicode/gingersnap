package io.frankheat.gingersnap;

import android.app.KeyguardManager;
import android.app.Activity;
import android.app.Application;
import android.content.*;
import android.os.*;
import java.util.concurrent.CopyOnWriteArraySet;

/** UI privacy lock, intentionally independent of capture engines and storage keys. */
final class AppLock {
    static final long[] TIMEOUTS = {0, 30_000, 60_000, 300_000};
    private static AppLock instance;

    static synchronized AppLock get(Context context) {
        if (instance == null) instance = new AppLock(context.getApplicationContext());
        return instance;
    }

    private final Context context;
    private final SharedPreferences preferences;
    private final AppLockState state = new AppLockState();
    private final AppLockUiSession authenticationUi = new AppLockUiSession();
    private final AppLockVisibility visibility = new AppLockVisibility();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArraySet<Runnable> observers = new CopyOnWriteArraySet<>();

    private AppLock(Context context) {
        this.context = context;
        preferences = context.getSharedPreferences("app_lock", Context.MODE_PRIVATE);
        var receiver =
                new BroadcastReceiver() {
                    public void onReceive(Context ignored, Intent intent) {
                        screenOff();
                    }
                };
        androidx.core.content.ContextCompat.registerReceiver(
                context,
                receiver,
                new IntentFilter(Intent.ACTION_SCREEN_OFF),
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED);
        ((Application) context)
                .registerActivityLifecycleCallbacks(
                        new Application.ActivityLifecycleCallbacks() {
                            private boolean tracked(Activity activity) {
                                return activity instanceof MainActivity
                                        || activity instanceof UnlockActivity;
                            }

                            public void onActivityCreated(Activity activity, Bundle state) {}

                            public void onActivityStarted(Activity activity) {
                                if (tracked(activity))
                                    synchronized (AppLock.this) {
                                        if (visibility.start(activity)) foreground();
                                    }
                            }

                            public void onActivityResumed(Activity activity) {
                                if (tracked(activity))
                                    synchronized (AppLock.this) {
                                        visibility.resume(activity);
                                    }
                            }

                            public void onActivityPaused(Activity activity) {
                                if (tracked(activity))
                                    synchronized (AppLock.this) {
                                        visibility.pause(activity);
                                    }
                            }

                            public void onActivityStopped(Activity activity) {
                                if (tracked(activity))
                                    synchronized (AppLock.this) {
                                        if (visibility.stop(
                                                activity, activity.isChangingConfigurations()))
                                            background();
                                    }
                            }

                            public void onActivitySaveInstanceState(
                                    Activity activity, Bundle state) {}

                            public void onActivityDestroyed(Activity activity) {
                                if (tracked(activity))
                                    synchronized (AppLock.this) {
                                        if (visibility.stop(
                                                activity, activity.isChangingConfigurations()))
                                            background();
                                    }
                            }
                        });
    }

    synchronized boolean reserveAuthentication() {
        return authenticationUi.reserve();
    }

    synchronized boolean ownsAuthentication(Object activity) {
        return authenticationUi.owns(activity);
    }

    synchronized boolean attachAuthentication(Object activity) {
        return authenticationUi.attach(activity);
    }

    synchronized void releaseAuthentication(Object activity, boolean recreating) {
        if (authenticationUi.detach(activity, recreating)) changed();
    }

    synchronized void authenticationLaunchFailed() {
        authenticationUi.launchFailed();
    }

    boolean enabled() {
        return preferences.getBoolean("enabled", false);
    }

    long timeout() {
        long value = preferences.getLong("timeout", 60_000);
        for (long allowed : TIMEOUTS) if (value == allowed) return value;
        return 60_000;
    }

    boolean deviceSecure() {
        return context.getSystemService(KeyguardManager.class).isDeviceSecure();
    }

    synchronized boolean locked() {
        return state.locked(enabled(), SystemClock.elapsedRealtime(), timeout());
    }

    synchronized boolean visible() {
        return visibility.visible();
    }

    synchronized long epoch() {
        return state.epoch();
    }

    synchronized boolean authenticated(Object owner, long epoch, String operation) {
        if (!authenticationUi.owns(owner)
                || !visibility.isResumed(owner)
                || !deviceSecure()
                || !context.getSystemService(PowerManager.class).isInteractive()
                || context.getSystemService(KeyguardManager.class).isDeviceLocked()
                || epoch != state.epoch()) return false;
        if (UnlockActivity.ENABLE.equals(operation) || UnlockActivity.DISABLE.equals(operation)) {
            if (!preferences
                    .edit()
                    .putBoolean("enabled", UnlockActivity.ENABLE.equals(operation))
                    .commit()) return false;
        }
        boolean success = state.authenticate(epoch);
        if (success && UnlockActivity.ENABLE.equals(operation)) redactNotifications();
        changed();
        return success;
    }

    private void redactNotifications() {
        var manager = context.getSystemService(android.app.NotificationManager.class);
        try {
            for (var posted : manager.getActiveNotifications())
                if (posted.getId() == 3
                        && posted.getTag() != null
                        && posted.getTag().startsWith("download:"))
                    manager.cancel(posted.getTag(), posted.getId());
        } catch (SecurityException ignored) {
            /* Notification access is optional; no authentication state depends on it. */
        }
    }

    synchronized void foreground() {
        main.removeCallbacks(expire);
        state.foreground(enabled(), SystemClock.elapsedRealtime(), timeout());
    }

    synchronized void background() {
        state.background(SystemClock.elapsedRealtime());
        main.removeCallbacks(expire);
        if (enabled()) main.postDelayed(expire, timeout());
        changed();
    }

    // Expiry hides the workspace; an in-flight system authentication may still finish.
    // Only explicit lock/screen-off invalidates that authentication challenge.
    private final Runnable expire =
            () -> {
                if (locked()) changed();
            };

    void screenOff() {
        lock();
    }

    synchronized void lock() {
        state.lock();
        changed();
    }

    void setTimeout(long value) {
        boolean allowed = false;
        for (long timeout : TIMEOUTS) if (value == timeout) allowed = true;
        if (!allowed) throw new IllegalArgumentException("Unsupported lock timeout");
        if (!preferences.edit().putLong("timeout", value).commit())
            throw new IllegalStateException("Cannot save app lock settings");
        changed();
    }

    void observe(Runnable observer) {
        observers.add(observer);
    }

    void remove(Runnable observer) {
        observers.remove(observer);
    }

    private void changed() {
        main.post(() -> observers.forEach(Runnable::run));
    }
}

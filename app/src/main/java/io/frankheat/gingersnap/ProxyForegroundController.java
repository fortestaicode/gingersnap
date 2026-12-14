package io.frankheat.gingersnap;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import java.util.function.Consumer;

/** Owns Activity-initiated foreground starts; the service owns the running listener lease. */
final class ProxyForegroundController {
    private final AppCompatActivity activity;
    private final Session session;
    private final Runnable requestNotifications;
    private final Consumer<String> error;
    private ProxyEngine attempted;
    private boolean foregroundEntry;

    ProxyForegroundController(
            AppCompatActivity activity,
            Session session,
            Runnable requestNotifications,
            Consumer<String> error) {
        this.activity = activity;
        this.session = session;
        this.requestNotifications = requestNotifications;
        this.error = error;
    }

    void enteringForeground() {
        foregroundEntry = true;
    }

    void resetAttempt() {
        attempted = null;
    }

    void ensureStarted(boolean canStartForeground) {
        ProxyEngine engine = session.engine;
        if (!canStartForeground || session.changingProject || engine == null) return;
        if (foregroundEntry) {
            foregroundEntry = false;
            session.resumeProxyAfterNotificationStop();
        }
        if (!session.proxyEnabled() || session.changingProxy() || attempted == engine) return;
        attempted = engine;
        if (!engine.running()) requestNotificationPermission();
        startService();
    }

    void refreshNotification(boolean canStartForeground) {
        ProxyEngine engine = session.engine;
        if (canStartForeground && engine != null && engine.running()) startService();
    }

    void startService() {
        try {
            ProxyService.start(activity);
        } catch (RuntimeException failure) {
            error.accept(activity.getString(R.string.ui_startup) + failure.getMessage());
        }
    }

    void stopService() {
        activity.stopService(new Intent(activity, ProxyService.class));
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < 33
                || ContextCompat.checkSelfPermission(
                                activity, Manifest.permission.POST_NOTIFICATIONS)
                        == PackageManager.PERMISSION_GRANTED) return;
        var preferences = activity.getPreferences(Context.MODE_PRIVATE);
        if (!preferences.getBoolean("notifications_requested", false)) {
            preferences.edit().putBoolean("notifications_requested", true).apply();
            requestNotifications.run();
        }
    }
}

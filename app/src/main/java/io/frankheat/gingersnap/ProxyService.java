package io.frankheat.gingersnap;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.os.*;
import androidx.core.app.NotificationCompat;
import java.util.concurrent.atomic.AtomicInteger;

public final class ProxyService extends Service {
    static final String MODE_VERSION = "proxy_mode_version";
    private ProxyEngine startedEngine;
    private long startedModeVersion, serviceLease;
    private Session session;
    private final AtomicInteger generation = new AtomicInteger();
    private final Runnable observer = this::updateNotification;
    private boolean observing;
    private String shownAddress;
    private long shownMode = -1;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable verifyNotification = this::verifyForegroundNotification;

    public static void start(Context context) {
        if (!Session.get(context).proxyEnabled()) return;
        androidx.core.content.ContextCompat.startForegroundService(
                context, new Intent(context, ProxyService.class));
    }

    @Override
    public void onCreate() {
        super.onCreate();
        getSystemService(NotificationManager.class)
                .createNotificationChannel(
                        new NotificationChannel(
                                "proxy",
                                getString(R.string.ui_proxy_session),
                                NotificationManager.IMPORTANCE_LOW));
    }

    private NotificationCompat.Builder notification(long modeVersion) {
        PendingIntent open =
                PendingIntent.getActivity(
                        this,
                        0,
                        AppNavigation.open(this),
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        var builder =
                new NotificationCompat.Builder(this, "proxy")
                        .setSmallIcon(R.drawable.ic_notification)
                        .setContentTitle(getString(R.string.proxy_notification_title))
                        .setContentText(getString(R.string.proxy_starting))
                        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                        .setContentIntent(open)
                        .setOngoing(true)
                        .setOnlyAlertOnce(true);
        if (modeVersion >= 0) {
            builder.getExtras().putLong(MODE_VERSION, modeVersion);
            PendingIntent stop =
                    PendingIntent.getService(
                            this,
                            1,
                            new Intent(this, ProxyService.class)
                                    .setAction("STOP")
                                    .setData(session.proxyStopIdentity(modeVersion))
                                    .putExtra(MODE_VERSION, modeVersion),
                            PendingIntent.FLAG_IMMUTABLE);
            builder.addAction(R.drawable.ic_stop, getString(R.string.ui_stop), stop);
        }
        return builder;
    }

    private boolean canPublishStatus() {
        return observing
                && session != null
                && session.ownsProxyService(serviceLease)
                && session.proxyEnabled();
    }

    private void updateNotification() {
        if (canPublishStatus()) publishStatus(false, true);
    }

    private void publishStatus(boolean force, boolean verify) {
        ProxyEngine engine = session.engine;
        String address =
                engine != null && engine.running()
                        ? engine.listenAddress() + ":" + engine.port() + " · Tap to open"
                        : getString(R.string.proxy_starting);
        long mode = session.proxyModeVersion();
        if (!force && address.equals(shownAddress) && shownMode == mode) return;

        // Update the foreground snapshot as well as the visible notification.
        publishForeground(notification(mode).setContentText(address).build());
        shownAddress = address;
        shownMode = mode;
        main.removeCallbacks(verifyNotification);
        if (verify) main.postDelayed(verifyNotification, 1500);
    }

    private void verifyForegroundNotification() {
        if (!canPublishStatus()) return;
        var manager = getSystemService(NotificationManager.class);
        if (!manager.areNotificationsEnabled()) return;
        for (var active : manager.getActiveNotifications()) {
            Notification value = active.getNotification();
            if (active.getId() == 1
                    && value.extras != null
                    && value.extras.getLong(MODE_VERSION, -1) == shownMode
                    && shownAddress.contentEquals(
                            value.extras.getCharSequence(Notification.EXTRA_TEXT, ""))
                    && value.actions != null
                    && value.actions.length == 1) return;
        }
        // Android can shed closely spaced updates. Reconcile once after the burst has settled.
        publishStatus(true, false);
    }

    private void publishForeground(Notification notification) {
        if (Build.VERSION.SDK_INT >= 34)
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(1, notification);
    }

    @Override
    public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        // Rebuild after night mode, locale or other resource changes, even if the address is
        // unchanged.
        if (canPublishStatus()) publishStatus(true, true);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        int current = generation.incrementAndGet();
        session = Session.get(this);
        long lease = serviceLease = session.claimProxyService();
        if (intent != null && "STOP".equals(intent.getAction())) {
            long expected = intent.getLongExtra(MODE_VERSION, -1);
            if ((intent.getData() == null
                            || session.proxyStopIdentity(expected).equals(intent.getData()))
                    && session.stopProxyFromNotification(expected)) {
                publishForeground(notification(-1).build());
                stopSelf(startId);
                return START_NOT_STICKY;
            }
        }
        if (!session.proxyEnabled()) {
            // A foreground start overtaken by Stop still has to be acknowledged.
            publishForeground(notification(-1).build());
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (!observing) {
            observing = true;
            session.observe(observer);
        }
        // A running listener can be acknowledged directly without posting a placeholder first.
        publishStatus(true, true);
        session.ready
                .thenRunAsync(
                        () -> {
                            synchronized (generation) {
                                if (generation.get() != current || !session.ownsProxyService(lease))
                                    return;
                                try {
                                    synchronized (session) {
                                        if (session.proxyEnabled()
                                                && !session.changingProject
                                                && session.engine != null) {
                                            startedEngine = session.engine;
                                            startedModeVersion = session.proxyModeVersion();
                                            session.startProxy();
                                            session.changed();
                                        } else stopSelf(startId);
                                    }
                                } catch (Exception error) {
                                    if (generation.get() == current
                                            && session.ownsProxyService(lease)) {
                                        session.foregroundProxyStartFailed(
                                                startedModeVersion,
                                                startedEngine,
                                                getString(R.string.ui_proxy_startup)
                                                        + error.getMessage());
                                        stopSelf(startId);
                                    }
                                }
                            }
                        },
                        session.proxyControlExecutor())
                .exceptionally(
                        error -> {
                            synchronized (generation) {
                                if (generation.get() == current && session.ownsProxyService(lease))
                                    stopSelf(startId);
                            }
                            return null;
                        });
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        main.removeCallbacks(verifyNotification);
        synchronized (generation) {
            generation.incrementAndGet();
            if (session != null && observing) {
                session.remove(observer);
                observing = false;
            }
            if (session != null)
                session.releaseProxyService(serviceLease, startedModeVersion, startedEngine);
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}

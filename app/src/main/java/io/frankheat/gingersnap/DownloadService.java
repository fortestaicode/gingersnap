package io.frankheat.gingersnap;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;
import androidx.core.app.NotificationCompat;

/** User-initiated downloads stay foreground until the final file is committed. */
public final class DownloadService extends Service {
    private DownloadController downloads;
    private final Runnable observer = this::update;
    private boolean ready, naturalStop;
    private int latestStartId, shownCount = -1;
    private final Handler main = new Handler(Looper.getMainLooper());
    // Android may shed rapid notification updates without reporting an error to the app.
    // Reconcile at low frequency while transfers are active instead of trusting a cached count.
    private final Runnable reconcile =
            new Runnable() {
                public void run() {
                    if (!ready) return;
                    shownCount = -1;
                    update();
                    if (ready && downloads.activeCount() > 0) main.postDelayed(this, 2000);
                }
            };

    static void start(Context context) {
        androidx.core.content.ContextCompat.startForegroundService(
                context, new Intent(context, DownloadService.class));
    }

    public void onCreate() {
        super.onCreate();
        getSystemService(NotificationManager.class)
                .createNotificationChannel(
                        new NotificationChannel(
                                "downloads", "Downloads", NotificationManager.IMPORTANCE_LOW));
    }

    public int onStartCommand(Intent intent, int flags, int id) {
        naturalStop = false;
        latestStartId = id;
        int count = downloads == null ? 0 : downloads.activeCount();
        publishForeground(notification(count));
        shownCount = count;
        try {
            if (downloads == null) {
                downloads = DownloadController.get(this);
                downloads.observe(observer);
            }
        } catch (RuntimeException error) {
            StorageGuard.report(error);
            android.util.Log.e(
                    "GingersnapDownloads", "Download service initialization failed", error);
            stopSelf(id);
            return START_NOT_STICKY;
        }
        ready = true;
        main.removeCallbacks(reconcile);
        main.postDelayed(reconcile, 2000);
        if (intent != null && "CANCEL".equals(intent.getAction())) downloads.cancelAll();
        update();
        return START_NOT_STICKY;
    }

    private Notification notification(int count) {
        PendingIntent open =
                PendingIntent.getActivity(
                        this,
                        20,
                        AppNavigation.open(this).putExtra("open_downloads", true),
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent cancel =
                PendingIntent.getService(
                        this,
                        21,
                        new Intent(this, DownloadService.class).setAction("CANCEL"),
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new NotificationCompat.Builder(this, "downloads")
                .setSmallIcon(R.drawable.ic_download)
                .setContentTitle("Downloading files")
                .setContentText(count + " active downloads · Tap to manage")
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setProgress(0, 0, true)
                .addAction(R.drawable.ic_close, "Cancel all", cancel)
                .build();
    }

    private void update() {
        if (!ready) return;
        int count = downloads.activeCount();
        if (count == 0) {
            if (stopSelfResult(latestStartId)) {
                naturalStop = true;
                stopForeground(STOP_FOREGROUND_REMOVE);
            }
        } else if (shownCount != count) {
            publishForeground(notification(count));
            shownCount = count;
        }
    }

    private void publishForeground(Notification notification) {
        if (Build.VERSION.SDK_INT >= 34)
            startForeground(2, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(2, notification);
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration configuration) {
        super.onConfigurationChanged(configuration);
        shownCount = -1;
        update();
    }

    public void onTimeout(int startId, int fgsType) {
        if (downloads != null) downloads.interruptAll();
        stopSelf();
    }

    public void onDestroy() {
        ready = false;
        main.removeCallbacks(reconcile);
        if (downloads != null) {
            downloads.remove(observer);
            if (!naturalStop) downloads.interruptAll();
        }
        super.onDestroy();
    }

    public IBinder onBind(Intent intent) {
        return null;
    }
}

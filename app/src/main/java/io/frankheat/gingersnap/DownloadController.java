package io.frankheat.gingersnap;

import android.content.*;
import android.os.*;
import android.webkit.CookieManager;
import androidx.core.content.FileProvider;
import java.io.*;
import java.net.URI;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.*;

/** App-owned download files, durable metadata, bounded transfers and project-bound captures. */
final class DownloadController {
    record Info(
            String url,
            String agent,
            String disposition,
            String mime,
            long length,
            String cookie,
            long since) {
        Info(
                String url,
                String agent,
                String disposition,
                String mime,
                long length,
                String cookie) {
            this(
                    url,
                    agent,
                    disposition,
                    mime,
                    length,
                    cookie,
                    System.currentTimeMillis() - 120_000);
        }
    }

    private static volatile DownloadController instance;

    static synchronized DownloadController get(Context context) {
        if (instance == null) instance = new DownloadController(context.getApplicationContext());
        return instance;
    }

    private final Context context;
    private final Session session;
    final DownloadStore store;
    private final File directory;
    private final ThreadPoolExecutor workers =
            new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(8));
    private final ScheduledExecutorService monitor = Executors.newSingleThreadScheduledExecutor();
    private final ConcurrentMap<String, DownloadStore.Item> deferredStates =
            new ConcurrentHashMap<>();

    static void storageChanged() {
        DownloadController controller = instance;
        if (controller == null) return;
        if (StorageGuard.paused()) {
            for (Job job : controller.active.values()) {
                job.storageStopped = true;
                if (job.transport != null) job.transport.cancelAll();
            }
        } else
            controller.monitor.execute(
                    () -> {
                        controller.flushStates();
                        controller.reload();
                    });
    }

    private synchronized void saveState(DownloadStore.Item item) {
        if (!StorageGuard.paused())
            try {
                store.update(item);
                deferredStates.remove(item.id(), item);
                return;
            } catch (Exception error) {
                if (!StorageGuard.report(error)) throw error;
            }
        deferredStates.put(item.id(), item);
    }

    private synchronized void flushStates() {
        for (var item : deferredStates.values()) {
            if (StorageGuard.paused()) return;
            saveState(item);
        }
    }

    private final ConcurrentMap<String, Job> active = new ConcurrentHashMap<>();
    private final Set<Runnable> observers = new CopyOnWriteArraySet<>();
    private ScheduledFuture<?> ticker;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile List<DownloadStore.Item> items = List.of();

    private final class Job {
        volatile DownloadStore.Item item;
        final Info info;
        final String owner;
        final boolean reuseBrowser;
        volatile Future<?> future;
        volatile boolean canceled, interrupted, storageStopped;
        volatile HttpTransport transport;
        final AtomicLong received = new AtomicLong(), total = new AtomicLong(-1);
        volatile String phase = "Queued";

        Job(DownloadStore.Item item, Info info) {
            this.item = item;
            this.info = info;
            this.owner = item.project();
            this.reuseBrowser = session.proxyEnabled();
        }
    }

    private DownloadController(Context context) {
        this.context = context;
        session = Session.get(context);
        store = new DownloadStore(context);
        directory = new File(context.getFilesDir(), "downloads");
        if (!directory.isDirectory() && !directory.mkdirs())
            throw new IllegalStateException("Cannot create download storage");
        store.recover(directory);
        for (var item : store.list())
            if (!item.state().equals("Completed")) part(item.id()).delete();
        reload();
    }

    private synchronized void scheduleProgress() {
        if (active.isEmpty()) {
            if (ticker != null) {
                ticker.cancel(false);
                ticker = null;
            }
        } else if (ticker == null)
            ticker =
                    monitor.scheduleWithFixedDelay(
                            () -> {
                                for (Job job : active.values())
                                    try {
                                        progress(job);
                                    } catch (Exception ignored) {
                                    }
                            },
                            0,
                            300,
                            TimeUnit.MILLISECONDS);
    }

    List<DownloadStore.Item> items() {
        return items;
    }

    void observe(Runnable observer) {
        observers.add(observer);
    }

    void remove(Runnable observer) {
        observers.remove(observer);
    }

    int activeCount() {
        return active.size();
    }

    private void reload() {
        try {
            List<DownloadStore.Item> loaded = new ArrayList<>();
            for (var item : store.list()) loaded.add(deferredStates.getOrDefault(item.id(), item));
            items = List.copyOf(loaded);
        } catch (Exception error) {
            if (!StorageGuard.report(error)) throw error;
        }
        main.removeCallbacks(dispatch);
        main.postDelayed(dispatch, 50);
    }

    private final Runnable dispatch = () -> observers.forEach(Runnable::run);

    synchronized String start(Info info) {
        return start(info, session.projectId());
    }

    private synchronized String start(Info info, String owner) {
        try {
            StorageGuard.requireWritable();
        } catch (IOException full) {
            throw new IllegalStateException(full.getMessage(), full);
        }
        try {
            uri(info.url());
        } catch (Exception e) {
            throw new IllegalArgumentException("Only HTTP and HTTPS downloads are supported");
        }
        if (owner.isEmpty() || session.changingProject)
            throw new IllegalStateException("Open a project before downloading");
        if (session.projects().stream().noneMatch(project -> project.id().equals(owner)))
            throw new IllegalStateException(context.getString(R.string.download_project_missing));
        for (Job existing : active.values())
            if (existing.owner.equals(owner)
                    && sameResource(URI.create(existing.info.url()), URI.create(info.url())))
                return existing.item.id();
        String id = UUID.randomUUID().toString();
        String name = DownloadNames.guess(info.url(), info.disposition());
        var item =
                new DownloadStore.Item(
                        id,
                        info.url(),
                        name,
                        mime(info.mime()),
                        "Queued",
                        0,
                        info.length(),
                        System.currentTimeMillis(),
                        "",
                        owner,
                        "");
        Job job = new Job(item, info);
        try {
            store.create(item);
        } catch (RuntimeException error) {
            StorageGuard.report(error);
            throw error;
        }
        active.put(id, job);
        reload();
        scheduleProgress();
        if (job.reuseBrowser) session.registerDownload(owner, info.url(), info.since());
        try {
            DownloadService.start(context);
            job.future = workers.submit(() -> run(job));
        } catch (Exception e) {
            active.remove(id);
            scheduleProgress();
            job.item = state(job, "Failed", "Cannot start download: " + e.getMessage(), "");
            saveState(job.item);
            terminal(job.item);
            reload();
        }
        return id;
    }

    void retry(String id) {
        var item = store.get(id);
        if (item == null || item.active() || item.state().equals("Completed")) return;
        String agent = new BrowserPreferences(context).userAgent();
        if (agent.isEmpty()) agent = android.webkit.WebSettings.getDefaultUserAgent(context);
        String replacement =
                start(
                        new Info(
                                item.url(),
                                agent,
                                "attachment; filename=\"" + item.name().replace("\"", "") + "\"",
                                item.mime(),
                                -1,
                                CookieManager.getInstance().getCookie(item.url()),
                                System.currentTimeMillis()),
                        item.project());
        if (!replacement.equals(id)) {
            context.getSystemService(android.app.NotificationManager.class)
                    .cancel("download:" + id, 3);
            store.delete(id);
            file(id).delete();
            part(id).delete();
            reload();
        }
    }

    private void run(Job job) {
        String exchange = "";
        Exchange reused = null;
        try {
            check(job);
            job.phase = "Connecting";
            progress(job);
            reused =
                    job.reuseBrowser
                            ? session.recentDownload(job.owner, job.info.url(), job.info.since())
                                    .get(20, TimeUnit.SECONDS)
                            : null;
            check(job);
            long waitUntil = System.currentTimeMillis() + 120_000;
            while (reused != null
                    && reused.response() == null
                    && Set.of("Pending", "In progress").contains(reused.state())
                    && System.currentTimeMillis() < waitUntil) {
                Thread.sleep(150);
                check(job);
                reused = session.exchange(job.owner, reused.id()).get(20, TimeUnit.SECONDS);
            }
            if (reused != null
                    && reused.response() == null
                    && Set.of("Pending", "In progress").contains(reused.state()))
                throw new IOException(
                        "Waiting for the browser request timed out. Forward it in Intercept and retry.");
            if (reused != null && reused.response() != null && reused.response().status() >= 400)
                throw new IOException("Download failed: HTTP " + reused.response().status());
            if (reused != null) session.downloadHandoff(job.owner, reused);
            Response response;
            if (reused != null && completeCapture(reused)) {
                response = reused.response();
                exchange = reused.id();
            } else {
                if (reused != null && !reused.request().method().equals("GET"))
                    throw new IOException(
                            "The original response is incomplete. Resubmit the form to download it again.");
                var headers = new ArrayList<Header>();
                if (reused != null)
                    for (Header h : reused.request().headers())
                        if (!Set.of(
                                        "range",
                                        "if-range",
                                        "if-none-match",
                                        "if-modified-since",
                                        "host",
                                        "content-length",
                                        "content-encoding",
                                        "accept-encoding",
                                        "connection",
                                        "transfer-encoding")
                                .contains(h.name().toLowerCase(Locale.ROOT))) headers.add(h);
                set(headers, "User-Agent", job.info.agent());
                set(headers, "Cookie", job.info.cookie());
                set(headers, "Accept-Encoding", "identity");
                URI destination = uri(job.info.url());
                DownloadCookies cookies =
                        new DownloadCookies(destination, header(headers, "Cookie"));
                Set<String> seen = new HashSet<>();
                response = null;
                try (HttpTransport transport = new HttpTransport()) {
                    job.transport = transport;
                    check(job);
                    for (int redirects = 0; redirects <= 10; redirects++) {
                        check(job);
                        if (!seen.add(destination.toString()))
                            throw new IOException("Download redirect loop");
                        Request request =
                                new Request("GET", destination, List.copyOf(headers), new byte[0]);
                        String id = UUID.randomUUID().toString();
                        long started = System.currentTimeMillis();
                        session.downloadCapture(
                                job.owner,
                                new Exchange(
                                        id,
                                        started,
                                        "Download",
                                        request,
                                        null,
                                        "In progress",
                                        0,
                                        ""));
                        try {
                            response =
                                    transport.executeDownload(
                                            request,
                                            (received, total) -> {
                                                check(job);
                                                job.phase = "Downloading";
                                                job.received.set(received);
                                                job.total.set(total);
                                            });
                            session.downloadCapture(
                                    job.owner,
                                    new Exchange(
                                            id,
                                            started,
                                            "Download",
                                            NettyMessages.normalized(request, response.protocol()),
                                            response,
                                            "Completed",
                                            System.currentTimeMillis() - started,
                                            ""));
                            exchange = id;
                        } catch (Exception e) {
                            session.downloadCapture(
                                    job.owner,
                                    new Exchange(
                                            id,
                                            started,
                                            "Download",
                                            HttpTransport.sentOnFailure(request, e),
                                            HttpTransport.partialResponse(e),
                                            job.canceled ? "Canceled" : "Error",
                                            System.currentTimeMillis() - started,
                                            message(e)));
                            throw e;
                        }
                        if (response.status() >= 300
                                && response.status() < 400
                                && !header(response.headers(), "Location").isBlank()) {
                            URI next =
                                    HttpRedirect.resolve(
                                            destination, header(response.headers(), "Location"));
                            cookies.receive(destination, response.headers());
                            if (!sameOrigin(destination, next)) {
                                headers.removeIf(
                                        h ->
                                                Set.of("authorization", "cookie", "referer")
                                                        .contains(
                                                                h.name().toLowerCase(Locale.ROOT)));
                            }
                            set(headers, "Cookie", cookies.header(next));
                            destination = next;
                            response = null;
                            continue;
                        }
                        break;
                    }
                }
                if (response == null) throw new IOException("Too many download redirects");
            }
            check(job);
            if (response.status() < 200 || response.status() >= 300)
                throw new IOException("Download failed: HTTP " + response.status());
            if (!complete(response))
                throw new IOException(
                        "Server returned an incomplete byte range; retry the download");
            String disposition = header(response.headers(), "Content-Disposition");
            if (disposition.isBlank()) disposition = job.info.disposition();
            String contentType = header(response.headers(), "Content-Type");
            String name = DownloadNames.guess(job.info.url(), disposition);
            synchronized (job) {
                job.item =
                        new DownloadStore.Item(
                                job.item.id(),
                                job.item.url(),
                                name,
                                mime(contentType.isBlank() ? job.item.mime() : contentType),
                                job.item.state(),
                                job.item.received(),
                                job.item.total(),
                                job.item.created(),
                                "",
                                job.owner,
                                exchange);
            }
            job.phase = "Saving";
            job.total.set(
                    header(response.headers(), "Content-Encoding").isBlank()
                            ? response.content().length()
                            : -1);
            job.received.set(0);
            progress(job);
            try (InputStream input =
                            BodyContent.decodedStream(
                                    response.content().open(), response.headers());
                    FileOutputStream output = new FileOutputStream(part(job.item.id()))) {
                byte[] buffer = new byte[64 * 1024];
                int size;
                while ((size = input.read(buffer)) != -1) {
                    check(job);
                    output.write(buffer, 0, size);
                    job.received.addAndGet(size);
                }
                output.getFD().sync();
            }
            job.total.set(job.received.get());
            synchronized (job) {
                check(job);
                Files.move(
                        part(job.item.id()).toPath(),
                        file(job.item.id()).toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
                job.item = state(job, "Completed", "", exchange);
                saveState(job.item);
                terminal(job.item);
            }
        } catch (Exception error) {
            if (job.storageStopped || StorageGuard.report(error))
                error = new StorageGuard.Unavailable();
            synchronized (job) {
                part(job.item.id()).delete();
                job.item =
                        state(
                                job,
                                job.interrupted
                                        ? "Interrupted"
                                        : job.canceled ? "Canceled" : "Failed",
                                job.canceled && !job.interrupted ? "" : message(error),
                                exchange);
                saveState(job.item);
                if (!job.canceled) terminal(job.item);
            }
        } finally {
            job.transport = null;
            active.remove(job.item.id(), job);
            scheduleProgress();
            reload();
        }
    }

    private void progress(Job job) {
        synchronized (job) {
            if (job.canceled
                    || !active.containsKey(job.item.id())
                    || job.item.state().equals("Completed")) return;
            var updated = state(job, job.phase, "", job.item.exchange());
            if (!updated.equals(job.item)) {
                job.item = updated;
                saveState(updated);
                reload();
            }
        }
    }

    private DownloadStore.Item state(Job job, String state, String error, String exchange) {
        var i = job.item;
        return new DownloadStore.Item(
                i.id(),
                i.url(),
                i.name(),
                i.mime(),
                state,
                job.received.get(),
                job.total.get(),
                i.created(),
                error,
                i.project(),
                exchange);
    }

    private void check(Job job) throws IOException {
        if (job.storageStopped) throw new StorageGuard.Unavailable();
        StorageGuard.requireWritable();
        if (job.canceled || Thread.currentThread().isInterrupted())
            throw new InterruptedIOException(
                    job.interrupted
                            ? "Download interrupted. Retry to start again."
                            : "Download canceled");
    }

    void cancel(String id) {
        cancel(id, false);
    }

    private void cancel(String id, boolean interrupted) {
        Job job = active.get(id);
        if (job == null) return;
        synchronized (job) {
            if (job.item.state().equals("Completed")) return;
            job.canceled = true;
            job.interrupted = interrupted;
            job.item =
                    state(
                            job,
                            interrupted ? "Interrupted" : "Canceled",
                            interrupted ? "Download interrupted. Retry to start again." : "",
                            job.item.exchange());
            saveState(job.item);
            if (job.future != null) job.future.cancel(true);
            workers.purge();
            part(id).delete();
        }
        active.remove(id, job);
        scheduleProgress();
        reload();
    }

    void cancelAll() {
        for (String id : List.copyOf(active.keySet())) cancel(id);
    }

    void interruptAll() {
        for (String id : List.copyOf(active.keySet())) cancel(id, true);
    }

    void delete(String id) {
        cancel(id);
        context.getSystemService(android.app.NotificationManager.class).cancel("download:" + id, 3);
        store.delete(id);
        file(id).delete();
        part(id).delete();
        reload();
    }

    private void terminal(DownloadStore.Item item) {
        try {
            var manager = context.getSystemService(android.app.NotificationManager.class);
            manager.createNotificationChannel(
                    new android.app.NotificationChannel(
                            "downloads",
                            "Downloads",
                            android.app.NotificationManager.IMPORTANCE_LOW));
            var open =
                    android.app.PendingIntent.getActivity(
                            context,
                            item.id().hashCode(),
                            AppNavigation.open(context).putExtra("open_downloads", true),
                            android.app.PendingIntent.FLAG_UPDATE_CURRENT
                                    | android.app.PendingIntent.FLAG_IMMUTABLE);
            AppLock lock = AppLock.get(context);
            synchronized (lock) {
                var notice =
                        new androidx.core.app.NotificationCompat.Builder(context, "downloads")
                                .setSmallIcon(R.drawable.ic_download)
                                .setVisibility(
                                        androidx.core.app.NotificationCompat.VISIBILITY_PRIVATE)
                                .setContentTitle(lock.enabled() ? "Downloads" : item.name())
                                .setContentText(
                                        item.state().equals("Completed")
                                                ? "Download complete · Tap to open Downloads"
                                                : "Download failed · Tap to open Downloads")
                                .setAutoCancel(true)
                                .setContentIntent(open)
                                .build();
                manager.notify("download:" + item.id(), 3, notice);
            }
        } catch (SecurityException ignored) {
            /* The in-app list remains available when notifications are denied. */
        }
    }

    private File part(String id) {
        return new File(directory, safeId(id) + ".part");
    }

    File file(String id) {
        return new File(directory, safeId(id) + ".download");
    }

    private String safeId(String id) {
        return UUID.fromString(id).toString();
    }

    android.net.Uri uriFor(DownloadStore.Item item) throws IOException {
        if (!item.state().equals("Completed") || !file(item.id()).isFile())
            throw new IOException("Downloaded file is no longer available");
        return FileProvider.getUriForFile(
                context, BuildConfig.APPLICATION_ID + ".downloads", file(item.id()), item.name());
    }

    void copy(String id, OutputStream output) throws IOException {
        var item = store.get(id);
        if (item == null || !item.state().equals("Completed"))
            throw new IOException("Downloaded file is no longer available");
        try (InputStream input = new FileInputStream(file(id))) {
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = input.read(buffer)) != -1) output.write(buffer, 0, n);
        }
    }

    static boolean completeCapture(Exchange exchange) {
        return exchange != null
                && !Set.of("Error", "Interrupted", "Canceled").contains(exchange.state())
                && complete(exchange.response());
    }

    static boolean complete(Response response) {
        if (response == null || !response.content().omission().isEmpty()) return false;
        if (response.status() >= 200 && response.status() < 300 && response.status() != 206)
            return true;
        if (response.status() != 206) return false;
        var match =
                java.util.regex.Pattern.compile(
                                "bytes 0-(\\d+)/(\\d+)", java.util.regex.Pattern.CASE_INSENSITIVE)
                        .matcher(header(response.headers(), "Content-Range").trim());
        if (!match.matches()) return false;
        try {
            return Long.parseLong(match.group(1)) + 1 == Long.parseLong(match.group(2))
                    && response.content().length() == Long.parseLong(match.group(2));
        } catch (NumberFormatException e) {
            return false;
        }
    }

    static boolean sameResource(URI a, URI b) {
        return sameOrigin(a, b)
                && Objects.equals(a.getRawPath(), b.getRawPath())
                && Objects.equals(a.getRawQuery(), b.getRawQuery());
    }

    private static boolean sameOrigin(URI a, URI b) {
        return a.getScheme().equalsIgnoreCase(b.getScheme())
                && a.getHost().equalsIgnoreCase(b.getHost())
                && port(a) == port(b);
    }

    private static int port(URI u) {
        return u.getPort() < 0 ? (u.getScheme().equalsIgnoreCase("https") ? 443 : 80) : u.getPort();
    }

    private static void set(List<Header> headers, String name, String value) {
        headers.removeIf(h -> h.name().equalsIgnoreCase(name));
        if (value != null && !value.isBlank()) headers.add(new Header(name, value));
    }

    private static String mime(String value) {
        if (value == null || value.isBlank()) return "application/octet-stream";
        String type = value.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        return type.matches("[a-z0-9!#$&^_.+-]+/[a-z0-9!#$&^_.+-]+")
                ? type
                : "application/octet-stream";
    }

    private static String message(Throwable error) {
        while (error.getCause() != null
                && (error instanceof ExecutionException || error instanceof CompletionException))
            error = error.getCause();
        return error.getMessage() == null ? "Download failed" : error.getMessage();
    }
}

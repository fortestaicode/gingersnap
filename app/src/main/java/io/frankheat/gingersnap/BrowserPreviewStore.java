package io.frankheat.gingersnap;

import android.content.Context;
import android.graphics.*;
import android.os.*;
import android.util.AtomicFile;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Small, disposable private cache. Keys include project, tab and URL; page addresses never appear in filenames. */
final class BrowserPreviewStore {
    static final int WIDTH = 320, MAX_HEIGHT = 640, MAX_FILES = 64;
    static final long MAX_BYTES = 8L * 1024 * 1024;
    private final File directory;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor io =
            new ThreadPoolExecutor(
                    1,
                    1,
                    30,
                    TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(32),
                    r -> {
                        Thread t = new Thread(r, "gingersnap-tab-previews");
                        t.setDaemon(true);
                        return t;
                    });
    private final LinkedHashMap<String, Bitmap> memory = new LinkedHashMap<>(24, .75f, true);
    private final Map<String, Long> revisions = new HashMap<>();
    private long epoch, memoryBytes;
    private final ConcurrentLinkedQueue<Runnable> maintenance = new ConcurrentLinkedQueue<>();

    BrowserPreviewStore(Context context) {
        this(new File(context.getCacheDir(), "browser_previews"));
    }

    BrowserPreviewStore(File directory) {
        this.directory = directory;
        io.allowCoreThreadTimeOut(true);
    }

    private static String hash(String value) {
        try {
            byte[] digest =
                    MessageDigest.getInstance("SHA-256")
                            .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(24);
            for (int i = 0; i < 12; i++) {
                hex.append(Character.forDigit((digest[i] >>> 4) & 15, 16));
                hex.append(Character.forDigit(digest[i] & 15, 16));
            }
            return hex.toString();
        } catch (Exception error) {
            throw new IllegalStateException(error);
        }
    }

    private static String prefix(String owner, String tab) {
        return hash(owner) + "-" + hash(tab) + "-";
    }

    private static String key(String owner, String tab, String url) {
        return prefix(owner, tab) + hash(url);
    }

    private synchronized long version(String owner) {
        return (epoch << 32) ^ revisions.getOrDefault(owner, 0L);
    }

    private synchronized void remember(String key, Bitmap bitmap) {
        Bitmap previous = memory.put(key, bitmap);
        if (previous != null) memoryBytes -= previous.getAllocationByteCount();
        memoryBytes += bitmap.getAllocationByteCount();
        while (memory.size() > 24 || memoryBytes > 4L * 1024 * 1024) {
            String oldest = memory.keySet().iterator().next();
            memoryBytes -= memory.remove(oldest).getAllocationByteCount();
        }
    }

    private synchronized void forget(String prefix) {
        var iterator = memory.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            if (entry.getKey().startsWith(prefix)) {
                memoryBytes -= entry.getValue().getAllocationByteCount();
                iterator.remove();
            }
        }
    }

    void load(String owner, String tab, String url, Consumer<Bitmap> callback) {
        String key = key(owner, tab, url);
        long version = version(owner);
        Bitmap found;
        synchronized (this) {
            found = memory.get(key);
        }
        if (found != null) {
            callback.accept(found);
            return;
        }
        enqueue(
                () -> {
                    Bitmap bitmap = null;
                    File file = new File(directory, key + ".jpg");
                    if (file.isFile() && file.length() <= 512 * 1024) {
                        BitmapFactory.Options options = new BitmapFactory.Options();
                        options.inJustDecodeBounds = true;
                        BitmapFactory.decodeFile(file.getPath(), options);
                        if (options.outWidth == WIDTH
                                && options.outHeight > 0
                                && options.outHeight <= MAX_HEIGHT) {
                            options.inJustDecodeBounds = false;
                            options.inPreferredConfig = Bitmap.Config.RGB_565;
                            bitmap = BitmapFactory.decodeFile(file.getPath(), options);
                        }
                    }
                    if (bitmap != null) file.setLastModified(System.currentTimeMillis());
                    Bitmap result = bitmap;
                    main.post(
                            () -> {
                                if (version != version(owner)) return;
                                if (result != null) {
                                    remember(key, result);
                                }
                                callback.accept(result);
                            });
                });
    }

    void save(String owner, String tab, String url, Bitmap bitmap) {
        String key = key(owner, tab, url), prefix = prefix(owner, tab);
        long version = version(owner);
        remember(key, bitmap);
        enqueue(
                () -> {
                    if (version != version(owner) || StorageGuard.paused()) return;
                    if (!directory.isDirectory() && !directory.mkdirs()) return;
                    AtomicFile file = new AtomicFile(new File(directory, key + ".jpg"));
                    FileOutputStream out = null;
                    try {
                        out = file.startWrite();
                        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 75, out))
                            throw new IOException("Cannot encode tab preview");
                        file.finishWrite(out);
                        out = null;
                        prune(prefix, key + ".jpg");
                    } catch (Exception error) {
                        if (out != null) file.failWrite(out);
                        StorageGuard.report(error);
                    }
                });
    }

    void remove(String owner, String tab) {
        String prefix = prefix(owner, tab);
        forget(prefix);
        maintain(() -> removeFiles(prefix));
    }

    void clearProject(String owner) {
        String prefix = hash(owner) + "-";
        synchronized (this) {
            revisions.merge(owner, 1L, Long::sum);
            forget(prefix);
        }
        maintain(() -> removeFiles(prefix));
    }

    void clearAll() {
        synchronized (this) {
            epoch++;
            memory.clear();
            memoryBytes = 0;
        }
        maintain(() -> removeFiles(""));
    }

    synchronized void trimMemory() {
        memory.clear();
        memoryBytes = 0;
    }

    private void drainMaintenance() {
        Runnable task;
        while ((task = maintenance.poll()) != null) task.run();
    }

    private void maintain(Runnable action) {
        maintenance.add(action);
        enqueue(() -> {});
    }

    private void enqueue(Runnable action) {
        try {
            io.execute(
                    () -> {
                        try {
                            drainMaintenance();
                            action.run();
                        } finally {
                            drainMaintenance();
                        }
                    });
        } catch (RejectedExecutionException ignored) {
            /* Preview misses are harmless; never block navigation or retain unbounded bitmaps. */
        }
    }

    private void removeFiles(String prefix) {
        File[] files = directory.listFiles();
        if (files != null)
            for (File file : files) if (file.getName().startsWith(prefix)) file.delete();
    }

    private void prune(String prefix, String keep) {
        File[] files = directory.listFiles();
        if (files == null) return;
        Arrays.sort(
                files,
                Comparator.comparing((File file) -> !file.getName().equals(keep))
                        .thenComparing(Comparator.comparingLong(File::lastModified).reversed()));
        long bytes = 0;
        int count = 0;
        for (File file : files) {
            if (file.getName().startsWith(prefix) && !file.getName().equals(keep)) {
                file.delete();
                continue;
            }
            bytes += file.length();
            count++;
            if (count > MAX_FILES || bytes > MAX_BYTES) file.delete();
        }
    }
}

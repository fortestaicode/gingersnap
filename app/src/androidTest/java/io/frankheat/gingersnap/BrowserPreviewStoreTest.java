package io.frankheat.gingersnap;

import android.graphics.*;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class BrowserPreviewStoreTest {
    private BrowserPreviewStore store;
    private File directory;

    @Before
    public void setup() {
        directory =
                new File(
                        InstrumentationRegistry.getInstrumentation()
                                .getTargetContext()
                                .getCacheDir(),
                        "preview-test-" + UUID.randomUUID());
        store = new BrowserPreviewStore(directory);
    }

    private ThreadPoolExecutor worker() throws Exception {
        var field = BrowserPreviewStore.class.getDeclaredField("io");
        field.setAccessible(true);
        return (ThreadPoolExecutor) field.get(store);
    }

    @After
    public void cleanup() throws Exception {
        var worker = worker();
        worker.shutdown();
        assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS));
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        if (directory.exists())
            try (var paths = Files.walk(directory.toPath())) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toList())
                    Files.deleteIfExists(path);
            }
    }

    private Bitmap image(int color) {
        Bitmap bitmap = Bitmap.createBitmap(320, 400, Bitmap.Config.RGB_565);
        bitmap.eraseColor(color);
        return bitmap;
    }

    private Bitmap load(String owner, String tab, String url) throws Exception {
        store.trimMemory();
        AtomicReference<Bitmap> bitmap = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        store.load(
                owner,
                tab,
                url,
                value -> {
                    bitmap.set(value);
                    done.countDown();
                });
        assertTrue(done.await(5, TimeUnit.SECONDS));
        return bitmap.get();
    }

    @Test
    public void diskCacheIsBoundToTheExactProjectTabAndUrl() throws Exception {
        store.save("one", "tab", "https://a.example/", image(Color.RED));
        assertNotNull(load("one", "tab", "https://a.example/"));
        assertNull(load("two", "tab", "https://a.example/"));
        assertNull(load("one", "different-tab", "https://a.example/"));
        assertNull(load("one", "tab", "https://a.example/other"));
        store.save("one", "tab", "https://b.example/", image(Color.BLUE));
        assertNotNull(load("one", "tab", "https://b.example/"));
        assertNull(load("one", "tab", "https://a.example/"));
        assertEquals(1, Objects.requireNonNull(directory.list()).length);
    }

    @Test
    public void clearInvalidatesQueuedWritesAndCannotRestoreOldImages() throws Exception {
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        var worker = worker();
        worker.execute(
                () -> {
                    entered.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                });
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        try {
            store.save("one", "tab", "https://a.example/", image(Color.RED));
            store.clearProject("one");
        } finally {
            release.countDown();
        }
        assertNull(load("one", "tab", "https://a.example/"));
        store.save("one", "tab", "https://a.example/", image(Color.BLUE));
        assertNotNull(load("one", "tab", "https://a.example/"));
        store.clearAll();
        assertNull(load("one", "tab", "https://a.example/"));
    }

    @Test
    public void previewCountAndDiskUsageStayBounded() throws Exception {
        Bitmap bitmap = image(Color.GREEN);
        for (int i = 0; i < 80; i++) {
            store.save("one", "tab-" + i, "https://a.example/" + i, bitmap);
            assertNotNull(load("one", "tab-" + i, "https://a.example/" + i));
        }
        File[] files = Objects.requireNonNull(directory.listFiles());
        assertTrue(files.length <= BrowserPreviewStore.MAX_FILES);
        assertTrue(
                Arrays.stream(files).mapToLong(File::length).sum()
                        <= BrowserPreviewStore.MAX_BYTES);
    }

    @Test
    public void malformedDimensionsAreRejectedBeforeAllocatingAnImage() throws Exception {
        store.save("one", "tab", "https://a.example/", image(Color.RED));
        assertNotNull(load("one", "tab", "https://a.example/"));
        File file = Objects.requireNonNull(directory.listFiles())[0];
        Bitmap malformed = Bitmap.createBitmap(320, 641, Bitmap.Config.RGB_565);
        try (var out = new FileOutputStream(file)) {
            malformed.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
        malformed.recycle();
        assertNull(load("one", "tab", "https://a.example/"));
    }
}

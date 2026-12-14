package io.frankheat.gingersnap;

import android.content.Context;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import java.util.zip.GZIPOutputStream;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;

/** Real transfers through the app's bounded queue, isolated from user projects and downloads. */
@RunWith(AndroidJUnit4.class)
public class DownloadLoadFlowTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();
    private Context context;
    private Session session;
    private DownloadController downloads;
    private ActivityScenario<MainActivity> scenario;
    private ServerSocket origin;
    private final ExecutorService io = Executors.newCachedThreadPool();
    private final Set<String> ids = ConcurrentHashMap.newKeySet();
    private final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
    private final AtomicInteger connections = new AtomicInteger();
    private final AtomicReference<Throwable> failure = new AtomicReference<>();

    interface Serve {
        void serve(Socket socket, Head head) throws Exception;
    }

    @Before
    public void setup() throws Exception {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        session = Session.get(context);
        downloads = DownloadController.get(context);
        Assume.assumeTrue("Do not disturb existing transfers", downloads.activeCount() == 0);
        scenario = ActivityScenario.launch(MainActivity.class);
        session.changeProxyEnabled(false).get(10, TimeUnit.SECONDS);
        origin = new ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"));
    }

    @After
    public void cleanup() throws Exception {
        for (String id : ids) downloads.cancel(id);
        if (origin != null) origin.close();
        for (Socket socket : sockets) socket.close();
        io.shutdownNow();
        io.awaitTermination(5, TimeUnit.SECONDS);
        if (downloads != null) {
            await(
                    () ->
                            ids.stream()
                                    .noneMatch(
                                            id -> {
                                                var item = downloads.store.get(id);
                                                return item != null && item.active();
                                            }));
            for (String id : ids) downloads.delete(id);
        }
        if (scenario != null) scenario.close();
    }

    private void serve(Serve handler) {
        io.submit(
                () -> {
                    while (!origin.isClosed())
                        try {
                            Socket socket = origin.accept();
                            sockets.add(socket);
                            connections.incrementAndGet();
                            io.submit(
                                    () -> {
                                        try (socket) {
                                            socket.setSoTimeout(15000);
                                            handler.serve(
                                                    socket, readHead(socket.getInputStream()));
                                        } catch (Throwable error) {
                                            if (!origin.isClosed()
                                                    && !(error instanceof SocketException))
                                                failure.compareAndSet(null, error);
                                        } finally {
                                            sockets.remove(socket);
                                        }
                                    });
                        } catch (IOException closed) {
                            if (!origin.isClosed()) failure.compareAndSet(null, closed);
                        }
                });
    }

    private String start(String path) {
        AtomicReference<String> id = new AtomicReference<>();
        scenario.onActivity(
                a ->
                        id.set(
                                downloads.start(
                                        new DownloadController.Info(
                                                "http://127.0.0.1:" + origin.getLocalPort() + path,
                                                "Download audit",
                                                "",
                                                "application/octet-stream",
                                                -1,
                                                ""))));
        ids.add(id.get());
        return id.get();
    }

    private void await(BooleanSupplier ready) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
        while (System.nanoTime() < end) {
            if (ready.getAsBoolean()) return;
            if (failure.get() != null) throw new AssertionError("Fixture failed", failure.get());
            Thread.sleep(20);
        }
        throw new AssertionError("Timed out: " + downloads.items());
    }

    private DownloadStore.Item finished(String id) throws Exception {
        await(
                () -> {
                    var item = downloads.store.get(id);
                    return item != null && !item.active();
                });
        return downloads.store.get(id);
    }

    private void assertFiles(String id, boolean complete) {
        assertEquals(complete, downloads.file(id).isFile());
        assertFalse(new File(downloads.file(id).getParentFile(), id + ".part").exists());
    }

    private static void raw(Socket socket, String headers, byte[] body) throws IOException {
        var out = socket.getOutputStream();
        out.write(
                ("HTTP/1.1 " + headers + "\r\nConnection: close\r\n\r\n")
                        .getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }

    @Test
    public void repeatedMixedTransfersValidateBytesAndRejectTruncatedOrInvalidContent()
            throws Exception {
        byte[] body = new byte[512 * 1024];
        new Random(19).nextBytes(body);
        ByteArrayOutputStream zipped = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(zipped)) {
            gzip.write(body);
        }
        byte[] compressed = zipped.toByteArray();
        serve(
                (socket, head) -> {
                    String path = head.line().split(" ")[1];
                    String type = path.substring(1, path.indexOf('/', 1));
                    switch (type) {
                        case "empty" -> raw(socket, "200 OK\r\nContent-Length: 0", new byte[0]);
                        case "close" -> raw(socket, "200 OK", body);
                        case "bad-chunk" ->
                                raw(
                                        socket,
                                        "200 OK\r\nTransfer-Encoding: chunked",
                                        "100\r\nshort".getBytes(StandardCharsets.US_ASCII));
                        case "gzip" ->
                                raw(
                                        socket,
                                        "200 OK\r\nContent-Encoding: gzip\r\nContent-Length: "
                                                + compressed.length,
                                        compressed);
                        case "bad-gzip" ->
                                raw(
                                        socket,
                                        "200 OK\r\nContent-Encoding: gzip\r\nContent-Length: "
                                                + (compressed.length - 8),
                                        Arrays.copyOf(compressed, compressed.length - 8));
                        case "short" ->
                                raw(
                                        socket,
                                        "200 OK\r\nContent-Length: " + (body.length + 123),
                                        body);
                        case "range" ->
                                raw(
                                        socket,
                                        "206 Partial Content\r\nContent-Range: bytes 0-9/100\r\nContent-Length: 10",
                                        Arrays.copyOf(body, 10));
                        case "loop" ->
                                raw(
                                        socket,
                                        "302 Found\r\nLocation: " + path + "\r\nContent-Length: 0",
                                        new byte[0]);
                        case "chunked" -> {
                            var out = socket.getOutputStream();
                            out.write(
                                    "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n"
                                            .getBytes(StandardCharsets.US_ASCII));
                            for (int p = 0; p < body.length; p += 8192) {
                                int n = Math.min(8192, body.length - p);
                                out.write(
                                        (Integer.toHexString(n) + "\r\n")
                                                .getBytes(StandardCharsets.US_ASCII));
                                out.write(body, p, n);
                                out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
                            }
                            out.write(
                                    "0\r\nX-Fixture: done\r\n\r\n"
                                            .getBytes(StandardCharsets.US_ASCII));
                            out.flush();
                        }
                        default -> throw new AssertionError(type);
                    }
                });
        long started = System.nanoTime();
        List<String> types =
                List.of(
                        "gzip",
                        "bad-gzip",
                        "short",
                        "range",
                        "loop",
                        "chunked",
                        "empty",
                        "close",
                        "bad-chunk");
        for (int round = 0; round < 4; round++) {
            Map<String, String> batch = new LinkedHashMap<>();
            for (String type : types) batch.put(start("/" + type + "/" + round), type);
            for (var entry : batch.entrySet()) {
                String id = entry.getKey();
                var item = finished(id);
                boolean valid =
                        Set.of("gzip", "chunked", "empty", "close").contains(entry.getValue());
                assertEquals(item.error(), valid ? "Completed" : "Failed", item.state());
                await(() -> !new File(downloads.file(id).getParentFile(), id + ".part").exists());
                assertFiles(id, valid);
                if (valid) {
                    byte[] expected = entry.getValue().equals("empty") ? new byte[0] : body;
                    assertEquals(expected.length, item.received());
                    assertEquals(expected.length, item.total());
                    assertArrayEquals(expected, Files.readAllBytes(downloads.file(id).toPath()));
                } else assertFalse(item.error().isBlank());
            }
            await(() -> downloads.activeCount() == 0);
        }
        assertEquals(36, connections.get());
        android.util.Log.i(
                "DownloadAudit",
                "DOWNLOAD_MIXED transfers=36 durationMs="
                        + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
    }

    @Test
    public void saturatedQueueAndRapidRetriesReleaseNetworkAndKeepEveryFileConsistent()
            throws Exception {
        AtomicInteger closed = new AtomicInteger();
        serve(
                (socket, head) -> {
                    raw(socket, "200 OK\r\nContent-Length: 100000000", new byte[8192]);
                    try {
                        while (socket.getInputStream().read() != -1) {}
                    } finally {
                        closed.incrementAndGet();
                    }
                });
        String first = start("/blocked/0"), second = start("/blocked/1");
        await(() -> connections.get() == 2);
        List<String> queued = new ArrayList<>();
        for (int i = 0; i < 8; i++) queued.add(start("/queued/" + i));
        String overflow = start("/overflow");
        assertEquals("Failed", finished(overflow).state());
        assertFiles(overflow, false);
        for (int i = 0; i < 20; i++) {
            String old = queued.remove(0), address = downloads.store.get(old).url();
            downloads.cancel(old);
            assertEquals("Canceled", finished(old).state());
            AtomicReference<String> replacement = new AtomicReference<>();
            scenario.onActivity(
                    a -> {
                        downloads.retry(old);
                        replacement.set(
                                downloads.items().stream()
                                        .filter(item -> item.url().equals(address))
                                        .map(DownloadStore.Item::id)
                                        .findFirst()
                                        .orElse(null));
                    });
            // Find the replacement by URL; it must occupy the freed queue slot, not be rejected.
            String next = replacement.get();
            assertNotNull(next);
            ids.add(next);
            assertNull(downloads.store.get(old));
            assertEquals("Queued", downloads.store.get(next).state());
            queued.add(next);
        }
        long cancel = System.nanoTime();
        for (String id : queued) downloads.cancel(id);
        downloads.cancel(first);
        downloads.cancel(second);
        await(() -> closed.get() == 2);
        await(() -> downloads.activeCount() == 0);
        for (String id : ids)
            if (downloads.store.get(id) != null) {
                assertFalse(downloads.store.get(id).active());
                assertFiles(id, false);
            }
        assertEquals(2, connections.get());
        android.util.Log.i(
                "DownloadAudit",
                "DOWNLOAD_CANCEL releaseMs="
                        + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - cancel));
    }

    @Test
    public void repeatedInflightCancelAndRetryKeepsFilesResourcesAndUiHealthy() throws Exception {
        byte[] body = new byte[1024 * 1024];
        new Random(31).nextBytes(body);
        ConcurrentMap<String, AtomicInteger> attempts = new ConcurrentHashMap<>();
        AtomicInteger closed = new AtomicInteger();
        serve(
                (socket, head) -> {
                    String path = head.line().split(" ")[1];
                    int attempt =
                            attempts.computeIfAbsent(path, key -> new AtomicInteger())
                                    .incrementAndGet();
                    if (attempt == 1) {
                        raw(socket, "200 OK\r\nContent-Length: 100000000", new byte[8192]);
                        try {
                            while (socket.getInputStream().read() != -1) {}
                        } finally {
                            closed.incrementAndGet();
                        }
                    } else {
                        assertEquals(2, attempt);
                        raw(socket, "200 OK\r\nContent-Length: " + body.length, body);
                    }
                });
        var main = new android.os.Handler(android.os.Looper.getMainLooper());
        List<Long> latency = new CopyOnWriteArrayList<>();
        var sampling = Executors.newSingleThreadScheduledExecutor();
        var sampler =
                sampling.scheduleWithFixedDelay(
                        () -> {
                            long sent = System.nanoTime();
                            main.post(
                                    () ->
                                            latency.add(
                                                    TimeUnit.NANOSECONDS.toMillis(
                                                            System.nanoTime() - sent)));
                        },
                        0,
                        25,
                        TimeUnit.MILLISECONDS);
        long heap = 0;
        int descriptors = 0;
        try {
            for (int i = 0; i < 12; i++) {
                String path = "/retry/" + i, old = start(path);
                await(() -> downloads.store.get(old).received() > 0);
                downloads.cancel(old);
                AtomicReference<String> replacement = new AtomicReference<>();
                scenario.onActivity(
                        a -> {
                            downloads.retry(old);
                            replacement.set(
                                    downloads.items().stream()
                                            .filter(item -> item.url().endsWith(path))
                                            .map(DownloadStore.Item::id)
                                            .findFirst()
                                            .orElse(null));
                        });
                String next = replacement.get();
                assertNotNull(next);
                ids.add(next);
                assertEquals("Completed", finished(next).state());
                assertNull(downloads.store.get(old));
                await(() -> closed.get() >= attempts.size());
                assertFiles(old, false);
                assertFiles(next, true);
                assertArrayEquals(body, Files.readAllBytes(downloads.file(next).toPath()));
                downloads.delete(next);
                await(() -> sockets.isEmpty() && downloads.activeCount() == 0);
                if (i == 1) {
                    System.gc();
                    Thread.sleep(100);
                    heap = usedHeap();
                    descriptors = fdCount();
                }
            }
            System.gc();
            Thread.sleep(200);
            long growth = usedHeap() - heap;
            int descriptorsAfter = fdCount();
            assertEquals(24, connections.get());
            assertEquals(12, closed.get());
            assertEquals(12, attempts.size());
            for (var count : attempts.values()) assertEquals(2, count.get());
            List<Long> measured = new ArrayList<>(latency);
            Collections.sort(measured);
            assertFalse(measured.isEmpty());
            long p95 = measured.get((measured.size() - 1) * 95 / 100);
            android.util.Log.i(
                    "DownloadAudit",
                    "DOWNLOAD_RETRY cycles=12 heapDelta="
                            + growth
                            + " fdBefore="
                            + descriptors
                            + " fdAfter="
                            + descriptorsAfter
                            + " uiP95Ms="
                            + p95);
            assertTrue("Retained Java heap: " + growth, growth < 32L * 1024 * 1024);
            assertTrue("Open file descriptors", descriptorsAfter <= descriptors + 12);
            assertTrue("Main queue latency: " + p95, p95 < 500);
        } finally {
            sampler.cancel(false);
            sampling.shutdownNow();
        }
    }

    private static long usedHeap() {
        return Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
    }

    private static int fdCount() {
        String[] files = new File("/proc/self/fd").list();
        assertNotNull(files);
        return files.length;
    }
}

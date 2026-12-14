package io.frankheat.gingersnap;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;

@RunWith(AndroidJUnit4.class)
public class LowStorageFlowTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();
    private Session session;
    private StorageGuard previous, guard;
    private final AtomicLong free = new AtomicLong(StorageGuard.RESUME_BYTES * 4);
    private ActivityScenario<MainActivity> scenario;
    private DownloadController downloads;
    private Set<String> oldDownloads;
    private final ExecutorService io = Executors.newCachedThreadPool();
    private final List<ServerSocket> servers = new ArrayList<>();

    @Before
    public void open() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        session = Session.get(context);
        downloads = DownloadController.get(context);
        oldDownloads = new HashSet<>();
        for (var item : downloads.items()) oldDownloads.add(item.id());
        previous = StorageGuard.current;
        guard =
                new StorageGuard(
                        free::get,
                        () -> new Handler(Looper.getMainLooper()).post(session::storageChanged));
        StorageGuard.current = guard;
        guard.refresh(true);
        scenario = ActivityScenario.launch(MainActivity.class);
        scenario.onActivity(
                a ->
                        ((BottomNavigationView) a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_tools));
        session.engine.setIntercept(false);
    }

    @After
    public void close() throws Exception {
        free.set(StorageGuard.RESUME_BYTES * 4);
        guard.refresh(true);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        session.flush().get(10, TimeUnit.SECONDS);
        StorageGuard.current = previous;
        session.checkStorage();
        if (scenario != null) scenario.close();
        for (var server : servers) server.close();
        io.shutdownNow();
        for (var item : downloads.items())
            if (!oldDownloads.contains(item.id())) downloads.delete(item.id());
    }

    private void await(BooleanSupplier ready) throws Exception {
        long deadline = System.currentTimeMillis() + 10000;
        while (System.currentTimeMillis() < deadline) {
            if (ready.getAsBoolean()) return;
            Thread.sleep(40);
        }
        assertTrue("Storage state did not settle", ready.getAsBoolean());
    }

    private boolean notice() {
        AtomicBoolean visible = new AtomicBoolean();
        scenario.onActivity(a -> visible.set(a.findViewById(R.id.storage_notice).isShown()));
        return visible.get();
    }

    private ServerSocket origin() throws Exception {
        var socket = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
        servers.add(socket);
        return socket;
    }

    private String url(ServerSocket server) {
        return "http://127.0.0.1:" + server.getLocalPort() + "/fixture";
    }

    private void full() {
        free.set(0);
        guard.refresh(true);
    }

    @Test
    public void browserStillReceivesTheWholeBodyAndCaptureResumesWithoutLosingTheProject()
            throws Exception {
        String owner = session.projectId();
        var request =
                new Request("GET", URI.create("https://existing.test/"), List.of(), new byte[0]);
        session.exchange(
                new ProxyEngine.Exchange(
                        "existing",
                        System.currentTimeMillis(),
                        "Browser",
                        request,
                        new Response(200, "OK", List.of(), new byte[] {1, 2, 3}),
                        "Completed",
                        1,
                        ""));
        session.flush().get();
        session.exchange(
                new ProxyEngine.Exchange(
                        "inflight",
                        System.currentTimeMillis(),
                        "Browser",
                        request,
                        null,
                        "In progress",
                        0,
                        ""));
        session.flush().get();
        var intruder = session.intruder.create(owner, request).get();
        var server = origin();
        byte[] payload = new byte[1024 * 1024];
        new Random(42).nextBytes(payload);
        var served =
                io.submit(
                        () -> {
                            try (var socket = server.accept()) {
                                readHead(socket.getInputStream());
                                var out = socket.getOutputStream();
                                out.write(
                                        ("HTTP/1.1 200 OK\r\nContent-Length: "
                                                        + payload.length
                                                        + "\r\nConnection: close\r\n\r\n")
                                                .getBytes(
                                                        java.nio.charset.StandardCharsets
                                                                .US_ASCII));
                                out.write(payload);
                                out.flush();
                            } catch (Exception e) {
                                throw new RuntimeException(e);
                            }
                        });
        full();
        await(this::notice);
        capture("storage-paused.png");
        try {
            downloads.start(
                    new DownloadController.Info(
                            url(server), "test", "", "application/octet-stream", -1, ""));
            fail("New download must be blocked");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("storage"));
        }
        try {
            session.intruder.start(owner, intruder.id(), IntruderSpec.from(request)).get();
            fail("New Intruder run must be blocked");
        } catch (ExecutionException expected) {
            assertTrue(StorageGuard.spaceFailure(expected));
        }
        try (var browser = new Socket("127.0.0.1", session.engine.port())) {
            browser.setSoTimeout(10000);
            browser.getOutputStream()
                    .write(
                            ("GET "
                                            + url(server)
                                            + " HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n")
                                    .getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            var input = new BufferedInputStream(browser.getInputStream());
            var head = readHead(input);
            assertTrue(head.line(), head.line().contains("200"));
            assertArrayEquals(payload, readBody(input, head.headers(), false));
        }
        served.get(10, TimeUnit.SECONDS);
        session.flush().get();
        assertArrayEquals(
                new byte[] {1, 2, 3}, session.exchange(owner, "existing").get().response().body());
        assertEquals(2, session.projectInfo().get().project().count());
        var tabs = session.repeaterTabs();
        tabs.add(request);
        session.saveWorkspace(owner, session.workspace().withRepeater(tabs.snapshot()));
        free.set(StorageGuard.RESUME_BYTES);
        guard.refresh(true);
        await(() -> !notice());
        session.flush().get();
        assertEquals("Capture interrupted", session.exchange(owner, "inflight").get().state());
        session.closeProject().get();
        session.openProject(owner).get();
        assertEquals(2, session.repeaterTabs().entries().size());
        session.exchange(
                new ProxyEngine.Exchange(
                        "after",
                        System.currentTimeMillis(),
                        "Browser",
                        request,
                        new Response(204, "No Content", List.of(), new byte[0]),
                        "Completed",
                        1,
                        ""));
        session.flush().get();
        assertEquals(204, session.exchange(owner, "after").get().response().status());
    }

    @Test
    public void activeDownloadStopsAndItsFailureIsVisibleEvenBeforeMetadataCanBeWritten()
            throws Exception {
        var server = origin();
        var connected = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        io.submit(
                () -> {
                    try (var socket = server.accept()) {
                        readHead(socket.getInputStream());
                        connected.countDown();
                        release.await(10, TimeUnit.SECONDS);
                        socket.getOutputStream()
                                .write(
                                        "HTTP/1.1 200 OK\r\nContent-Length: 3\r\n\r\nabc"
                                                .getBytes());
                    } catch (Exception ignored) {
                    }
                });
        String id =
                downloads.start(
                        new DownloadController.Info(
                                url(server), "test", "", "application/octet-stream", -1, ""));
        assertTrue(connected.await(5, TimeUnit.SECONDS));
        full();
        await(this::notice);
        await(
                () ->
                        downloads.items().stream()
                                .anyMatch(
                                        item ->
                                                item.id().equals(id)
                                                        && item.state().equals("Failed")
                                                        && item.error().contains("storage")));
        assertFalse(new File(downloads.file(id).getParentFile(), id + ".part").exists());
        release.countDown();
        free.set(StorageGuard.RESUME_BYTES);
        guard.refresh(true);
        await(() -> downloads.store.get(id).state().equals("Failed"));
        assertTrue(downloads.store.get(id).error().contains("storage"));
    }

    @Test
    public void activeIntruderStopsAndKeepsItsStoppedStateAfterStorageRecovers() throws Exception {
        var server = origin();
        var connected = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        io.submit(
                () -> {
                    try (var socket = server.accept()) {
                        readHead(socket.getInputStream());
                        connected.countDown();
                        release.await(10, TimeUnit.SECONDS);
                    } catch (Exception ignored) {
                    }
                });
        String owner = session.projectId();
        var request = new Request("GET", URI.create(url(server)), List.of(), new byte[0]);
        var spec =
                IntruderSpec.from(request)
                        .payload(
                                0,
                                new IntruderSpec.Payload(
                                        IntruderSpec.Kind.NULL,
                                        "",
                                        "",
                                        "1",
                                        "1",
                                        "1",
                                        1,
                                        100,
                                        List.of()))
                        .settings(1, 50, false);
        var tab = session.intruder.create(owner, spec).get();
        var run = session.intruder.start(owner, tab.id(), spec).get();
        assertTrue(connected.await(5, TimeUnit.SECONDS));
        full();
        await(this::notice);
        await(() -> !session.intruder.active(run.id()));
        assertEquals("Stopped", session.intruder.runs(owner, tab.id()).get().get(0).state());
        release.countDown();
        free.set(StorageGuard.RESUME_BYTES);
        guard.refresh(true);
        await(() -> !notice());
        session.flush().get();
        assertEquals("Stopped", session.intruder.runs(owner, tab.id()).get().get(0).state());
        assertFalse(session.intruder.active(run.id()));
    }

    @Test
    public void historyCanStillBeClearedToFreeSpaceWhileCapturingIsPaused() throws Exception {
        String owner = session.projectId();
        var request =
                new Request("GET", URI.create("https://existing.test/"), List.of(), new byte[0]);
        session.exchange(
                new ProxyEngine.Exchange(
                        "clearable",
                        System.currentTimeMillis(),
                        "Browser",
                        request,
                        new Response(200, "OK", List.of(), new byte[512 * 1024]),
                        "Completed",
                        1,
                        ""));
        session.flush().get();
        full();
        await(this::notice);
        session.clearHistory().get(10, TimeUnit.SECONDS);
        assertEquals(0, session.projectInfo().get().project().count());
        assertTrue(StorageGuard.paused());
        assertTrue(notice());
    }

    private void capture(String name) throws Exception {
        Thread.sleep(200);
        var image = InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (var out =
                new FileOutputStream(
                        new File(
                                InstrumentationRegistry.getInstrumentation()
                                        .getTargetContext()
                                        .getCacheDir(),
                                name))) {
            image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
        } finally {
            image.recycle();
        }
    }
}

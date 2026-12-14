package io.frankheat.gingersnap;

import android.content.*;
import android.database.Cursor;
import android.provider.OpenableColumns;
import android.webkit.*;
import android.widget.EditText;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.*;

@RunWith(AndroidJUnit4.class)
public class DownloadsFlowTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();
    private Context context;
    private Session session;
    private DownloadController downloads;
    private ActivityScenario<MainActivity> scenario;
    private Set<String> original;
    private String fixtureProject;
    private ExecutorService io;
    private final List<ServerSocket> servers = new ArrayList<>();

    @Before
    public void setup() throws Exception {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        session = Session.get(context);
        downloads = DownloadController.get(context);
        fixtureProject = session.projectId();
        original = new HashSet<>();
        for (var item : downloads.items()) original.add(item.id());
        io = Executors.newCachedThreadPool();
        var ui = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        var info = ui.getServiceInfo();
        info.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
        ui.setServiceInfo(info);
        scenario = ActivityScenario.launch(MainActivity.class);
        Thread.sleep(500);
    }

    @After
    public void cleanup() throws Exception {
        if (scenario != null) scenario.close();
        for (var server : servers) server.close();
        io.shutdownNow();
        for (var item : downloads.items())
            if (item.project().equals(fixtureProject) && !original.contains(item.id()))
                downloads.delete(item.id());
        session.flush().get(10, TimeUnit.SECONDS);
    }

    private ServerSocket server() throws Exception {
        ServerSocket server = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
        servers.add(server);
        return server;
    }

    private String url(ServerSocket server, String path) {
        return "http://127.0.0.1:" + server.getLocalPort() + path;
    }

    private DownloadController.Info info(String url) {
        return new DownloadController.Info(
                url, "Gingersnap download test", "", "application/octet-stream", -1, "");
    }

    private android.app.Notification activeDownloadNotice() {
        return Arrays.stream(
                        context.getSystemService(android.app.NotificationManager.class)
                                .getActiveNotifications())
                .filter(n -> n.getId() == 2)
                .map(n -> n.getNotification())
                .findFirst()
                .orElse(null);
    }

    private boolean downloadNoticeCount(int count) {
        var notice = activeDownloadNotice();
        return notice != null
                && Objects.toString(
                                notice.extras.getCharSequence(android.app.Notification.EXTRA_TEXT),
                                "")
                        .startsWith(count + " active downloads");
    }

    private String shell(String command) throws Exception {
        try (var descriptor =
                        InstrumentationRegistry.getInstrumentation()
                                .getUiAutomation()
                                .executeShellCommand(command);
                var reader =
                        new BufferedReader(
                                new InputStreamReader(
                                        new FileInputStream(descriptor.getFileDescriptor()),
                                        StandardCharsets.UTF_8))) {
            StringBuilder result = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) result.append(line).append('\n');
            return result.toString();
        }
    }

    @Test
    public void downloadNotificationsReuseTheActivityAndRecoverCurrentCountsOnThemeChanges()
            throws Exception {
        Assume.assumeTrue(downloads.activeCount() == 0);
        String night = shell("cmd uimode night").trim();
        night = night.substring(night.lastIndexOf(' ') + 1);
        var member = DownloadController.class.getDeclaredField("workers");
        member.setAccessible(true);
        var workers = (ThreadPoolExecutor) member.get(downloads);
        var entered = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 2; i++)
            workers.submit(
                    () -> {
                        entered.countDown();
                        try {
                            release.await(30, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    });
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            ids.add(start(info("http://127.0.0.1:1/notification-one")));
            ids.add(start(info("http://127.0.0.1:1/notification-two")));
            await(() -> downloadNoticeCount(2));
            downloads.cancel(ids.get(0));
            await(() -> downloadNoticeCount(1));
            var original = new AtomicReference<MainActivity>();
            var browser = new AtomicReference<android.webkit.WebView>();
            scenario.onActivity(
                    a -> {
                        original.set(a);
                        browser.set(a.browserTabs.active().view);
                    });
            activeDownloadNotice().contentIntent.send();
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            Thread.sleep(300);
            scenario.onActivity(
                    a -> {
                        assertSame(original.get(), a);
                        assertSame(browser.get(), a.browserTabs.active().view);
                    });
            var stale =
                    android.app.Notification.Builder.recoverBuilder(context, activeDownloadNotice())
                            .setContentText("0 active downloads · Tap to manage")
                            .build();
            context.getSystemService(android.app.NotificationManager.class).notify(2, stale);
            await(() -> downloadNoticeCount(0));
            shell(
                    "cmd uimode night "
                            + (shell("am get-config").contains("-night-") ? "no" : "yes"));
            await(() -> downloadNoticeCount(1));
            assertEquals("Queued", downloads.store.get(ids.get(1)).state());
        } finally {
            for (String id : ids) downloads.cancel(id);
            release.countDown();
            shell("cmd uimode night " + night);
        }
    }

    @Test
    public void cancelingQueuedTransfersImmediatelyFreesQueueCapacity() throws Exception {
        CountDownLatch running = new CountDownLatch(2), release = new CountDownLatch(1);
        var member = DownloadController.class.getDeclaredField("workers");
        member.setAccessible(true);
        var workers = (ThreadPoolExecutor) member.get(downloads);
        for (int i = 0; i < 2; i++)
            workers.submit(
                    () -> {
                        running.countDown();
                        try {
                            release.await(20, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    });
        List<String> ids = new ArrayList<>();
        try {
            assertTrue(running.await(5, TimeUnit.SECONDS));
            for (int i = 0; i < 12; i++) {
                String id = start(info("http://127.0.0.1:1/queued-" + i));
                ids.add(id);
                assertEquals("Queued", downloads.store.get(id).state());
                downloads.cancel(id);
                assertEquals("Canceled", downloads.store.get(id).state());
            }
        } finally {
            for (String id : ids) downloads.cancel(id);
            release.countDown();
        }
    }

    private String start(DownloadController.Info info) {
        AtomicReference<String> id = new AtomicReference<>();
        scenario.onActivity(a -> id.set(downloads.start(info)));
        return id.get();
    }

    private void await(BooleanSupplier ready) throws Exception {
        long end = System.currentTimeMillis() + 20000;
        while (System.currentTimeMillis() < end) {
            if (ready.getAsBoolean()) return;
            Thread.sleep(50);
        }
        throw new AssertionError(
                "Timed out. Notification="
                        + (activeDownloadNotice() == null
                                ? "absent"
                                : activeDownloadNotice()
                                        .extras
                                        .getCharSequence(android.app.Notification.EXTRA_TEXT))
                        + "; active="
                        + downloads.activeCount()
                        + "; "
                        + downloads.items());
    }

    private DownloadStore.Item finished(String id) throws Exception {
        await(
                () -> {
                    var i = downloads.store.get(id);
                    return i != null && !i.active();
                });
        return downloads.store.get(id);
    }

    private void click(String id, String label) throws Exception {
        for (int i = 0; i < 100; i++) {
            var root =
                    InstrumentationRegistry.getInstrumentation()
                            .getUiAutomation()
                            .getRootInActiveWindow();
            if (root != null) {
                var nodes =
                        id == null
                                ? root.findAccessibilityNodeInfosByText(label)
                                : root.findAccessibilityNodeInfosByViewId(
                                        BuildConfig.APPLICATION_ID + ":id/" + id);
                for (var node : nodes) {
                    node.performAction(
                            AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN
                                    .getId());
                    if (label != null
                            && !label.contentEquals(Objects.toString(node.getText(), ""))
                            && !label.contentEquals(
                                    Objects.toString(node.getContentDescription(), ""))) continue;
                    for (var n = node; n != null; n = n.getParent())
                        if (n.isClickable()
                                && n.isEnabled()
                                && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return;
                }
            }
            Thread.sleep(50);
        }
        AtomicReference<String> state = new AtomicReference<>();
        scenario.onActivity(
                a -> {
                    android.view.View menu = a.findViewById(R.id.browser_menu);
                    state.set(
                            "menuShown="
                                    + (menu != null && menu.isShown())
                                    + ", focus="
                                    + a.hasWindowFocus()
                                    + ", decor="
                                    + a.getWindow().getDecorView().getVisibility()
                                    + ", destination="
                                    + ((com.google.android.material.bottomnavigation
                                                            .BottomNavigationView)
                                                    a.findViewById(R.id.navigation))
                                            .getSelectedItemId()
                                    + ", lock="
                                    + AppLock.get(a).enabled()
                                    + "/"
                                    + AppLock.get(a).locked());
                });
        var active =
                InstrumentationRegistry.getInstrumentation()
                        .getUiAutomation()
                        .getRootInActiveWindow();
        throw new AssertionError(
                "Missing action "
                        + id
                        + " / "
                        + label
                        + "; "
                        + state.get()
                        + "; active="
                        + (active == null
                                ? "none"
                                : active.getPackageName() + " " + active.getClassName()));
    }

    private void screenshot(String name) throws Exception {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(250);
        var bitmap =
                InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (var out = new FileOutputStream(new File(context.getCacheDir(), name))) {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
        } finally {
            bitmap.recycle();
        }
    }

    @Test
    public void downloadRedirectsPreserveQueryOnlyPathsAndIgnoreFragments() throws Exception {
        for (String location : List.of("?token=a%2Fb", "/files/result.bin#download")) {
            ServerSocket origin = server();
            origin.setSoTimeout(5000);
            String expected =
                    location.startsWith("?") ? "/files/start.bin?token=a%2Fb" : "/files/result.bin";
            byte[] body = "redirected file".getBytes(StandardCharsets.US_ASCII);
            var requests =
                    io.submit(
                            () -> {
                                List<String> seen = new ArrayList<>();
                                for (int i = 0; i < 2; i++) {
                                    try (var socket = origin.accept()) {
                                        socket.setSoTimeout(5000);
                                        Head head = readHead(socket.getInputStream());
                                        seen.add(head.line());
                                        Response response =
                                                i == 0
                                                        ? new Response(
                                                                302,
                                                                "Found",
                                                                List.of(
                                                                        new Header(
                                                                                "Location",
                                                                                location)),
                                                                new byte[0])
                                                        : head.line()
                                                                        .equals(
                                                                                "GET "
                                                                                        + expected
                                                                                        + " HTTP/1.1")
                                                                ? new Response(
                                                                        200, "OK", List.of(), body)
                                                                : HttpCodec.error(
                                                                        404,
                                                                        "Incorrect redirect path");
                                        writeResponse(socket.getOutputStream(), response, false);
                                    }
                                }
                                return seen;
                            });
            String id = start(info(url(origin, "/files/start.bin?old=1")));
            var item = finished(id);
            assertEquals(item.error(), "Completed", item.state());
            assertArrayEquals(body, Files.readAllBytes(downloads.file(id).toPath()));
            assertEquals("GET " + expected + " HTTP/1.1", requests.get(5, TimeUnit.SECONDS).get(1));
        }
    }

    @Test
    public void redirectCookiesAuthenticateDownloadsWithAndWithoutProxy() throws Exception {
        for (boolean enabled : new boolean[] {true, false}) {
            session.changeProxyEnabled(enabled).get(10, TimeUnit.SECONDS);
            ServerSocket origin = server();
            String target = url(origin, "/cookies/start"),
                    nonce = "audit_" + UUID.randomUUID().toString().replace("-", "");
            byte[] body = "authenticated download".getBytes(StandardCharsets.US_ASCII);
            var requests =
                    io.submit(
                            () -> {
                                List<Head> seen = new ArrayList<>();
                                for (int i = 0; i < 2; i++)
                                    try (var socket = origin.accept()) {
                                        socket.setSoTimeout(5000);
                                        Head head = readHead(socket.getInputStream());
                                        seen.add(head);
                                        if (i == 0)
                                            writeResponse(
                                                    socket.getOutputStream(),
                                                    new Response(
                                                            302,
                                                            "Found",
                                                            List.of(
                                                                    new Header(
                                                                            "Location",
                                                                            "/cookies/final"),
                                                                    new Header(
                                                                            "Set-Cookie",
                                                                            nonce
                                                                                    + "=abc; Path=/cookies; HttpOnly")),
                                                            new byte[0]),
                                                    false);
                                        else
                                            writeResponse(
                                                    socket.getOutputStream(),
                                                    header(head.headers(), "Cookie")
                                                                    .contains(nonce + "=abc")
                                                            ? new Response(
                                                                    200,
                                                                    "OK",
                                                                    List.of(
                                                                            new Header(
                                                                                    "Content-Type",
                                                                                    "application/octet-stream")),
                                                                    body)
                                                            : HttpCodec.error(
                                                                    401, "Missing redirect cookie"),
                                                    false);
                                    }
                                return seen;
                            });
            String id =
                    start(
                            new DownloadController.Info(
                                    target,
                                    "Gingersnap redirect test",
                                    "",
                                    "application/octet-stream",
                                    -1,
                                    "session=original"));
            var item = finished(id);
            assertEquals(item.error(), "Completed", item.state());
            assertArrayEquals(body, Files.readAllBytes(downloads.file(id).toPath()));
            var seen = requests.get(5, TimeUnit.SECONDS);
            assertEquals(2, seen.size());
            String cookie = header(seen.get(1).headers(), "Cookie");
            assertTrue(cookie, cookie.contains("session=original"));
            assertTrue(cookie, cookie.contains(nonce + "=abc"));
            String browser = android.webkit.CookieManager.getInstance().getCookie(target);
            assertTrue(
                    "Transfer cookies must not be added to the browser",
                    browser == null || !browser.contains(nonce));
        }
    }

    @Test
    public void cookiesReceivedBeforeACrossOriginRedirectAreNotForwarded() throws Exception {
        ServerSocket first = server(), second = server();
        String target = url(first, "/start");
        var a =
                io.submit(
                        () -> {
                            try (var socket = first.accept()) {
                                readHead(socket.getInputStream());
                                writeResponse(
                                        socket.getOutputStream(),
                                        new Response(
                                                302,
                                                "Found",
                                                List.of(
                                                        new Header(
                                                                "Location", url(second, "/final")),
                                                        new Header(
                                                                "Set-Cookie",
                                                                "private_nonce=abc; Path=/")),
                                                new byte[0]),
                                        false);
                            }
                            return null;
                        });
        var b =
                io.submit(
                        () -> {
                            try (var socket = second.accept()) {
                                Head head = readHead(socket.getInputStream());
                                writeResponse(
                                        socket.getOutputStream(),
                                        new Response(200, "OK", List.of(), new byte[] {1}),
                                        false);
                                return head;
                            }
                        });
        String id = start(info(target));
        assertEquals("Completed", finished(id).state());
        assertEquals("", header(b.get(5, TimeUnit.SECONDS).headers(), "Cookie"));
        a.get(5, TimeUnit.SECONDS);
    }

    @Test
    public void directModeDownloadDoesNotReuseAnOldProxyCapture() throws Exception {
        byte[] previous = "old capture".getBytes(StandardCharsets.UTF_8),
                current = "current direct download".getBytes(StandardCharsets.UTF_8);
        ServerSocket origin = server();
        String target = url(origin, "/direct-image.png");
        var request = new Request("GET", uri(target), List.of(), new byte[0]);
        session.downloadCapture(
                session.projectId(),
                new Exchange(
                        UUID.randomUUID().toString(),
                        System.currentTimeMillis(),
                        "Browser",
                        request,
                        new Response(
                                200,
                                "OK",
                                List.of(new Header("Content-Type", "image/png")),
                                previous),
                        "Completed",
                        0,
                        ""));
        session.flush().get(10, TimeUnit.SECONDS);
        session.changeProxyEnabled(false).get(10, TimeUnit.SECONDS);
        var served =
                io.submit(
                        () -> {
                            try (var socket = origin.accept()) {
                                socket.setSoTimeout(5000);
                                readHead(socket.getInputStream());
                                writeResponse(
                                        socket.getOutputStream(),
                                        new Response(
                                                200,
                                                "OK",
                                                List.of(new Header("Content-Type", "image/png")),
                                                current),
                                        false);
                            }
                            return null;
                        });
        String id =
                downloads.start(
                        new DownloadController.Info(
                                target, "Gingersnap test", "", "image/png", -1, "", 0));
        var item = finished(id);
        assertEquals(item.error(), "Completed", item.state());
        assertArrayEquals(current, Files.readAllBytes(downloads.file(id).toPath()));
        served.get(5, TimeUnit.SECONDS);
    }

    @Test
    public void incompleteBrowserCaptureIsNeverReusedAsACompletedDownload() throws Exception {
        byte[] body = "fresh complete response".getBytes(StandardCharsets.US_ASCII);
        ServerSocket origin = server();
        String address = url(origin, "/incomplete.bin");
        Request request = new Request("GET", uri(address), List.of(), new byte[0]);
        session.downloadCapture(
                session.projectId(),
                new Exchange(
                        UUID.randomUUID().toString(),
                        System.currentTimeMillis(),
                        "Browser",
                        request,
                        new Response(
                                200,
                                "OK",
                                List.of(new Header("Content-Length", "100")),
                                "part".getBytes(StandardCharsets.US_ASCII)),
                        "Error",
                        1,
                        "Incomplete upstream response"));
        session.flush().get(10, TimeUnit.SECONDS);
        var served =
                io.submit(
                        () -> {
                            try (var socket = origin.accept()) {
                                socket.setSoTimeout(5000);
                                readHead(socket.getInputStream());
                                writeResponse(
                                        socket.getOutputStream(),
                                        new Response(
                                                200,
                                                "OK",
                                                List.of(
                                                        new Header(
                                                                "Content-Type",
                                                                "application/octet-stream")),
                                                body),
                                        false);
                            }
                            return null;
                        });
        String id =
                downloads.start(
                        new DownloadController.Info(
                                address,
                                "Gingersnap test",
                                "",
                                "application/octet-stream",
                                -1,
                                "",
                                0));
        var item = finished(id);
        assertEquals(item.error(), "Completed", item.state());
        assertArrayEquals(body, Files.readAllBytes(downloads.file(id).toPath()));
        served.get(5, TimeUnit.SECONDS);
    }

    @Test
    public void webViewAttachmentReusesCapturedBytesWithoutASecondRequest() throws Exception {
        byte[] body = new byte[32000];
        new Random(3).nextBytes(body);
        AtomicInteger calls = new AtomicInteger();
        ServerSocket origin = server();
        String target = url(origin, "/attachment.bin");
        io.submit(
                () -> {
                    while (!origin.isClosed())
                        try {
                            Socket socket = origin.accept();
                            io.submit(
                                    () -> {
                                        try (socket) {
                                            Head head = readHead(socket.getInputStream());
                                            if (head.line().contains("/attachment.bin")) {
                                                calls.incrementAndGet();
                                                writeResponse(
                                                        socket.getOutputStream(),
                                                        new Response(
                                                                200,
                                                                "OK",
                                                                List.of(
                                                                        new Header(
                                                                                "Content-Type",
                                                                                "application/octet-stream"),
                                                                        new Header(
                                                                                "Content-Disposition",
                                                                                "attachment; filename=\"saved fixture.bin\""),
                                                                        new Header(
                                                                                "Cache-Control",
                                                                                "no-store")),
                                                                body),
                                                        false);
                                            } else
                                                writeResponse(
                                                        socket.getOutputStream(),
                                                        HttpCodec.error(404, "not found"),
                                                        false);
                                        } catch (Exception ignored) {
                                        }
                                    });
                        } catch (IOException e) {
                            break;
                        }
                });
        scenario.onActivity(
                a -> {
                    EditText address = a.findViewById(R.id.address);
                    address.setText(target);
                    address.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_GO);
                });
        await(
                () ->
                        downloads.items().stream()
                                .anyMatch(
                                        d ->
                                                d.url().equals(target)
                                                        && d.state().equals("Completed")));
        var item =
                downloads.items().stream()
                        .filter(d -> d.url().equals(target))
                        .findFirst()
                        .orElseThrow();
        assertArrayEquals(body, Files.readAllBytes(downloads.file(item.id()).toPath()));
        assertEquals(1, calls.get());
        assertEquals("saved fixture.bin", item.name());
        session.flush().get(10, TimeUnit.SECONDS);
        assertEquals(
                0, session.history().stream().filter(x -> x.source().equals("Download")).count());
        var uri = downloads.uriFor(item);
        assertEquals("application/octet-stream", context.getContentResolver().getType(uri));
        try (Cursor cursor =
                context.getContentResolver()
                        .query(
                                uri,
                                new String[] {OpenableColumns.DISPLAY_NAME},
                                null,
                                null,
                                null)) {
            assertTrue(cursor.moveToFirst());
            assertEquals(item.name(), cursor.getString(0));
        }
        try (var input = context.getContentResolver().openInputStream(uri)) {
            assertArrayEquals(body, HttpCodec.readAtMost(input, MAX_BODY + 1));
        }
        ByteArrayOutputStream exported = new ByteArrayOutputStream();
        downloads.copy(item.id(), exported);
        assertArrayEquals(body, exported.toByteArray());
        click("browser_menu", null);
        click(null, "Downloads");
        screenshot("downloads-completed.png");
        File savedCopy = downloads.file(UUID.randomUUID().toString());
        var outputUri =
                androidx.core.content.FileProvider.getUriForFile(
                        context,
                        BuildConfig.APPLICATION_ID + ".downloads",
                        savedCopy,
                        "export-fixture.bin");
        IntentFilter exportFilter = new IntentFilter(Intent.ACTION_CREATE_DOCUMENT);
        exportFilter.addCategory(Intent.CATEGORY_OPENABLE);
        exportFilter.addDataType("*/*");
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var monitor =
                instrumentation.addMonitor(
                        exportFilter,
                        new android.app.Instrumentation.ActivityResult(
                                android.app.Activity.RESULT_OK, new Intent().setData(outputUri)),
                        true);
        try {
            click(null, "Download options: saved fixture.bin");
            click(null, "Save a copy");
            await(() -> savedCopy.isFile() && savedCopy.length() == body.length);
            assertArrayEquals(body, Files.readAllBytes(savedCopy.toPath()));
            assertEquals(1, monitor.getHits());
        } finally {
            instrumentation.removeMonitor(monitor);
            Files.deleteIfExists(savedCopy.toPath());
        }
        scenario.recreate();
        Thread.sleep(300);
        assertTrue(downloads.store.get(item.id()).state().equals("Completed"));
        Thread.sleep(350);
        assertEquals(1, calls.get());
        scenario.onActivity(a -> assertFalse(a.browserTabs.active().hasPage));
    }

    @Test
    public void oneByteProbeTriggersFullRequestWithoutRangeAndCarriesCookieAndAgent()
            throws Exception {
        byte[] body = new byte[128000];
        new Random(5).nextBytes(body);
        ServerSocket origin = server();
        String target = url(origin, "/download");
        AtomicReference<Head> headers = new AtomicReference<>();
        io.submit(
                () -> {
                    try (var socket = origin.accept()) {
                        headers.set(readHead(socket.getInputStream()));
                        writeResponse(
                                socket.getOutputStream(),
                                new Response(
                                        200,
                                        "OK",
                                        List.of(
                                                new Header(
                                                        "Content-Type", "application/octet-stream"),
                                                new Header(
                                                        "Content-Disposition",
                                                        "attachment; filename*=UTF-8''report%20%C3%A9.bin")),
                                        body),
                                false);
                    }
                    return null;
                });
        Request probe =
                new Request(
                        "GET",
                        uri(target),
                        List.of(new Header("Range", "bytes=17-17"), new Header("If-Range", "etag")),
                        new byte[0]);
        session.exchange(
                new Exchange(
                        "download-probe",
                        System.currentTimeMillis(),
                        "Browser",
                        probe,
                        new Response(
                                206,
                                "Partial Content",
                                List.of(new Header("Content-Range", "bytes 17-17/128000")),
                                new byte[] {1}),
                        "Completed",
                        1,
                        ""));
        session.flush().get();
        String id =
                start(
                        new DownloadController.Info(
                                target,
                                "Fixture-Agent",
                                "",
                                "application/octet-stream",
                                -1,
                                "session=fixture"));
        var item = finished(id);
        assertEquals(item.error(), "Completed", item.state());
        assertArrayEquals(body, Files.readAllBytes(downloads.file(id).toPath()));
        assertEquals("", headers.get().get("Range"));
        assertEquals("session=fixture", headers.get().get("Cookie"));
        assertEquals("Fixture-Agent", headers.get().get("User-Agent"));
        assertEquals("report é.bin", item.name());
        await(
                () ->
                        session.history().stream()
                                .anyMatch(
                                        x ->
                                                x.source().equals("Download")
                                                        && x.response() != null));
    }

    @Test
    public void redirectStripsCookiesAcrossOriginsAndDownloadStaysInOriginalProject()
            throws Exception {
        ServerSocket first = server(), second = server();
        String target = url(first, "/redirect"), end = url(second, "/final.bin");
        CountDownLatch received = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicReference<String> cookie = new AtomicReference<>();
        byte[] bytes = {0, 1, 2, (byte) 255};
        String owner = session.projectId();
        io.submit(
                () -> {
                    try (var socket = first.accept()) {
                        Head h = readHead(socket.getInputStream());
                        assertEquals("secret=fixture", h.get("Cookie"));
                        writeResponse(
                                socket.getOutputStream(),
                                new Response(
                                        302,
                                        "Found",
                                        List.of(new Header("Location", end)),
                                        new byte[0]),
                                false);
                    }
                    return null;
                });
        io.submit(
                () -> {
                    try (var socket = second.accept()) {
                        Head h = readHead(socket.getInputStream());
                        cookie.set(h.get("Cookie"));
                        received.countDown();
                        release.await(8, TimeUnit.SECONDS);
                        writeResponse(
                                socket.getOutputStream(),
                                new Response(
                                        200,
                                        "OK",
                                        List.of(
                                                new Header(
                                                        "Content-Type",
                                                        "application/octet-stream")),
                                        bytes),
                                false);
                    }
                    return null;
                });
        String id =
                start(
                        new DownloadController.Info(
                                target,
                                "Fixture-Agent",
                                "",
                                "application/octet-stream",
                                -1,
                                "secret=fixture"));
        assertTrue(received.await(8, TimeUnit.SECONDS));
        String other = session.createProject("Download isolation " + UUID.randomUUID()).get().id();
        try {
            session.openProject(other).get();
            release.countDown();
            assertEquals("Completed", finished(id).state());
            assertEquals(owner, downloads.store.get(id).project());
            assertEquals("", cookie.get());
            session.flush().get();
            assertTrue(session.history().isEmpty());
        } finally {
            release.countDown();
            session.openProject(owner).get();
            session.deleteProject(other).get();
        }
    }

    @Test
    public void cancelStopsNetworkAndDeletesPartialFile() throws Exception {
        ServerSocket origin = server();
        String target = url(origin, "/slow.bin");
        CountDownLatch headers = new CountDownLatch(1);
        io.submit(
                () -> {
                    try (var socket = origin.accept()) {
                        readHead(socket.getInputStream());
                        var output = socket.getOutputStream();
                        output.write(
                                "HTTP/1.1 200 OK\r\nContent-Length: 4000000\r\nContent-Type: application/octet-stream\r\n\r\n"
                                        .getBytes(StandardCharsets.US_ASCII));
                        byte[] chunk = new byte[4096];
                        for (int i = 0; i < 900; i++) {
                            output.write(chunk);
                            output.flush();
                            headers.countDown();
                            Thread.sleep(20);
                        }
                    } catch (Exception ignored) {
                    }
                    return null;
                });
        String id = start(info(target));
        assertTrue(headers.await(8, TimeUnit.SECONDS));
        await(() -> downloads.store.get(id).received() > 0);
        click("browser_menu", null);
        click(null, "Downloads");
        screenshot("downloads-progress.png");
        click(null, "Download options: slow.bin");
        click(null, "Cancel");
        assertEquals("Canceled", finished(id).state());
        assertFalse(downloads.file(id).exists());
        assertEquals(0, downloads.activeCount());
    }

    @Test
    public void retryFailureAndRejectIncompleteLargeBodyWithoutSavingErrorPage() throws Exception {
        ServerSocket origin = server();
        String target = url(origin, "/retry.bin");
        io.submit(
                () -> {
                    for (int i = 0; i < 2; i++)
                        try (var socket = origin.accept()) {
                            readHead(socket.getInputStream());
                            writeResponse(
                                    socket.getOutputStream(),
                                    i == 0
                                            ? HttpCodec.error(503, "Try again")
                                            : new Response(
                                                    200,
                                                    "OK",
                                                    List.of(
                                                            new Header(
                                                                    "Content-Type",
                                                                    "application/octet-stream")),
                                                    new byte[] {1, 2, 3}),
                                    false);
                        }
                    return null;
                });
        String id = start(info(target));
        assertEquals("Failed", finished(id).state());
        assertFalse(downloads.file(id).exists());
        click("browser_menu", null);
        click(null, "Downloads");
        click(null, "Download options: retry.bin");
        click(null, "Retry");
        await(
                () ->
                        downloads.items().stream()
                                .anyMatch(
                                        d ->
                                                d.url().equals(target)
                                                        && d.state().equals("Completed")));
        assertNull(downloads.store.get(id));
        ServerSocket huge = server();
        String big = url(huge, "/huge.bin");
        io.submit(
                () -> {
                    try (var socket = huge.accept()) {
                        readHead(socket.getInputStream());
                        socket.getOutputStream()
                                .write(
                                        "HTTP/1.1 200 OK\r\nContent-Length: 9000000\r\n\r\n"
                                                .getBytes(StandardCharsets.US_ASCII));
                        socket.getOutputStream().flush();
                    }
                    return null;
                });
        String rejected = start(info(big));
        var item = finished(rejected);
        assertEquals("Failed", item.state());
        assertTrue(item.error().contains("0 of 9000000 body bytes"));
        assertFalse(downloads.file(rejected).exists());
    }

    @Test
    public void publicPuttyDownloadFromWebViewIsSavedAsTheExactOriginalFile() throws Exception {
        Assume.assumeTrue(
                "Explicit network check only",
                "true".equals(InstrumentationRegistry.getArguments().getString("real_download")));
        String target = "https://the.earth.li/~sgtatham/putty/0.85/putty-0.85.tar.gz";
        scenario.onActivity(
                a -> {
                    EditText address = a.findViewById(R.id.address);
                    address.setText(target);
                    address.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_GO);
                });
        await(
                () ->
                        downloads.items().stream()
                                .anyMatch(
                                        d ->
                                                d.url().equals(target)
                                                        && !original.contains(d.id())
                                                        && !d.active()));
        var item =
                downloads.items().stream()
                        .filter(d -> d.url().equals(target) && !original.contains(d.id()))
                        .findFirst()
                        .orElseThrow();
        assertEquals(item.error(), "Completed", item.state());
        byte[] file = Files.readAllBytes(downloads.file(item.id()).toPath());
        assertEquals(3023114, file.length);
        String expected = InstrumentationRegistry.getArguments().getString("fixture_sha");
        if (expected != null) {
            var digest = java.security.MessageDigest.getInstance("SHA-256").digest(file);
            StringBuilder hex = new StringBuilder();
            for (byte b : digest) hex.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
            assertEquals(expected, hex.toString());
        }
        assertEquals("putty-0.85.tar.gz", item.name());
        click("browser_menu", null);
        click(null, "Downloads");
        screenshot("downloads-putty.png");
        session.flush().get(10, TimeUnit.SECONDS);
        assertTrue(
                session.history().stream()
                        .noneMatch(x -> x.error().contains("browser connection closed")));
    }

    @Test
    public void metadataRecoveryAndFileProviderAreRestrictedToDownloads() throws Exception {
        String name = "downloads-fixture-" + UUID.randomUUID() + ".db";
        DownloadStore isolated = new DownloadStore(context, name);
        try {
            String id = UUID.randomUUID().toString();
            isolated.create(
                    new DownloadStore.Item(
                            id,
                            "https://example.com/file",
                            "file.bin",
                            "application/octet-stream",
                            "Downloading",
                            100,
                            200,
                            1,
                            "",
                            "project",
                            "capture"));
            isolated.close();
            isolated = new DownloadStore(context, name);
            isolated.recover();
            assertEquals("Interrupted", isolated.get(id).state());
            assertEquals(100, isolated.get(id).received());
        } finally {
            isolated.close();
            context.deleteDatabase(name);
        }
        try {
            androidx.core.content.FileProvider.getUriForFile(
                    context,
                    BuildConfig.APPLICATION_ID + ".downloads",
                    new File(context.getNoBackupFilesDir(), "authority/ca.der"));
            fail("CA must not be exposed");
        } catch (IllegalArgumentException expected) {
        }
    }
}

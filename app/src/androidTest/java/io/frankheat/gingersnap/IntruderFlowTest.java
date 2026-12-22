package io.frankheat.gingersnap;

import android.content.Context;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.IntruderSpec.*;
import static org.junit.Assert.*;

public class IntruderFlowTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();
    private Session session;
    private String owner;
    private final List<Echo> servers = new ArrayList<>();

    @Before
    public void setup() {
        session = Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        owner = session.projectId();
    }

    @After
    public void cleanup() throws Exception {
        session.intruder.stopProject(owner);
        for (Echo server : servers) server.close();
        session.flush().get(20, TimeUnit.SECONDS);
    }

    private final class Echo implements AutoCloseable {
        final ServerSocket server = new ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"));
        final ExecutorService io = Executors.newCachedThreadPool();
        final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
        final AtomicInteger connections = new AtomicInteger(), received = new AtomicInteger();
        final List<Long> times = new CopyOnWriteArrayList<>();
        volatile CountDownLatch gate = new CountDownLatch(0);

        Echo() throws IOException {
            io.submit(
                    () -> {
                        while (!server.isClosed())
                            try {
                                Socket socket = server.accept();
                                sockets.add(socket);
                                connections.incrementAndGet();
                                io.submit(
                                        () -> {
                                            try (socket) {
                                                socket.setSoTimeout(10000);
                                                InputStream in =
                                                        new BufferedInputStream(
                                                                socket.getInputStream());
                                                while (!socket.isClosed()) {
                                                    Head head = readHead(in);
                                                    readBody(in, head.headers(), false);
                                                    received.incrementAndGet();
                                                    times.add(System.nanoTime());
                                                    gate.await(10, TimeUnit.SECONDS);
                                                    String target = head.line().split(" ")[1];
                                                    byte[] body =
                                                            ("token=" + target + ";done")
                                                                    .getBytes(
                                                                            StandardCharsets.UTF_8);
                                                    OutputStream out = socket.getOutputStream();
                                                    out.write(
                                                            ("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: "
                                                                            + body.length
                                                                            + "\r\nConnection: keep-alive\r\n\r\n")
                                                                    .getBytes(
                                                                            StandardCharsets
                                                                                    .US_ASCII));
                                                    out.write(body);
                                                    out.flush();
                                                    if (header(head.headers(), "Connection")
                                                            .equalsIgnoreCase("close")) break;
                                                }
                                            } catch (Exception ignored) {
                                            } finally {
                                                sockets.remove(socket);
                                            }
                                        });
                            } catch (IOException e) {
                                break;
                            }
                    });
        }

        String url() {
            return "http://127.0.0.1:" + server.getLocalPort() + "/";
        }

        public void close() throws Exception {
            gate.countDown();
            server.close();
            for (Socket socket : sockets) socket.close();
            io.shutdownNow();
        }
    }

    private Echo echo() throws IOException {
        Echo echo = new Echo();
        servers.add(echo);
        return echo;
    }

    private void await(java.util.function.BooleanSupplier condition) throws Exception {
        long end = System.currentTimeMillis() + 15000;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < end) Thread.sleep(15);
        assertTrue("Condition not met; session error: " + session.error, condition.getAsBoolean());
    }

    private IntruderStore.Run latest(String tab) throws Exception {
        return session.intruder.runs(owner, tab).get(10, TimeUnit.SECONDS).get(0);
    }

    private Payload list(String value) {
        Payload p = Payload.defaults();
        return new Payload(
                Kind.LIST,
                value,
                "",
                p.start(),
                p.end(),
                p.step(),
                p.digits(),
                p.count(),
                List.of());
    }

    @Test
    public void realRunPersistsPayloadsMessagesExtractorsAndHistoryAfterClearingTheHistory()
            throws Exception {
        Echo server = echo();
        Request request =
                new Request(
                        "GET", java.net.URI.create(server.url() + "seed"), List.of(), new byte[0]);
        IntruderSpec spec = IntruderSpec.from(request);
        spec =
                spec.draft(spec.url(), spec.template().replace("/seed ", "/§seed§ "))
                        .payload(0, list("one\ntwo\nthree"))
                        .extractors(
                                List.of(
                                        new Extractor(
                                                "Token", "token=([^;]+)", 1, true, false, null)))
                        .settings(2, 20, false);
        var tab = session.intruder.create(owner, spec).get(10, TimeUnit.SECONDS);
        var run = session.intruder.start(owner, tab.id(), spec).get(10, TimeUnit.SECONDS);
        await(
                () -> {
                    try {
                        return latest(tab.id()).state().equals("Completed");
                    } catch (Exception e) {
                        return false;
                    }
                });
        assertEquals(3, latest(tab.id()).completed());
        assertEquals(0, latest(tab.id()).errors());
        var page =
                session.intruder
                        .page(owner, run.id(), IntruderStore.Sort.ID, true, "", 100, null)
                        .get(10, TimeUnit.SECONDS);
        assertEquals(3, page.rows().size());
        assertEquals(List.of("one"), page.rows().get(0).payloads());
        assertEquals(List.of("/one"), page.rows().get(0).extracts());
        assertTrue(session.history().stream().anyMatch(x -> x.source().equals("Intruder")));
        session.clearHistory();
        session.flush().get(10, TimeUnit.SECONDS);
        var captured = session.intruder.exchange(owner, run.id(), 1).get(10, TimeUnit.SECONDS);
        assertEquals("/one", captured.request().uri().getPath());
        assertEquals(
                "token=/one;done", new String(captured.response().body(), StandardCharsets.UTF_8));
        assertEquals(
                3,
                session.intruder
                        .page(owner, run.id(), IntruderStore.Sort.ID, true, "", 100, null)
                        .get()
                        .total());
    }

    @Test
    public void pauseResumeDelayAndStopControlActualRequests() throws Exception {
        Echo server = echo();
        server.gate = new CountDownLatch(1);
        IntruderSpec spec =
                IntruderSpec.from(
                                new Request(
                                        "GET",
                                        java.net.URI.create(server.url()),
                                        List.of(),
                                        new byte[0]))
                        .payload(0, new Payload(Kind.NULL, "", "", "1", "1", "1", 1, 6, List.of()))
                        .settings(2, 40, false);
        var tab = session.intruder.create(owner, spec).get();
        var run = session.intruder.start(owner, tab.id(), spec).get();
        await(() -> server.received.get() >= 2);
        session.intruder.pause(run.id(), true);
        server.gate.countDown();
        await(
                () -> {
                    try {
                        return latest(tab.id()).completed() == 2;
                    } catch (Exception e) {
                        return false;
                    }
                });
        Thread.sleep(180);
        assertEquals(2, server.received.get());
        assertEquals("Paused", latest(tab.id()).state());
        session.intruder.pause(run.id(), false);
        await(
                () -> {
                    try {
                        return latest(tab.id()).state().equals("Completed");
                    } catch (Exception e) {
                        return false;
                    }
                });
        assertEquals(
                6,
                server.received
                        .get()); // Initial connection setup can deliver the first two requests
        // together; resumed requests use warm connections.
        for (int i = 3; i < server.times.size(); i++)
            assertTrue(
                    "Requests must share the configured delay; arrivals (ms): "
                            + server.times.stream()
                                    .map(
                                            t ->
                                                    TimeUnit.NANOSECONDS.toMillis(
                                                            t - server.times.get(0)))
                                    .toList(),
                    TimeUnit.NANOSECONDS.toMillis(server.times.get(i) - server.times.get(i - 1))
                            >= 25);
        var longRun =
                spec.payload(0, new Payload(Kind.NULL, "", "", "1", "1", "1", 1, 1000, List.of()))
                        .settings(1, 30, false);
        var stopped = session.intruder.start(owner, tab.id(), longRun).get();
        await(() -> server.received.get() > 6);
        session.intruder.stop(stopped.id());
        await(
                () -> {
                    try {
                        return latest(tab.id()).state().equals("Stopped");
                    } catch (Exception e) {
                        return false;
                    }
                });
        int received = server.received.get();
        Thread.sleep(150);
        assertTrue(server.received.get() <= received + 1);
        assertFalse(session.intruder.active(stopped.id()));
    }

    @Test
    public void http1KeepAliveIsOptInAndCloseConnectionCreatesSeparateConnections()
            throws Exception {
        Echo server = echo();
        Request request =
                new Request("GET", java.net.URI.create(server.url()), List.of(), new byte[0]);
        try (HttpTransport transport = new HttpTransport(true)) {
            for (int i = 0; i < 3; i++) assertEquals(200, transport.execute(request).status());
        }
        assertEquals(1, server.connections.get());
        try (HttpTransport transport = new HttpTransport()) {
            for (int i = 0; i < 2; i++) assertEquals(200, transport.execute(request).status());
        }
        assertEquals(3, server.connections.get());
    }

    @Test
    public void projectCloseStopsActiveRunsAndReopeningRestoresConfiguration() throws Exception {
        Echo server = echo();
        server.gate = new CountDownLatch(1);
        IntruderSpec spec =
                IntruderSpec.from(
                                new Request(
                                        "GET",
                                        java.net.URI.create(server.url()),
                                        List.of(),
                                        new byte[0]))
                        .payload(
                                0, new Payload(Kind.NULL, "", "", "1", "1", "1", 1, 50, List.of()));
        var tab = session.intruder.create(owner, spec).get();
        var run = session.intruder.start(owner, tab.id(), spec).get();
        await(() -> server.received.get() > 0);
        session.closeProject().get(10, TimeUnit.SECONDS);
        assertFalse(session.intruder.active(run.id()));
        session.openProject(owner).get(10, TimeUnit.SECONDS);
        assertEquals(spec.template(), session.intruder.draft(owner, tab.id()).get().template());
        await(
                () -> {
                    try {
                        return latest(tab.id()).state().equals("Stopped");
                    } catch (Exception e) {
                        return false;
                    }
                });
    }

    @Test
    public void intruderTabEditorAndSavedDraftSurviveActivityRecreation() throws Exception {
        var tab = session.intruder.create(owner, IntruderSpec.empty()).get();
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a -> {
                        ((BottomNavigationView) a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_tools);
                        TabLayout tools = a.findViewById(R.id.tool_tabs);
                        for (int i = 0; i < tools.getTabCount(); i++)
                            if (tools.getTabAt(i).getTag() == ToolLayout.Tool.INTRUDER)
                                tools.getTabAt(i).select();
                    });
            await(
                    () -> {
                        AtomicBoolean ready = new AtomicBoolean();
                        scenario.onActivity(
                                a ->
                                        ready.set(
                                                a.findViewById(R.id.intruder_raw).isShown()
                                                        && a.findViewById(
                                                                                R.id
                                                                                        .intruder_editor_options)
                                                                        .getWidth()
                                                                > 0));
                        return ready.get();
                    });
            scenario.onActivity(
                    a -> {
                        var raw = (android.widget.EditText) a.findViewById(R.id.intruder_raw);
                        raw.setText("GET /§test§ HTTP/1.1\nHost: example.com\n\n");
                    });
            scenario.recreate();
            await(
                    () -> {
                        AtomicBoolean ready = new AtomicBoolean();
                        scenario.onActivity(
                                a ->
                                        ready.set(
                                                ((android.widget.EditText)
                                                                a.findViewById(R.id.intruder_raw))
                                                        .getText()
                                                        .toString()
                                                        .contains("/§test§")));
                        return ready.get();
                    });
            assertTrue(
                    session.intruder.draft(owner, tab.id()).get().template().contains("/§test§"));
        }
    }

    @Test
    public void importedWordlistFilesRunAndRemainAvailableAcrossProjectReopen() throws Exception {
        Echo server = echo();
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File file = File.createTempFile("intruder-import", ".txt", context.getCacheDir());
        try {
            try (OutputStream out = new FileOutputStream(file)) {
                out.write("first\r\n東京\nlast\n".getBytes(StandardCharsets.UTF_8));
            }
            var asset =
                    session.intruder
                            .importWordlist(owner, android.net.Uri.fromFile(file))
                            .get(10, TimeUnit.SECONDS);
            assertEquals(3, asset.items());
            IntruderSpec spec =
                    IntruderSpec.from(
                            new Request(
                                    "GET",
                                    java.net.URI.create(server.url() + "seed"),
                                    List.of(),
                                    new byte[0]));
            spec =
                    spec.draft(spec.url(), spec.template().replace("seed", "§seed§"))
                            .payload(0, list("").withFile(asset.id()));
            var tab = session.intruder.create(owner, spec).get();
            var run = session.intruder.start(owner, tab.id(), spec).get();
            await(
                    () -> {
                        try {
                            return latest(tab.id()).state().equals("Completed");
                        } catch (Exception e) {
                            return false;
                        }
                    });
            assertEquals(3, latest(tab.id()).completed());
            assertEquals(0, latest(tab.id()).errors());
            session.closeProject().get();
            session.openProject(owner).get();
            assertEquals(
                    asset.id(),
                    session.intruder.draft(owner, tab.id()).get().payloads().get(0).file());
            assertEquals(1, session.intruder.wordlists(owner).get().size());
        } finally {
            file.delete();
        }
    }

    @Test
    public void v7MigrationRetainsBodiesAndRunCleanupKeepsSharedReferencesCorrect()
            throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String database = "intruder-migration-" + UUID.randomUUID() + ".db";
        HistoryStore history = new HistoryStore(context, database);
        File root = history.bodyDirectory();
        try {
            Request request =
                    new Request(
                            "POST",
                            java.net.URI.create("https://example.test/"),
                            List.of(),
                            new byte[] {0, 1, 2});
            var exchange =
                    new ProxyEngine.Exchange(
                            "initial",
                            1,
                            "Browser",
                            request,
                            new Response(200, "OK", List.of(), new byte[] {3, 4}),
                            "Completed",
                            1,
                            "");
            history.save(exchange);
            history.close();
            try (var db = context.openOrCreateDatabase(database, 0, null)) {
                for (String table :
                        List.of(
                                "notes_current",
                                "notes",
                                "intruder_results",
                                "intruder_runs",
                                "intruder_tabs",
                                "intruder_state",
                                "intruder_wordlists")) db.execSQL("DROP TABLE " + table);
                db.setVersion(7);
            }
            history = new HistoryStore(context, database);
            IntruderStore store = new IntruderStore(history);
            store.recover();
            assertArrayEquals(request.body(), history.get("default", "initial").request().body());
            IntruderSpec spec =
                    IntruderSpec.from(request)
                            .payload(
                                    0,
                                    new Payload(Kind.NULL, "", "", "1", "1", "1", 1, 1, List.of()));
            var tab = store.create("default", spec);
            var run = store.createRun("default", tab.id(), spec, 1);
            var captured =
                    new ProxyEngine.Exchange(
                            "result",
                            2,
                            "Intruder",
                            request,
                            new Response(200, "OK", List.of(), new byte[] {5, 6}),
                            "Completed",
                            2,
                            "");
            history.save(captured);
            store.result(run.id(), 1, captured, List.of("—"), List.of());
            history.clear();
            assertArrayEquals(
                    new byte[] {5, 6}, store.exchange("default", run.id(), 1).response().body());
            assertEquals(spec.template(), store.spec("default", run.id()).template());
            store.deleteTab("default", tab.id());
            assertEquals(
                    0,
                    Arrays.stream(Objects.requireNonNull(root.listFiles()))
                            .filter(File::isFile)
                            .count());
            store.deleteProject("default");
        } finally {
            history.close();
            context.deleteDatabase(database);
            if (root.exists())
                try (var paths = java.nio.file.Files.walk(root.toPath())) {
                    for (var path : paths.sorted(Comparator.reverseOrder()).toList())
                        java.nio.file.Files.deleteIfExists(path);
                }
        }
    }

    @android.annotation.TargetApi(29)
    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test
    public void sessionPickerSwitchesRequestsWithoutLosingDrafts() throws Exception {
        Echo server = echo();
        var first =
                session.intruder
                        .create(
                                owner,
                                new Request(
                                        "GET",
                                        java.net.URI.create(server.url() + "first"),
                                        List.of(),
                                        new byte[0]))
                        .get();
        var second =
                session.intruder
                        .create(
                                owner,
                                new Request(
                                        "GET",
                                        java.net.URI.create(server.url() + "second"),
                                        List.of(),
                                        new byte[0]))
                        .get();
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a -> {
                        ((BottomNavigationView) a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_tools);
                        TabLayout tools = a.findViewById(R.id.tool_tabs);
                        for (int i = 0; i < tools.getTabCount(); i++)
                            if (tools.getTabAt(i).getTag() == ToolLayout.Tool.INTRUDER)
                                tools.getTabAt(i).select();
                    });
            await(
                    () -> {
                        AtomicBoolean ready = new AtomicBoolean();
                        scenario.onActivity(
                                a ->
                                        ready.set(
                                                ((android.widget.EditText)
                                                                        a.findViewById(
                                                                                R.id.intruder_raw))
                                                                .getText()
                                                                .toString()
                                                                .contains("/second")
                                                        && a.findViewById(
                                                                                R.id
                                                                                        .intruder_session_options)
                                                                        .getWidth()
                                                                > 0));
                        return ready.get();
                    });
            scenario.onActivity(
                    a -> {
                        var raw = (android.widget.EditText) a.findViewById(R.id.intruder_raw);
                        raw.setText(
                                raw.getText().toString().replace("/second", "/second?kept=yes"));
                    });
            RepeaterUi.options(scenario, R.id.intruder_session_options);
            var automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
            String prefix = "GET " + URI.create(server.url()).getAuthority();
            await(
                    () -> {
                        var root = automation.getRootInActiveWindow();
                        return root != null
                                && !root.findAccessibilityNodeInfosByText(prefix + "/first")
                                        .isEmpty()
                                && !root.findAccessibilityNodeInfosByText(prefix + "/second")
                                        .isEmpty();
                    });
            assertTrue(
                    automation
                            .getRootInActiveWindow()
                            .findAccessibilityNodeInfosByText("kept=yes")
                            .isEmpty());
            screenshot("intruder-qa-sessions.png");
            RepeaterUi.click(first.label());
            await(
                    () -> {
                        AtomicBoolean ready = new AtomicBoolean();
                        scenario.onActivity(
                                a ->
                                        ready.set(
                                                ((android.widget.EditText)
                                                                a.findViewById(R.id.intruder_raw))
                                                        .getText()
                                                        .toString()
                                                        .contains("/first")));
                        return ready.get();
                    });
            RepeaterUi.options(scenario, R.id.intruder_session_options);
            RepeaterUi.click(second.label());
            await(
                    () -> {
                        AtomicBoolean ready = new AtomicBoolean();
                        scenario.onActivity(
                                a ->
                                        ready.set(
                                                ((android.widget.EditText)
                                                                a.findViewById(R.id.intruder_raw))
                                                        .getText()
                                                        .toString()
                                                        .contains("/second?kept=yes")));
                        return ready.get();
                    });
            assertTrue(
                    session.intruder
                            .draft(owner, second.id())
                            .get()
                            .template()
                            .contains("/second?kept=yes"));

            RepeaterUi.options(scenario, R.id.intruder_session_options);
            String options = "Session options for " + first.label();
            await(
                    () -> {
                        var root = automation.getRootInActiveWindow();
                        return root != null
                                && !root.findAccessibilityNodeInfosByText(options).isEmpty();
                    });
            assertTrue(
                    automation
                            .getRootInActiveWindow()
                            .findAccessibilityNodeInfosByText(options)
                            .get(0)
                            .performAction(
                                    android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK));
            screenshot("intruder-session-actions.png");
            RepeaterUi.click("Duplicate session");
            await(
                    () -> {
                        AtomicBoolean ready = new AtomicBoolean();
                        scenario.onActivity(
                                a ->
                                        ready.set(
                                                ((android.widget.EditText)
                                                                a.findViewById(R.id.intruder_raw))
                                                        .getText()
                                                        .toString()
                                                        .contains("/first")));
                        return ready.get();
                    });
            var workspace = session.intruder.workspace(owner).get();
            assertEquals(3, workspace.tabs().size());
            assertNotEquals(first.id(), workspace.selected());
            assertNotEquals(second.id(), workspace.selected());
        }
    }

    private android.view.View text(android.view.View root, String label) {
        if (root instanceof android.widget.TextView t && t.getText().toString().equals(label))
            return t;
        if (root instanceof android.view.ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) {
                var found = text(group.getChildAt(i), label);
                if (found != null) return found;
            }
        return null;
    }

    private void choosePayload(android.widget.AutoCompleteTextView type, Kind kind) {
        int index = kind.ordinal();
        type.setText(type.getAdapter().getItem(index).toString(), false);
        type.getOnItemClickListener().onItemClick(null, null, index, index);
    }

    private void screenshot(String name) throws Exception {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(700);
        var bitmap =
                InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (OutputStream out =
                new FileOutputStream(
                        new File(
                                InstrumentationRegistry.getInstrumentation()
                                        .getTargetContext()
                                        .getCacheDir(),
                                name))) {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
        }
        bitmap.recycle();
    }

    @android.annotation.TargetApi(29)
    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test
    public void configuringPositionsPayloadsAndRunningUsesTheActualUi() throws Exception {
        Echo server = echo();
        var tab =
                session.intruder
                        .create(
                                owner,
                                new Request(
                                        "GET",
                                        java.net.URI.create(server.url() + "seed"),
                                        List.of(),
                                        new byte[0]))
                        .get();
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a -> {
                        ((BottomNavigationView) a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_tools);
                        TabLayout tools = a.findViewById(R.id.tool_tabs);
                        for (int i = 0; i < tools.getTabCount(); i++)
                            if (tools.getTabAt(i).getTag() == ToolLayout.Tool.INTRUDER)
                                tools.getTabAt(i).select();
                    });
            await(
                    () -> {
                        AtomicBoolean ready = new AtomicBoolean();
                        scenario.onActivity(
                                a ->
                                        ready.set(
                                                a.findViewById(R.id.intruder_raw).isShown()
                                                        && a.findViewById(
                                                                                R.id
                                                                                        .intruder_editor_options)
                                                                        .getWidth()
                                                                > 0));
                        return ready.get();
                    });
            scenario.onActivity(
                    a -> {
                        var destination = a.findViewById(R.id.intruder_destination);
                        var picker = a.findViewById(R.id.intruder_session_options);
                        assertSame(destination.getParent(), picker.getParent());
                        assertTrue(destination.getParent() instanceof EditorContextBar);
                        int[] tools = new int[2], host = new int[2];
                        a.findViewById(R.id.tool_tabs).getLocationOnScreen(tools);
                        destination.getLocationOnScreen(host);
                        assertEquals(tools[0], host[0]);
                        assertTrue(
                                a.findViewById(R.id.intruder_run)
                                        instanceof
                                        com.google.android.material.floatingactionbutton
                                                .ExtendedFloatingActionButton);
                        assertNotSame(
                                destination.getParent(),
                                a.findViewById(R.id.intruder_run).getParent());
                    });
            RepeaterUi.options(scenario, R.id.intruder_editor_options);
            screenshot("intruder-qa-menu.png");
            RepeaterUi.click("Find in message");
            scenario.onActivity(
                    a -> {
                        assertTrue(
                                a.findViewById(R.id.intruder_add_position)
                                        instanceof
                                        com.google.android.material.floatingactionbutton
                                                .ExtendedFloatingActionButton);
                        ((android.widget.EditText)
                                        a.findViewById(R.id.intruder_screen)
                                                .findViewById(R.id.message_find_query))
                                .setText("seed");
                    });
            await(
                    () -> {
                        AtomicBoolean found = new AtomicBoolean();
                        scenario.onActivity(
                                a ->
                                        found.set(
                                                "1/1"
                                                        .contentEquals(
                                                                ((android.widget.TextView)
                                                                                a.findViewById(
                                                                                                R.id
                                                                                                        .intruder_screen)
                                                                                        .findViewById(
                                                                                                R.id
                                                                                                        .message_find_count))
                                                                        .getText())));
                        return found.get();
                    });
            scenario.onActivity(
                    a ->
                            a.findViewById(R.id.intruder_screen)
                                    .findViewById(R.id.message_find_close)
                                    .performClick());
            scenario.onActivity(
                    a -> {
                        var raw = (android.widget.EditText) a.findViewById(R.id.intruder_raw);
                        int at = raw.getText().toString().indexOf("seed");
                        raw.setSelection(at, at + 4);
                        a.findViewById(R.id.intruder_add_position).performClick();
                        assertTrue(raw.getText().toString().contains("§seed§"));
                    });
            screenshot("intruder-qa-request.png");
            scenario.onActivity(
                    a -> {
                        ((TabLayout) a.findViewById(R.id.intruder_steps)).getTabAt(1).select();
                        assertTrue(a.findViewById(R.id.intruder_run).isShown());
                        assertFalse(a.findViewById(R.id.intruder_add_position).isShown());
                        a.findViewById(R.id.intruder_screen)
                                .findViewWithTag("intruder-config:Payload")
                                .performClick();
                    });
            await(
                    () -> {
                        AtomicBoolean ready = new AtomicBoolean();
                        scenario.onActivity(
                                a ->
                                        ready.set(
                                                android
                                                        .view
                                                        .inspector
                                                        .WindowInspector
                                                        .getGlobalWindowViews()
                                                        .stream()
                                                        .anyMatch(
                                                                v ->
                                                                        v.findViewWithTag(
                                                                                        "One payload per line")
                                                                                != null)));
                        return ready.get();
                    });
            scenario.onActivity(
                    a -> {
                        var root =
                                android.view.inspector.WindowInspector.getGlobalWindowViews()
                                        .stream()
                                        .filter(
                                                v ->
                                                        v.findViewWithTag("One payload per line")
                                                                != null)
                                        .findFirst()
                                        .orElseThrow();
                        var type = (android.widget.AutoCompleteTextView) text(root, "Simple list");
                        choosePayload(type, Kind.NUMBERS);
                        ((android.widget.EditText)
                                        root.findViewWithTag("Minimum digits (zero padded)"))
                                .setText("");
                        text(root, "Save").performClick();
                        assertTrue(text(root, "Enter a whole number").isShown());
                        choosePayload(type, Kind.NULL);
                        ((android.widget.EditText) root.findViewWithTag("Number of requests"))
                                .setText("");
                        choosePayload(type, Kind.LIST);
                        ((android.widget.EditText) root.findViewWithTag("One payload per line"))
                                .setText("first\nsecond\nthird");
                        text(root, "Save").performClick();
                    });
            screenshot("intruder-qa-configure.png");
            scenario.onActivity(a -> a.findViewById(R.id.intruder_run).performClick());
            await(
                    () -> {
                        try {
                            return latest(tab.id()).state().equals("Completed");
                        } catch (Exception e) {
                            return false;
                        }
                    });
            await(
                    () -> {
                        AtomicBoolean ready = new AtomicBoolean();
                        scenario.onActivity(
                                a ->
                                        ready.set(
                                                ((androidx.recyclerview.widget.RecyclerView)
                                                                        a.findViewById(
                                                                                R.id
                                                                                        .intruder_results))
                                                                .getAdapter()
                                                                .getItemCount()
                                                        == 3));
                        return ready.get();
                    });
            screenshot("intruder-qa-results.png");
            scenario.onActivity(
                    a ->
                            ((androidx.recyclerview.widget.RecyclerView)
                                            a.findViewById(R.id.intruder_results))
                                    .getChildAt(0)
                                    .performClick());
            await(
                    () -> {
                        AtomicBoolean ready = new AtomicBoolean();
                        scenario.onActivity(
                                a ->
                                        ready.set(
                                                android
                                                        .view
                                                        .inspector
                                                        .WindowInspector
                                                        .getGlobalWindowViews()
                                                        .stream()
                                                        .anyMatch(
                                                                v ->
                                                                        v.findViewById(
                                                                                        R.id
                                                                                                .exchange_tabs)
                                                                                != null)));
                        return ready.get();
                    });
            screenshot("intruder-qa-message.png");
            InstrumentationRegistry.getInstrumentation()
                    .sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
        }
    }
}

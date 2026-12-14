package io.frankheat.gingersnap;

import android.view.*;
import android.widget.*;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.chip.Chip;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;

@android.annotation.TargetApi(29)
@androidx.test.filters.SdkSuppress(minSdkVersion = 29)
public class InterceptionFiltersFlowTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();
    private Session session;
    private AppSettings settings;
    private InterceptPolicy original;
    private ActivityScenario<MainActivity> scenario;
    private ServerSocket origin;
    private ExecutorService server;
    private final List<Socket> sockets = new CopyOnWriteArrayList<>();

    @Before
    public void setup() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        session = Session.get(context);
        settings = new AppSettings(context);
        original = settings.interceptPolicy();
        scenario = ActivityScenario.launch(MainActivity.class);
        await(() -> session.engine != null && session.engine.running());
    }

    @After
    public void cleanup() throws Exception {
        if (session.engine != null) session.engine.setIntercept(false);
        for (Socket socket : sockets) socket.close();
        if (origin != null) origin.close();
        if (server != null) server.shutdownNow();
        if (scenario != null) scenario.close();
        settings.setInterceptPolicy(original);
    }

    private void await(BooleanSupplier condition) throws Exception {
        long end = System.currentTimeMillis() + 12000;
        while (System.currentTimeMillis() < end) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(30);
        }
        fail("Interception filters did not settle: " + session.error);
    }

    private View root() {
        return android.view.inspector.WindowInspector.getGlobalWindowViews().stream()
                .filter(v -> v.findViewById(R.id.intercept_filter_apply) != null)
                .findFirst()
                .orElseThrow();
    }

    private View pane(boolean response) {
        return root().findViewById(
                        response
                                ? R.id.intercept_response_filters
                                : R.id.intercept_request_filters);
    }

    private EditText input(boolean response, String tag) {
        return pane(response).findViewWithTag("intercept:" + tag);
    }

    private void open() {
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_tools);
                    TabLayout tools = a.findViewById(R.id.tool_tabs);
                    for (int i = 0; i < tools.getTabCount(); i++)
                        if (tools.getTabAt(i).getTag() == ToolLayout.Tool.INTERCEPT)
                            tools.getTabAt(i).select();
                    a.findViewById(R.id.intercept_settings).performClick();
                });
    }

    @Test
    public void uiDraftsRestoreValidateResetAndPersistIndependentProjectFilters() throws Exception {
        open();
        scenario.onActivity(
                a -> {
                    ((MaterialSwitch) pane(false).findViewWithTag("intercept:enabled"))
                            .setChecked(true);
                    ((MaterialSwitch) pane(false).findViewWithTag("intercept:scope"))
                            .setChecked(true);
                    input(false, "hosts").setText("*.example.com");
                    input(false, "paths").setText("/api/");
                    input(false, "excluded_paths").setText("/api/private");
                    ((Chip) pane(false).findViewWithTag("method:POST")).setChecked(true);
                    input(false, "excluded_extensions").setText("js, png");
                    ((TabLayout) root().findViewById(R.id.intercept_filter_tabs))
                            .getTabAt(1)
                            .select();
                    ((MaterialSwitch) pane(true).findViewWithTag("intercept:enabled"))
                            .setChecked(true);
                    input(true, "statuses").setText("301, 4xx");
                    input(true, "types").setText("application/json");
                });
        scenario.onActivity(
                a -> {
                    ((TabLayout) root().findViewById(R.id.intercept_filter_tabs))
                            .getTabAt(0)
                            .select();
                });
        screenshot("intercept-filters-request.png");
        scenario.onActivity(
                a -> {
                    ((TabLayout) root().findViewById(R.id.intercept_filter_tabs))
                            .getTabAt(1)
                            .select();
                    ((ScrollView) pane(true)).fullScroll(View.FOCUS_DOWN);
                });
        screenshot("intercept-filters-response.png");
        scenario.recreate();
        await(
                () ->
                        android.view.inspector.WindowInspector.getGlobalWindowViews().stream()
                                .anyMatch(
                                        v -> v.findViewById(R.id.intercept_filter_apply) != null));
        scenario.onActivity(
                a -> {
                    assertEquals(
                            1,
                            ((TabLayout) root().findViewById(R.id.intercept_filter_tabs))
                                    .getSelectedTabPosition());
                    assertEquals("*.example.com", input(false, "hosts").getText().toString());
                    assertEquals("301, 4xx", input(true, "statuses").getText().toString());
                    input(true, "statuses").setText("999");
                    root().findViewById(R.id.intercept_filter_apply).performClick();
                });
        assertEquals(InterceptFilters.ALL, session.engine.interceptionPolicy().responseFilters());
        scenario.onActivity(
                a -> {
                    assertTrue(root().findViewById(R.id.intercept_filter_apply).isShown());
                    input(true, "statuses").setText("301, 4xx");
                    root().findViewById(R.id.intercept_filter_apply).performClick();
                });
        await(
                () ->
                        session.engine
                                .interceptionPolicy()
                                .responseFilters()
                                .statuses
                                .equals(Set.of("301", "4xx")));
        String owner = session.projectId();
        session.closeProject().get(10, TimeUnit.SECONDS);
        session.openProject(owner).get(10, TimeUnit.SECONDS);
        var saved = session.engine.interceptionPolicy();
        assertEquals(Set.of("POST"), saved.requestFilters().methods);
        assertEquals(List.of("/api/private"), saved.requestFilters().excludedPaths);
        assertTrue(saved.requestFilters().inScope);
        assertFalse(saved.responseFilters().inScope);
        assertEquals(Set.of("application/json"), saved.responseFilters().types);
        String other = session.createProject("Filter isolation " + UUID.randomUUID()).get().id();
        try {
            session.openProject(other).get();
            assertEquals(
                    InterceptFilters.ALL, session.engine.interceptionPolicy().requestFilters());
            assertEquals(
                    InterceptFilters.ALL, session.engine.interceptionPolicy().responseFilters());
            session.openProject(owner).get();
            assertEquals(saved, session.engine.interceptionPolicy());
        } finally {
            session.deleteProject(other).get();
        }
        open();
        scenario.onActivity(
                a -> {
                    ((TabLayout) root().findViewById(R.id.intercept_filter_tabs))
                            .getTabAt(0)
                            .select();
                    root().findViewById(R.id.intercept_filter_reset).performClick();
                    assertEquals("", input(false, "paths").getText().toString());
                    assertEquals("301, 4xx", input(true, "statuses").getText().toString());
                    root().findViewById(R.id.intercept_filter_apply).performClick();
                });
        await(
                () ->
                        session.engine
                                .interceptionPolicy()
                                .requestFilters()
                                .equals(InterceptFilters.ALL));
        assertEquals(
                saved.responseFilters(), session.engine.interceptionPolicy().responseFilters());
    }

    @Test
    public void legacyScopeFilesRemainCompatibleAndFilterSnapshotsRoundTrip() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String name = "intercept-filters-" + UUID.randomUUID() + ".db";
        HistoryStore store = new HistoryStore(context, name);
        File directory = store.bodyDirectory();
        try {
            store.getWritableDatabase();
            try (OutputStream out =
                    new FileOutputStream(new File(directory, "default-workspace-scope"))) {
                out.write(
                        "{\"included\":[\"*.example.com\"],\"excluded\":[\"private.example.com\"],\"intercept\":true}"
                                .getBytes(StandardCharsets.UTF_8));
            }
            var legacy = store.projectScope("default");
            assertTrue(legacy.intercept());
            assertEquals(InterceptFilters.ALL, legacy.requestFilters());
            assertEquals(InterceptFilters.ALL, legacy.responseFilters());
            var filters =
                    new InterceptFilters(
                            true,
                            List.of("api.example.com/api"),
                            List.of(),
                            List.of("/api/*"),
                            List.of("/api/private"),
                            Set.of("POST"),
                            Set.of("json"),
                            Set.of("png"),
                            Set.of("3xx", "401"),
                            Set.of("application/*"),
                            Set.of("image/*"));
            var updated =
                    new HistoryStore.ProjectScope(
                            legacy.rules(), false, filters, filters.withScope(false));
            store.saveProjectScope("default", updated);
            assertEquals(updated, store.projectScope("default"));
            assertFalse(
                    store.projectScope("default")
                            .rules()
                            .contains(URI.create("https://private.example.com/")));
        } finally {
            store.close();
            context.deleteDatabase(name);
            if (directory.exists())
                try (var paths = java.nio.file.Files.walk(directory.toPath())) {
                    for (var path : paths.sorted(Comparator.reverseOrder()).toList())
                        java.nio.file.Files.deleteIfExists(path);
                }
        }
    }

    private void screenshot(String name) throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.waitForIdleSync();
        Thread.sleep(300);
        var bitmap = instrumentation.getUiAutomation().takeScreenshot();
        try (OutputStream out =
                new FileOutputStream(
                        new File(instrumentation.getTargetContext().getCacheDir(), name))) {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
        }
        bitmap.recycle();
    }

    private void origin() throws IOException {
        origin = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
        server = Executors.newCachedThreadPool();
        server.submit(
                () -> {
                    while (!origin.isClosed())
                        try {
                            Socket socket = origin.accept();
                            sockets.add(socket);
                            server.submit(
                                    () -> {
                                        try (socket) {
                                            socket.setSoTimeout(5000);
                                            Head request = readHead(socket.getInputStream());
                                            readBody(
                                                    socket.getInputStream(),
                                                    request.headers(),
                                                    false);
                                            String path = request.line().split(" ")[1];
                                            int status = path.contains("redirect") ? 301 : 200;
                                            String type =
                                                    path.endsWith(".png")
                                                            ? "image/png"
                                                            : "application/json; charset=utf-8";
                                            writeResponse(
                                                    socket.getOutputStream(),
                                                    new Response(
                                                            status,
                                                            status == 301
                                                                    ? "Moved Permanently"
                                                                    : "OK",
                                                            List.of(
                                                                    new Header(
                                                                            "Content-Type", type)),
                                                            ("{\"path\":\"" + path + "\"}")
                                                                    .getBytes(
                                                                            StandardCharsets
                                                                                    .UTF_8)),
                                                    false);
                                        } catch (Exception ignored) {
                                        }
                                    });
                        } catch (IOException closed) {
                            break;
                        }
                });
    }

    private CompletableFuture<Response> fetch(String method, String path) {
        return CompletableFuture.supplyAsync(
                () -> {
                    try (Socket socket = new Socket("127.0.0.1", session.proxyPort())) {
                        sockets.add(socket);
                        socket.setSoTimeout(10000);
                        String url = "http://127.0.0.1:" + origin.getLocalPort() + path;
                        socket.getOutputStream()
                                .write(
                                        (method
                                                        + " "
                                                        + url
                                                        + " HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                                                .getBytes(StandardCharsets.US_ASCII));
                        InputStream in = socket.getInputStream();
                        Head head = readHead(in);
                        String[] line = head.line().split(" ", 3);
                        return new Response(
                                Integer.parseInt(line[1]),
                                line.length > 2 ? line[2] : "",
                                head.headers(),
                                readBody(in, head.headers(), true));
                    } catch (IOException e) {
                        throw new CompletionException(e);
                    }
                });
    }

    @Test
    public void actualProxyFiltersRequestsAndResponsesWithoutBlockingExcludedTraffic()
            throws Exception {
        origin();
        var requestFilters =
                new InterceptFilters(
                        false,
                        List.of("127.0.0.1"),
                        List.of(),
                        List.of("/api/"),
                        List.of("/api/private"),
                        Set.of("POST", "PUT"),
                        Set.of(),
                        Set.of("png"),
                        Set.of(),
                        Set.of(),
                        Set.of());
        var responseFilters =
                new InterceptFilters(
                        false,
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        Set.of(),
                        Set.of(),
                        Set.of(),
                        Set.of("3xx"),
                        Set.of("application/json"),
                        Set.of("image/*"));
        session.saveInterceptionPolicy(
                        session.projectId(),
                        new InterceptPolicy(
                                true,
                                true,
                                "",
                                false,
                                ScopeRules.EMPTY,
                                requestFilters,
                                responseFilters))
                .get(10, TimeUnit.SECONDS);
        session.engine.setIntercept(true);
        assertEquals(200, fetch("GET", "/api/data").get(5, TimeUnit.SECONDS).status());
        assertEquals(200, fetch("POST", "/api/private/data").get(5, TimeUnit.SECONDS).status());
        assertEquals(200, fetch("POST", "/api/image.png").get(5, TimeUnit.SECONDS).status());
        assertTrue(session.engine.pending().isEmpty());
        var held = fetch("POST", "/api/data");
        await(() -> session.engine.pending().size() == 1);
        assertFalse(session.engine.pending().get(0).responseStage());
        var pending = session.engine.pending().get(0);
        session.engine.decide(pending.key(), pending.exchange().request());
        assertEquals(200, held.get(5, TimeUnit.SECONDS).status());
        var redirect = fetch("GET", "/redirect");
        await(() -> session.engine.pending().size() == 1);
        pending = session.engine.pending().get(0);
        assertTrue(pending.responseStage());
        assertEquals(301, pending.exchange().response().status());
        session.engine.decideResponse(pending.key(), pending.exchange().response());
        assertEquals(301, redirect.get(5, TimeUnit.SECONDS).status());
        var released = fetch("POST", "/api/data");
        await(() -> session.engine.pending().size() == 1);
        session.saveInterceptionPolicy(
                        session.projectId(),
                        new InterceptPolicy(
                                true,
                                true,
                                "",
                                false,
                                ScopeRules.EMPTY,
                                InterceptFilters.ALL.withScope(true),
                                responseFilters))
                .get();
        session.saveScope(
                        session.projectId(), new ScopeRules(List.of("other.test"), List.of()), null)
                .get();
        assertEquals(200, released.get(5, TimeUnit.SECONDS).status());
        assertTrue(session.engine.pending().isEmpty());
    }
}

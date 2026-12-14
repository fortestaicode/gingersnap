package io.frankheat.gingersnap;

import android.view.*;
import android.widget.*;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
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
public class ScopeFlowTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();
    private Session session;
    private ActivityScenario<MainActivity> scenario;

    @Before
    public void setup() {
        session = Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
    }

    @After
    public void cleanup() {
        if (scenario != null) scenario.close();
    }

    private void await(BooleanSupplier condition) throws Exception {
        long end = System.currentTimeMillis() + 10000;
        while (System.currentTimeMillis() < end) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(30);
        }
        fail("Scope did not settle: " + session.error);
    }

    private ProxyEngine.Exchange exchange(String id, String url) {
        return new ProxyEngine.Exchange(
                id,
                10,
                "Browser",
                new Request("GET", URI.create(url), List.of(), new byte[0]),
                new Response(200, "OK", List.of(), "needle".getBytes(StandardCharsets.UTF_8)),
                "Completed",
                1,
                "");
    }

    @Test
    public void sqliteAndLiveRulesAgreeAcrossPrefixesPortsWildcardsAndExclusions()
            throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String name = "scope-parity-" + UUID.randomUUID() + ".db";
        HistoryStore store = new HistoryStore(context, name);
        try {
            List<String> urls =
                    List.of(
                            "https://example.com/api?",
                            "https://example.com/api#?fragment",
                            "https://example.com/",
                            "https://example.com:443/api?q=*literal",
                            "https://example.com/api?q=other",
                            "https://a.example.com/api",
                            "http://a.example.com:8080/api/v2",
                            "https://a.b.example.com/private",
                            "https://other.com/api",
                            "http://example.com/Api",
                            "https://example.com/a%2Fb",
                            "http://[::1]:8080/api",
                            "https://xn--bcher-kva.de/",
                            "https://example.com/");
            List<ProxyEngine.Exchange> rows = new ArrayList<>();
            for (int i = 0; i < urls.size(); i++) {
                var x = exchange("scope-" + i, urls.get(i));
                store.save(x);
                rows.add(x);
            }
            List<ScopeRules> rules =
                    List.of(
                            ScopeRules.EMPTY,
                            new ScopeRules(
                                    List.of("*.example.com"), List.of("*.example.com/private")),
                            new ScopeRules(List.of("example.com/api?q=*"), List.of()),
                            new ScopeRules(List.of("example.com/api?"), List.of()),
                            new ScopeRules(List.of("https://example.com:443/api"), List.of()),
                            new ScopeRules(List.of("*.example.com:8080"), List.of()),
                            new ScopeRules(List.of("?.example.com"), List.of()),
                            new ScopeRules(List.of(), List.of("example.com")),
                            new ScopeRules(List.of("[::1]:8080"), List.of()),
                            new ScopeRules(List.of("https://*.com"), List.of()),
                            new ScopeRules(List.of("bücher.de"), List.of()));
            for (var scope : rules) {
                var q = HistoryQuery.builder().scope(scope).inScope(true).build();
                Set<String> expected = new HashSet<>();
                for (var row : rows) if (q.matches(row)) expected.add(row.id());
                var page = store.page("default", q, null, 100, null);
                assertEquals(
                        scope.included + " / " + scope.excluded,
                        expected,
                        new HashSet<>(
                                page.items().stream().map(ProxyEngine.Exchange::id).toList()));
                assertEquals(expected.size(), page.total());
            }
        } finally {
            File directory = store.bodyDirectory();
            store.close();
            context.deleteDatabase(name);
            if (directory.exists())
                try (var paths = java.nio.file.Files.walk(directory.toPath())) {
                    for (var path : paths.sorted(Comparator.reverseOrder()).toList())
                        java.nio.file.Files.deleteIfExists(path);
                }
        }
    }

    @Test
    public void projectRulesPersistAndRefreshPagedHistoryWithoutDeletingCaptures()
            throws Exception {
        String owner = session.projectId();
        for (int i = 0; i < 250; i++)
            session.exchange(
                    exchange(
                            "scope-page-" + i,
                            "https://"
                                    + (i % 2 == 0 ? "a.example.com" : "other.test")
                                    + "/api/"
                                    + i));
        session.flush().get(10, TimeUnit.SECONDS);
        var rules = new ScopeRules(List.of("*.example.com/api"), List.of("a.example.com/api/24"));
        session.saveScope(owner, rules, true).get(10, TimeUnit.SECONDS);
        session.queryHistory(HistoryQuery.builder().inScope(true).build());
        await(() -> !session.historySnapshot().loading());
        assertEquals(119, session.historySnapshot().total());
        assertEquals(100, session.historySnapshot().items().size());
        session.loadMoreHistory();
        await(() -> !session.historySnapshot().loading());
        assertEquals(119, session.historySnapshot().items().size());
        session.exchange(exchange("scope-live-in", "https://b.example.com/api/new"));
        session.exchange(exchange("scope-live-out", "https://other.test/api/new"));
        session.flush().get(10, TimeUnit.SECONDS);
        await(() -> session.historySnapshot().total() == 120);
        assertTrue(
                session.historySnapshot().items().stream()
                        .anyMatch(x -> x.id().equals("scope-live-in")));
        assertFalse(
                session.historySnapshot().items().stream()
                        .anyMatch(x -> x.id().equals("scope-live-out")));
        session.saveScope(owner, new ScopeRules(List.of("other.test"), List.of()), null)
                .get(10, TimeUnit.SECONDS);
        await(() -> !session.historySnapshot().loading());
        assertEquals(126, session.historySnapshot().total());
        String other = session.createProject("Scope isolation " + UUID.randomUUID()).get().id();
        try {
            session.openProject(other).get();
            assertEquals(ScopeRules.EMPTY, session.scopeRules());
            assertFalse(session.interceptScoped());
            session.openProject(owner).get();
            assertEquals(List.of("other.test"), session.scopeRules().included);
            assertTrue(session.engine.interceptionPolicy().inScope());
            session.queryHistory(HistoryQuery.all());
            await(() -> !session.historySnapshot().loading());
            assertEquals(252, session.historySnapshot().total());
            session.clearHistory().get();
            assertEquals(List.of("other.test"), session.scopeRules().included);
            session.closeProject().get();
            session.openProject(owner).get();
            assertEquals(List.of("other.test"), session.scopeRules().included);
        } finally {
            session.deleteProject(other).get();
        }
    }

    private View window(int id) {
        return android.view.inspector.WindowInspector.getGlobalWindowViews().stream()
                .filter(v -> v.findViewById(id) != null)
                .findFirst()
                .orElseThrow();
    }

    private View text(View root, String label) {
        if (root instanceof TextView t && t.getText().toString().equals(label)) return t;
        if (root instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = text(group.getChildAt(i), label);
                if (found != null) return found;
            }
        return null;
    }

    @Test
    public void scopeEditorAndHistoryFilterUseTheActualUi() throws Exception {
        session.exchange(exchange("scope-ui-in", "https://api.example.com/api"));
        session.exchange(exchange("scope-ui-out", "https://other.test/api"));
        session.flush().get();
        scenario = ActivityScenario.launch(MainActivity.class);
        scenario.onActivity(
                a -> {
                    RulesTestNavigation.open(a, R.id.rules_scope);
                    window(R.id.scope_screen).findViewWithTag("scope:add:in").performClick();
                });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        scenario.onActivity(
                a -> {
                    View prompt = window(R.id.scope_target);
                    ((EditText) prompt.findViewById(R.id.scope_target)).setText("*.example.com");
                });
        scenario.recreate();
        await(
                () ->
                        android.view.inspector.WindowInspector.getGlobalWindowViews().stream()
                                .anyMatch(v -> v.findViewById(R.id.scope_target) != null));
        scenario.onActivity(
                a -> {
                    View prompt = window(R.id.scope_target);
                    assertEquals(
                            "*.example.com",
                            ((EditText) prompt.findViewById(R.id.scope_target))
                                    .getText()
                                    .toString());
                    text(prompt, "Save").performClick();
                });
        scenario.recreate();
        await(
                () ->
                        android.view.inspector.WindowInspector.getGlobalWindowViews().stream()
                                .anyMatch(v -> v.findViewById(R.id.scope_screen) != null));
        assertTrue(session.scopeRules().included.isEmpty());
        scenario.onActivity(
                a -> window(R.id.scope_screen).findViewById(R.id.scope_save).performClick());
        await(() -> session.scopeRules().included.equals(List.of("*.example.com")));
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_tools);
                    ((TabLayout) a.findViewById(R.id.tool_tabs)).getTabAt(0).select();
                    a.findViewById(R.id.history_filters).performClick();
                    View root = window(R.id.history_filter_apply);
                    ((MaterialSwitch) root.findViewWithTag("filter:scope")).setChecked(true);
                    root.findViewById(R.id.history_filter_apply).performClick();
                });
        await(() -> !session.historySnapshot().loading());
        assertEquals(1, session.historySnapshot().total());
        assertEquals("scope-ui-in", session.historySnapshot().items().get(0).id());
        scenario.recreate();
        await(() -> !session.historySnapshot().loading());
        assertEquals(1, session.historySnapshot().total());
        scenario.onActivity(
                a -> {
                    RulesTestNavigation.open(a, R.id.rules_scope);
                    window(R.id.scope_screen).findViewWithTag("scope:add:out").performClick();
                });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        scenario.onActivity(
                a -> {
                    View prompt = window(R.id.scope_target);
                    ((EditText) prompt.findViewById(R.id.scope_target))
                            .setText("private.example.com");
                    text(prompt, "Save").performClick();
                });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(300);
        var bitmap =
                InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (OutputStream out =
                new FileOutputStream(
                        new File(
                                InstrumentationRegistry.getInstrumentation()
                                        .getTargetContext()
                                        .getCacheDir(),
                                "scope-qa.png"))) {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
        }
        bitmap.recycle();
        scenario.onActivity(
                a -> {
                    text(window(R.id.scope_screen), "private.example.com").performClick();
                });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        scenario.onActivity(
                a -> {
                    View prompt = window(R.id.scope_target);
                    ((EditText) prompt.findViewById(R.id.scope_target))
                            .setText("secret.example.com");
                    text(prompt, "Save").performClick();
                    window(R.id.scope_screen).findViewById(R.id.scope_save).performClick();
                });
        await(() -> session.scopeRules().excluded.equals(List.of("secret.example.com")));
        scenario.onActivity(
                a -> {
                    RulesTestNavigation.open(a, R.id.rules_scope);
                    View root = window(R.id.scope_screen);
                    ArrayList<View> matches = new ArrayList<>();
                    root.findViewsWithText(
                            matches,
                            "Remove secret.example.com",
                            View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
                    assertEquals(1, matches.size());
                    matches.get(0).performClick();
                    root.findViewById(R.id.scope_save).performClick();
                });
        await(() -> session.scopeRules().excluded.isEmpty());
    }

    @Test
    public void interceptScopeBypassesExcludedTrafficAndReleasesPendingWhenRulesChange()
            throws Exception {
        try (ServerSocket origin = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            var server =
                    CompletableFuture.runAsync(
                            () -> {
                                try {
                                    for (int i = 0; i < 5; i++)
                                        try (Socket socket = origin.accept()) {
                                            readHead(socket.getInputStream());
                                            socket.getOutputStream()
                                                    .write(
                                                            "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nOK"
                                                                    .getBytes(
                                                                            StandardCharsets
                                                                                    .US_ASCII));
                                        }
                                } catch (IOException e) {
                                    throw new CompletionException(e);
                                }
                            });
            String root = "http://127.0.0.1:" + origin.getLocalPort();
            session.saveScope(
                            session.projectId(),
                            new ScopeRules(List.of(root + "/api"), List.of(root + "/api/private")),
                            true)
                    .get();
            session.startProxy();
            session.engine.setInterceptionPolicy(
                    new InterceptPolicy(true, false, "", true, session.scopeRules()));
            session.engine.setIntercept(true);
            assertTrue(proxyGet(root + "/api/private").get(5, TimeUnit.SECONDS).contains("200 OK"));
            assertTrue(session.engine.pending().isEmpty());
            var held = proxyGet(root + "/api/public");
            await(() -> session.engine.pending().size() == 1);
            assertFalse(held.isDone());
            session.saveScope(
                            session.projectId(),
                            new ScopeRules(List.of("other.test"), List.of()),
                            null)
                    .get();
            assertTrue(held.get(5, TimeUnit.SECONDS).contains("200 OK"));
            assertTrue(session.engine.pending().isEmpty());
            assertTrue(proxyGet(root + "/api/public").get(5, TimeUnit.SECONDS).contains("200 OK"));
            session.saveScope(
                            session.projectId(),
                            new ScopeRules(List.of(root + "/api"), List.of(root + "/api/private")),
                            true)
                    .get();
            session.engine.setInterceptionPolicy(
                    new InterceptPolicy(false, true, "", true, session.scopeRules()));
            assertTrue(proxyGet(root + "/api/private").get(5, TimeUnit.SECONDS).contains("200 OK"));
            var response = proxyGet(root + "/api/public");
            await(
                    () ->
                            session.engine.pending().stream()
                                    .anyMatch(ProxyEngine.Pending::responseStage));
            assertFalse(response.isDone());
            session.saveScope(session.projectId(), null, false).get();
            assertFalse(session.engine.interceptionPolicy().inScope());
            assertFalse(response.isDone());
            session.engine.setIntercept(false);
            assertTrue(response.get(5, TimeUnit.SECONDS).contains("200 OK"));
            server.get(5, TimeUnit.SECONDS);
        } finally {
            session.engine.setIntercept(false);
        }
    }

    private CompletableFuture<String> proxyGet(String url) {
        return CompletableFuture.supplyAsync(
                () -> {
                    try (Socket socket = new Socket("127.0.0.1", session.proxyPort())) {
                        socket.setSoTimeout(8000);
                        socket.getOutputStream()
                                .write(
                                        ("GET "
                                                        + url
                                                        + " HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n")
                                                .getBytes(StandardCharsets.US_ASCII));
                        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                        byte[] buffer = new byte[1024];
                        int n;
                        while ((n = socket.getInputStream().read(buffer)) != -1)
                            bytes.write(buffer, 0, n);
                        return bytes.toString(StandardCharsets.US_ASCII.name());
                    } catch (IOException e) {
                        throw new CompletionException(e);
                    }
                });
    }
}

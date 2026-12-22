package io.frankheat.gingersnap;

import android.view.*;
import android.widget.*;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import org.junit.Test;
import org.junit.Before;
import org.junit.After;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.MatchReplace.*;

@android.annotation.TargetApi(29)
@androidx.test.filters.SdkSuppress(minSdkVersion = 29)
public class MatchReplaceFlowTest {
    @org.junit.Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();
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

    private static void await(BooleanSupplier condition) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (System.nanoTime() < end) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(20);
        }
        assertTrue(condition.getAsBoolean());
    }

    private View window(String tag) {
        return android.view.inspector.WindowInspector.getGlobalWindowViews().stream()
                .filter(v -> v.findViewWithTag(tag) != null)
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing " + tag));
    }

    private void open() {
        scenario.onActivity(
                a -> {
                    RulesTestNavigation.open(a, R.id.rules_match_replace);
                });
    }

    private Rule replace() {
        return new Rule(
                "test-rule",
                "JSON change",
                true,
                Set.of(Tool.PROXY, Tool.REPEATER, Tool.INTRUDER),
                Direction.BOTH,
                Location.BODY,
                Field.VALUE,
                Operation.REPLACE,
                "",
                "original",
                "modified",
                true,
                false);
    }

    @Test
    public void bodyRuleIgnoresHiddenHeaderName() throws Exception {
        session.saveMatchReplace(session.projectId(), List.of()).get();
        scenario = ActivityScenario.launch(MainActivity.class);
        open();
        scenario.onActivity(
                a -> {
                    window("mr_add").findViewWithTag("mr_add").performClick();
                    View form = window("mr_save_rule");
                    ((EditText) form.findViewWithTag("mr_Header name (optional)"))
                            .setText("invalid header");
                    form.findViewWithTag("body").performClick();
                    form.findViewWithTag("mr_save_rule").performClick();
                });
        await(() -> session.matchReplace().rules.size() == 1);
        Rule rule = session.matchReplace().rules.get(0);
        assertEquals(Location.BODY, rule.location());
        assertEquals("", rule.headerName());
    }

    @Test
    public void actualRuleEditorSurvivesRotationAndSavesImmediately() throws Exception {
        session.saveMatchReplace(session.projectId(), List.of()).get();
        scenario = ActivityScenario.launch(MainActivity.class);
        open();
        scenario.onActivity(
                a -> {
                    View root = window("mr_add");
                    root.findViewWithTag("mr_add").performClick();
                    View form = window("mr_save_rule");
                    ((EditText) form.findViewWithTag("mr_Name")).setText("Remove app header");
                    ((EditText) form.findViewWithTag("mr_Header name (optional)"))
                            .setText("X-Requested-With");
                    ((EditText) form.findViewWithTag("mr_Replacement")).setText("two\nlines");
                    ((View) form.findViewWithTag("remove header")).performClick();
                });
        scenario.recreate();
        await(
                () ->
                        android.view.inspector.WindowInspector.getGlobalWindowViews().stream()
                                .anyMatch(v -> v.findViewWithTag("mr_save_rule") != null));
        scenario.onActivity(
                a -> {
                    View form = window("mr_save_rule");
                    assertEquals(
                            "Remove app header",
                            ((EditText) form.findViewWithTag("mr_Name")).getText().toString());
                    form.findViewWithTag("mr_save_rule").performClick();
                });
        await(() -> session.matchReplace().rules.size() == 1);
        scenario.recreate();
        await(
                () ->
                        android.view.inspector.WindowInspector.getGlobalWindowViews().stream()
                                .anyMatch(v -> v.findViewWithTag("mr_add") != null));
        scenario.onActivity(a -> assertNull(window("mr_add").findViewWithTag("mr_apply")));
        Rule rule = session.matchReplace().rules.get(0);
        assertEquals(Operation.REMOVE_HEADER, rule.operation());
        assertEquals("X-Requested-With", rule.headerName());
        String owner = session.projectId();
        session.closeProject().get(10, TimeUnit.SECONDS);
        session.openProject(owner).get(10, TimeUnit.SECONDS);
        assertEquals(List.of(rule), session.matchReplace().rules);
    }

    @Test
    public void interceptCanInspectOriginalAndForwardModifiedForBothStages() throws Exception {
        Rule rule =
                new Rule(
                        "header",
                        "Header",
                        true,
                        Set.of(Tool.PROXY),
                        Direction.BOTH,
                        Location.HEADERS,
                        Field.VALUE,
                        Operation.SET_HEADER,
                        "X-Rule",
                        "",
                        "modified",
                        true,
                        false);
        session.saveMatchReplace(session.projectId(), List.of(rule)).get();
        session.startProxy();
        session.engine.setInterceptionPolicy(new InterceptPolicy(true, true, ""));
        session.engine.setIntercept(true);
        try (ServerSocket server = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))) {
            var upstream =
                    CompletableFuture.runAsync(
                            () -> {
                                try (Socket socket = server.accept()) {
                                    Head request = readHead(socket.getInputStream());
                                    assertEquals("modified", request.get("X-Rule"));
                                    writeResponse(
                                            socket.getOutputStream(),
                                            new Response(
                                                    200,
                                                    "OK",
                                                    List.of(
                                                            new Header(
                                                                    "Content-Type", "text/plain")),
                                                    "body".getBytes(StandardCharsets.UTF_8)),
                                            false);
                                } catch (IOException e) {
                                    throw new CompletionException(e);
                                }
                            });
            scenario = ActivityScenario.launch(MainActivity.class);
            scenario.onActivity(
                    a -> {
                        ((BottomNavigationView) a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_tools);
                        var tabs =
                                (com.google.android.material.tabs.TabLayout)
                                        a.findViewById(R.id.tool_tabs);
                        for (int i = 0; i < tabs.getTabCount(); i++)
                            if (tabs.getTabAt(i).getTag() == ToolLayout.Tool.INTERCEPT)
                                tabs.getTabAt(i).select();
                    });
            var client =
                    CompletableFuture.supplyAsync(
                            () -> {
                                try (Socket socket =
                                        new Socket("127.0.0.1", session.engine.port())) {
                                    socket.setSoTimeout(12000);
                                    socket.getOutputStream()
                                            .write(
                                                    ("GET http://127.0.0.1:"
                                                                    + server.getLocalPort()
                                                                    + "/ HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n")
                                                            .getBytes(StandardCharsets.US_ASCII));
                                    Head head = readHead(socket.getInputStream());
                                    assertEquals("modified", head.get("X-Rule"));
                                    return new String(
                                            readBody(socket.getInputStream(), head.headers(), true),
                                            StandardCharsets.UTF_8);
                                } catch (IOException e) {
                                    throw new CompletionException(e);
                                }
                            });
            await(() -> !session.engine.pending().isEmpty());
            awaitPicker("Modified request");
            RepeaterUi.options(scenario, R.id.intercept_version_picker);
            RepeaterUi.clickPrefix("Original request");
            awaitPicker("Original request");
            scenario.onActivity(a -> a.findViewById(R.id.forward).performClick());
            await(
                    () ->
                            session.engine.pending().stream()
                                    .anyMatch(ProxyEngine.Pending::responseStage));
            awaitPicker("Modified response");
            RepeaterUi.options(scenario, R.id.intercept_version_picker);
            RepeaterUi.clickPrefix("Original response");
            awaitPicker("Original response");
            scenario.onActivity(a -> a.findViewById(R.id.forward).performClick());
            assertEquals("body", client.get(8, TimeUnit.SECONDS));
            upstream.get(8, TimeUnit.SECONDS);
        } finally {
            session.engine.setIntercept(false);
        }
    }

    private void awaitPicker(String label) throws Exception {
        await(
                () -> {
                    java.util.concurrent.atomic.AtomicBoolean found =
                            new java.util.concurrent.atomic.AtomicBoolean();
                    scenario.onActivity(
                            a -> {
                                TextView picker = a.findViewById(R.id.intercept_version_picker);
                                found.set(
                                        picker != null
                                                && picker.isShown()
                                                && label.contentEquals(picker.getText()));
                            });
                    return found.get();
                });
    }

    @Test
    public void togglesOrderingAndDeletionApplyWithoutAnExtraSave() throws Exception {
        Rule first = replace();
        Rule second =
                new Rule(
                        "second",
                        "Second",
                        true,
                        first.tools(),
                        first.direction(),
                        first.location(),
                        first.field(),
                        first.operation(),
                        first.headerName(),
                        first.match(),
                        first.replacement(),
                        first.caseSensitive(),
                        first.inScope());
        session.saveMatchReplace(session.projectId(), List.of(first, second)).get();
        scenario = ActivityScenario.launch(MainActivity.class);
        open();
        scenario.onActivity(
                a ->
                        window("mr_enabled:test-rule")
                                .findViewWithTag("mr_enabled:test-rule")
                                .performClick());
        await(() -> !session.matchReplace().rules.get(0).enabled());
        awaitReady();
        scenario.onActivity(
                a ->
                        window("mr_options:second")
                                .findViewWithTag("mr_options:second")
                                .performClick());
        RepeaterUi.clickPrefix("Move up");
        await(() -> session.matchReplace().rules.get(0).id().equals("second"));
        awaitReady();
        scenario.onActivity(
                a ->
                        window("mr_options:second")
                                .findViewWithTag("mr_options:second")
                                .performClick());
        RepeaterUi.click("Delete");
        RepeaterUi.click("Delete");
        await(() -> session.matchReplace().rules.size() == 1);
        assertEquals("test-rule", session.matchReplace().rules.get(0).id());
        assertFalse(session.matchReplace().rules.get(0).enabled());
        scenario.recreate();
        awaitReady();
        scenario.onActivity(a -> assertNull(window("mr_add").findViewWithTag("mr_apply")));
    }

    @Test
    public void rotationDuringAnAutomaticSaveRestoresTheCommittedState() throws Exception {
        session.saveMatchReplace(session.projectId(), List.of(replace())).get();
        scenario = ActivityScenario.launch(MainActivity.class);
        open();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        var queued =
                session.intruderJob(
                        () -> {
                            entered.countDown();
                            if (!release.await(8, TimeUnit.SECONDS))
                                throw new IOException("Test gate timed out");
                            return null;
                        });
        assertTrue(entered.await(3, TimeUnit.SECONDS));
        try {
            scenario.onActivity(
                    a ->
                            window("mr_enabled:test-rule")
                                    .findViewWithTag("mr_enabled:test-rule")
                                    .performClick());
            scenario.recreate();
            release.countDown();
            queued.get(3, TimeUnit.SECONDS);
            await(() -> !session.matchReplace().rules.get(0).enabled());
            awaitReady();
            scenario.onActivity(
                    a ->
                            assertFalse(
                                    ((android.widget.CompoundButton)
                                                    window("mr_enabled:test-rule")
                                                            .findViewWithTag(
                                                                    "mr_enabled:test-rule"))
                                            .isChecked()));
        } finally {
            release.countDown();
        }
    }

    private void awaitReady() throws Exception {
        await(
                () -> {
                    java.util.concurrent.atomic.AtomicBoolean ready =
                            new java.util.concurrent.atomic.AtomicBoolean();
                    scenario.onActivity(
                            a -> {
                                try {
                                    View add = window("mr_add").findViewWithTag("mr_add");
                                    var editorField =
                                            MainActivity.class.getDeclaredField(
                                                    "matchReplaceEditor");
                                    editorField.setAccessible(true);
                                    var savingField =
                                            MatchReplaceEditor.class.getDeclaredField("saving");
                                    savingField.setAccessible(true);
                                    ready.set(
                                            add.isEnabled()
                                                    && !savingField.getBoolean(editorField.get(a)));
                                } catch (AssertionError ignored) {
                                } catch (ReflectiveOperationException e) {
                                    throw new RuntimeException(e);
                                }
                            });
                    return ready.get();
                });
    }

    @Test
    public void projectRulesAreIsolatedAndStaleEditorsCannotSaveIntoAnotherProject()
            throws Exception {
        String owner = session.projectId();
        session.saveMatchReplace(owner, List.of(replace())).get();
        String other = session.createProject("Match replacement isolation").get().id();
        try {
            session.openProject(other).get();
            assertEquals(List.of(privacyHeaderRule()), session.matchReplace().rules);
            try {
                session.saveMatchReplace(owner, List.of()).get();
                fail();
            } catch (ExecutionException expected) {
                assertTrue(expected.getCause() instanceof IllegalStateException);
            }
            session.openProject(owner).get();
            assertEquals("test-rule", session.matchReplace().rules.get(0).id());
        } finally {
            session.openProject(owner).get();
            session.deleteProject(other).get();
        }
    }

    @Test
    public void modifiedMessagesAndOriginalsSurviveHistoryPersistence() throws Exception {
        session.saveMatchReplace(session.projectId(), List.of(replace())).get();
        try (ServerSocket server = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))) {
            var upstream =
                    CompletableFuture.runAsync(
                            () -> {
                                try (Socket socket = server.accept()) {
                                    Head head = readHead(socket.getInputStream());
                                    byte[] body =
                                            readBody(
                                                    socket.getInputStream(), head.headers(), false);
                                    assertEquals(
                                            "modified", new String(body, StandardCharsets.UTF_8));
                                    writeResponse(
                                            socket.getOutputStream(),
                                            new Response(
                                                    200,
                                                    "OK",
                                                    List.of(
                                                            new Header(
                                                                    "Content-Type", "text/plain")),
                                                    "original".getBytes(StandardCharsets.UTF_8)),
                                            false);
                                } catch (IOException e) {
                                    throw new CompletionException(e);
                                }
                            });
            Request request =
                    new Request(
                            "POST",
                            URI.create("http://127.0.0.1:" + server.getLocalPort() + "/"),
                            List.of(new Header("Content-Type", "text/plain")),
                            "original".getBytes(StandardCharsets.UTF_8));
            var exchange = session.engine.replay(request);
            upstream.get(8, TimeUnit.SECONDS);
            session.flush().get();
            var saved = session.exchange(session.projectId(), exchange.id()).get();
            assertEquals("modified", new String(saved.request().body(), StandardCharsets.UTF_8));
            assertEquals(
                    "original", new String(saved.originalRequest().body(), StandardCharsets.UTF_8));
            assertEquals("modified", new String(saved.response().body(), StandardCharsets.UTF_8));
            assertEquals(
                    "original",
                    new String(saved.originalResponse().body(), StandardCharsets.UTF_8));
        }
    }

    @Test
    public void privacyPresetDeletionAndDisabledStateSurviveProjectReopen() throws Exception {
        String owner = session.projectId();
        assertEquals(List.of(privacyHeaderRule()), session.matchReplace().rules);
        session.saveMatchReplace(owner, List.of(privacyHeaderRule().enabled(false))).get();
        session.closeProject().get();
        session.openProject(owner).get();
        assertFalse(session.matchReplace().rules.get(0).enabled());
        session.saveMatchReplace(owner, List.of()).get();
        session.closeProject().get();
        session.openProject(owner).get();
        assertTrue(session.matchReplace().rules.isEmpty());
    }

    @Test
    public void legacyPrivacyMigrationPreservesCustomRulesAndRunsOnlyOnce() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String database = "privacy-" + UUID.randomUUID() + ".db";
        File folder = new File(context.getNoBackupFilesDir(), database + "-bodies");
        try (HistoryStore store = new HistoryStore(context, database)) {
            assertEquals(List.of(privacyHeaderRule()), store.matchReplace("fresh"));
            File legacy = new File(folder, "legacy-workspace-match-replace");
            java.nio.file.Files.write(
                    legacy.toPath(),
                    MatchReplaceCodec.encode(List.of(replace()))
                            .toString()
                            .getBytes(StandardCharsets.UTF_8));
            assertEquals(List.of(replace(), privacyHeaderRule()), store.matchReplace("legacy"));
            store.saveMatchReplace("legacy", List.of(replace()));
            assertEquals(List.of(replace()), store.matchReplace("legacy"));
            File empty = new File(folder, "empty-workspace-match-replace");
            java.nio.file.Files.write(empty.toPath(), "[]".getBytes(StandardCharsets.UTF_8));
            assertEquals(List.of(privacyHeaderRule()), store.matchReplace("empty"));
            List<Rule> full = new ArrayList<>();
            for (int n = 0; n < 100; n++)
                full.add(
                        new Rule(
                                "custom-" + n,
                                "Custom",
                                true,
                                Set.of(Tool.PROXY),
                                Direction.REQUEST,
                                Location.HEADERS,
                                Field.VALUE,
                                Operation.REMOVE_HEADER,
                                "X-Test",
                                "",
                                "",
                                true,
                                false));
            File saturated = new File(folder, "full-workspace-match-replace");
            java.nio.file.Files.write(
                    saturated.toPath(),
                    MatchReplaceCodec.encode(full).toString().getBytes(StandardCharsets.UTF_8));
            assertEquals(full, store.matchReplace("full"));
        } finally {
            if (folder.isDirectory()) for (File file : folder.listFiles()) file.delete();
            folder.delete();
            context.deleteDatabase(database);
        }
    }

    @Test
    public void browserPrivacyHeaderIsRemovedOnTheWireAndToggleRestoresIt() throws Exception {
        assertEquals(List.of(privacyHeaderRule()), session.matchReplace().rules);
        session.startProxy();
        session.engine.setIntercept(false);
        scenario = ActivityScenario.launch(MainActivity.class);
        await(
                () -> {
                    boolean[] ready = {false};
                    scenario.onActivity(
                            a -> {
                                ready[0] = a.browserRouteStatus().ready();
                            });
                    return ready[0];
                });
        ExecutorService io = Executors.newSingleThreadExecutor();
        try (ServerSocket origin = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            origin.setSoTimeout(10000);
            for (int attempt = 0; attempt < 3; attempt++) {
                boolean enabled = attempt != 2;
                String value = attempt == 1 ? "XMLHttpRequest" : "io.frankheat.gingersnap";
                session.saveMatchReplace(
                                session.projectId(), List.of(privacyHeaderRule().enabled(enabled)))
                        .get();
                String url = "http://127.0.0.1:" + origin.getLocalPort() + "/privacy-" + attempt;
                Future<Head> received =
                        io.submit(
                                () -> {
                                    while (true) {
                                        try (Socket socket = origin.accept()) {
                                            socket.setSoTimeout(5000);
                                            Head head = readHead(socket.getInputStream());
                                            boolean target =
                                                    head.line().contains(URI.create(url).getPath());
                                            writeResponse(
                                                    socket.getOutputStream(),
                                                    new Response(
                                                            200,
                                                            "OK",
                                                            List.of(
                                                                    new Header(
                                                                            "Content-Type",
                                                                            "text/html"),
                                                                    new Header(
                                                                            "Cache-Control",
                                                                            "no-store")),
                                                            "<html><head><link rel=icon href=data:,></head><body>privacy fixture</body></html>"
                                                                    .getBytes(
                                                                            StandardCharsets
                                                                                    .UTF_8)),
                                                    false);
                                            if (target) return head;
                                        }
                                    }
                                });
                scenario.onActivity(
                        a -> {
                            ((BottomNavigationView) a.findViewById(R.id.navigation))
                                    .setSelectedItemId(R.id.nav_browser);
                            a.browserTabs
                                    .active()
                                    .view
                                    .loadUrl(url, Map.of("x-ReQuEsTeD-wItH", value));
                        });
                Head head = received.get(12, TimeUnit.SECONDS);
                assertEquals(
                        enabled && value.equals("io.frankheat.gingersnap") ? "" : value,
                        head.get("X-Requested-With"));
                await(
                        () ->
                                session.history().stream()
                                        .anyMatch(
                                                e ->
                                                        e.request().uri().toString().equals(url)
                                                                && e.response() != null));
                var exchange =
                        session.history().stream()
                                .filter(
                                        e ->
                                                e.request().uri().toString().equals(url)
                                                        && e.response() != null)
                                .findFirst()
                                .orElseThrow();
                if (attempt == 0) {
                    session.flush().get();
                    exchange = session.exchange(session.projectId(), exchange.id()).get();
                    assertNotNull(exchange.originalRequest());
                    assertEquals(
                            "io.frankheat.gingersnap",
                            header(exchange.originalRequest().headers(), "X-Requested-With"));
                    assertEquals("", header(exchange.request().headers(), "X-Requested-With"));
                }
            }
        } finally {
            io.shutdownNow();
        }
    }

    @Test
    public void togglingRuleKeepsListAndSwitchStableDuringAndAfterSave() throws Exception {
        session.saveMatchReplace(session.projectId(), List.of(replace())).get();
        scenario = ActivityScenario.launch(MainActivity.class);
        open();
        android.widget.CompoundButton[] toggle = {null};
        View[] row = {null}, add = {null};
        int[] top = {0};
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        var queued =
                session.intruderJob(
                        () -> {
                            entered.countDown();
                            if (!release.await(8, TimeUnit.SECONDS))
                                throw new IOException("Test gate timed out");
                            return null;
                        });
        assertTrue(entered.await(3, TimeUnit.SECONDS));
        try {
            scenario.onActivity(
                    a -> {
                        toggle[0] =
                                (android.widget.CompoundButton)
                                        window("mr_enabled:test-rule")
                                                .findViewWithTag("mr_enabled:test-rule");
                        row[0] = (View) toggle[0].getParent();
                        add[0] = window("mr_add").findViewWithTag("mr_add");
                        top[0] = row[0].getTop();
                        toggle[0].performClick();
                        assertFalse(toggle[0].isChecked());
                        assertTrue(toggle[0].isEnabled());
                        assertTrue(add[0].isEnabled());
                    });
            release.countDown();
            queued.get(3, TimeUnit.SECONDS);
            await(() -> !session.matchReplace().rules.get(0).enabled());
            awaitReady();
            scenario.onActivity(
                    a -> {
                        View current =
                                window("mr_enabled:test-rule")
                                        .findViewWithTag("mr_enabled:test-rule");
                        assertSame(toggle[0], current);
                        assertSame(row[0], current.getParent());
                        assertSame(add[0], window("mr_add").findViewWithTag("mr_add"));
                        assertEquals(top[0], row[0].getTop());
                        assertFalse(toggle[0].isChecked());
                        toggle[0].performClick();
                    });
            await(() -> session.matchReplace().rules.get(0).enabled());
            awaitReady();
            scenario.onActivity(
                    a -> {
                        assertSame(
                                toggle[0],
                                window("mr_enabled:test-rule")
                                        .findViewWithTag("mr_enabled:test-rule"));
                        assertTrue(toggle[0].isChecked());
                    });
        } finally {
            release.countDown();
        }
    }

    @Test
    public void highlightingPreferenceRoundTripsAndLegacyPrivacyDefaultsQuietly() throws Exception {
        var normal = replace();
        var preset = privacyHeaderRule();
        var encoded = MatchReplaceCodec.encode(List.of(normal, preset));
        assertTrue(MatchReplaceCodec.decode(encoded).get(0).highlightChanges());
        assertFalse(MatchReplaceCodec.decode(encoded).get(1).highlightChanges());
        encoded.getJSONObject(0).remove("highlight");
        encoded.getJSONObject(1).remove("highlight");
        var migrated = MatchReplaceCodec.decode(encoded);
        assertTrue(migrated.get(0).highlightChanges());
        assertFalse(migrated.get(1).highlightChanges());
        var highlighted =
                new Rule(
                        preset.id(),
                        preset.name(),
                        true,
                        preset.tools(),
                        preset.direction(),
                        preset.location(),
                        preset.field(),
                        preset.operation(),
                        preset.headerName(),
                        preset.match(),
                        preset.replacement(),
                        preset.caseSensitive(),
                        preset.inScope(),
                        true);
        assertTrue(
                MatchReplaceCodec.decode(MatchReplaceCodec.encode(List.of(highlighted)))
                        .get(0)
                        .highlightChanges());
        String owner = session.projectId();
        session.saveMatchReplace(owner, List.of(preset)).get();
        session.closeProject().get();
        session.openProject(owner).get();
        assertFalse(session.matchReplace().rules.get(0).highlightChanges());
    }

    @Test
    public void highlightingSwitchSurvivesRotationAndSaving() throws Exception {
        String owner = session.projectId();
        session.saveMatchReplace(owner, List.of(privacyHeaderRule())).get();
        scenario = ActivityScenario.launch(MainActivity.class);
        open();
        scenario.onActivity(
                a ->
                        window("mr_options:privacy-requested-with")
                                .findViewWithTag("mr_options:privacy-requested-with")
                                .performClick());
        RepeaterUi.click("Edit");
        scenario.onActivity(
                a -> {
                    var toggle =
                            (android.widget.CompoundButton)
                                    window("mr_highlight").findViewWithTag("mr_highlight");
                    assertFalse(toggle.isChecked());
                    toggle.setChecked(true);
                });
        scenario.recreate();
        scenario.onActivity(
                a ->
                        assertTrue(
                                ((android.widget.CompoundButton)
                                                window("mr_highlight")
                                                        .findViewWithTag("mr_highlight"))
                                        .isChecked()));
        scenario.onActivity(
                a -> window("mr_save_rule").findViewWithTag("mr_save_rule").performClick());
        awaitReady();
        assertTrue(session.matchReplace().rules.get(0).highlightChanges());
        session.closeProject().get();
        session.openProject(owner).get();
        assertTrue(session.matchReplace().rules.get(0).highlightChanges());
    }
}

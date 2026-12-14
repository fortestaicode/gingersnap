package io.frankheat.gingersnap;

import android.content.*;
import android.database.sqlite.SQLiteDatabase;
import android.os.Bundle;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.*;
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
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.*;

@RunWith(AndroidJUnit4.class)
public class ProjectFlowTest {
    @Rule public final IsolatedProjectRule isolatedProject = new IsolatedProjectRule();
    private Context context;
    private HistoryStore store;
    private String dbName;

    @Before
    public void setup() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        dbName = "projects-test-" + UUID.randomUUID() + ".db";
        store = new HistoryStore(context, dbName);
    }

    @After
    public void cleanup() throws Exception {
        store.close();
        context.deleteDatabase(dbName);
        File directory = new File(context.getNoBackupFilesDir(), dbName + "-bodies");
        if (directory.exists())
            try (var paths = Files.walk(directory.toPath())) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toList())
                    Files.deleteIfExists(p);
            }
    }

    private Exchange exchange(String id, long time, String path, byte[] body, String state)
            throws Exception {
        return new Exchange(
                id,
                time,
                "Repeater",
                new Request(
                        "POST",
                        uri("http://example.com/" + path),
                        List.of(new Header("X-Token", "keep-me")),
                        body),
                state.equals("Completed")
                        ? new Response(
                                201,
                                "Created",
                                List.of(new Header("Content-Type", "application/octet-stream")),
                                body)
                        : null,
                state,
                12,
                "");
    }

    @Test
    public void workspaceAndRepeaterRecoverAtomicBackupsWithoutDependingOnHistory()
            throws Exception {
        var tabs = new RepeaterTabs(Workspace.empty().repeater());
        var tab = tabs.selected();
        tab.responseId = "cleared-capture";
        tab.response = "retained preview";
        Workspace workspace = Workspace.empty().withRepeater(tabs.snapshot());
        store.saveWorkspace(
                "default", workspace); // A deleted capture must not make saving drafts fail.
        byte[] bytes = {0, 1, (byte) 255};
        store.saveRepeaterResponse("default", tab.id, new Response(200, "OK", List.of(), bytes));
        File directory = new File(context.getNoBackupFilesDir(), dbName + "-bodies");
        File response = new File(directory, "default-workspace-repeater-" + tab.id);
        Files.move(response.toPath(), new File(response.getPath() + ".bak").toPath());
        store.saveWorkspace(
                "default", workspace); // Cleanup must retain a selected tab's recoverable backup.
        File draft = new File(directory, "default-workspace");
        Files.move(draft.toPath(), new File(draft.getPath() + ".bak").toPath());
        assertEquals(tab.id, store.workspace("default").repeater().selected());
        assertArrayEquals(bytes, store.repeaterResponse("default", tab.id).body());
    }

    @Test
    public void archiveKeepsAllBodiesBeyondOldLimitsAndPagesWithoutDuplicates() throws Exception {
        byte[] body = new byte[192 * 1024];
        Arrays.fill(body, (byte) 71);
        for (int i = 0; i < 205; i++)
            store.save(
                    exchange(
                            String.format(Locale.ROOT, "row-%03d", i),
                            1000,
                            "request-" + i,
                            body,
                            "Completed"));
        assertEquals(205, store.count("default", ""));
        assertTrue(store.projects().get(0).bytes() > 32L * 1024 * 1024);
        Set<String> ids = new HashSet<>();
        Exchange before = null;
        while (true) {
            List<Exchange> page = store.page("default", "", before);
            if (page.isEmpty()) break;
            for (Exchange x : page) {
                assertTrue(ids.add(x.id()));
                assertEquals(0, x.request().body().length);
                assertEquals(2L * body.length, x.bytes());
                assertEquals(body.length, x.responseBytes());
            }
            before = page.get(page.size() - 1);
        }
        assertEquals(205, ids.size());
        assertArrayEquals(body, store.get("default", "row-000").response().body());
        assertEquals(1, store.count("default", "request-204"));
        assertTrue(
                store.page("default", "request-204", null)
                        .get(0)
                        .request()
                        .uri()
                        .toString()
                        .endsWith("request-204"));
        store.save(exchange("literal", 2000, "a_%25", new byte[0], "Completed"));
        assertEquals(1, store.count("default", "_%"));
        assertEquals(0, store.count("default", "not-there"));
    }

    @Test
    public void pagedResponseLengthSurvivesReopenWithoutLoadingBodies() throws Exception {
        Exchange value =
                new Exchange(
                        "length",
                        1,
                        "Repeater",
                        new Request(
                                "POST",
                                uri("http://example.com/file.json?a=1"),
                                List.of(),
                                new byte[29]),
                        new Response(200, "OK", List.of(), new byte[7]),
                        "Completed",
                        12,
                        "");
        store.save(value);
        store.close();
        store = new HistoryStore(context, dbName);
        Exchange page = store.page("default", "", null).get(0);
        assertEquals(36, page.bytes());
        assertEquals(7, page.responseBytes());
        assertEquals(0, page.response().body().length);
        assertEquals(7, page.summary().responseBytes());
        assertEquals(7, store.get("default", "length").responseBytes());
    }

    @Test
    public void captureNumbersAreSequentialPerProjectStableAcrossUpdatesRestartAndClear()
            throws Exception {
        var a = store.createProject("Numbers A");
        var b = store.createProject("Numbers B");
        byte[] body = {1, 2, 3};
        assertEquals(1, store.save(a.id(), exchange("first", 1, "first", body, "Pending")));
        assertEquals(1, store.save(a.id(), exchange("first", 1, "first", body, "Completed")));
        assertEquals(2, store.save(a.id(), exchange("second", 1, "second", body, "Completed")));
        assertEquals(
                1, store.save(b.id(), exchange("other-project", 1, "other", body, "Completed")));
        store.close();
        store = new HistoryStore(context, dbName);
        assertEquals(1, store.get(a.id(), "first").sequenceNumber());
        assertEquals(2, store.page(a.id(), "", null).get(0).sequenceNumber());
        assertEquals(1, store.page(a.id(), "first", null).get(0).sequenceNumber());
        store.clear(a.id());
        assertEquals(0, store.count(a.id(), ""));
        assertEquals(3, store.save(a.id(), exchange("third", 2, "third", body, "Completed")));
        assertEquals(1, store.get(b.id(), "other-project").sequenceNumber());
    }

    @Test
    public void versionThreeMigrationNumbersExistingRowsWithoutChangingCaptures() throws Exception {
        store.close();
        context.deleteDatabase(dbName);
        File bodies = new File(context.getNoBackupFilesDir(), dbName + "-bodies");
        bodies.mkdirs();
        byte[] original = "legacy body".getBytes(StandardCharsets.UTF_8);
        Files.write(new File(bodies, "legacy-request").toPath(), original);
        try (SQLiteDatabase db = context.openOrCreateDatabase(dbName, 0, null)) {
            db.execSQL(
                    "CREATE TABLE history (id TEXT PRIMARY KEY,time INTEGER,source TEXT,method TEXT,url TEXT,request_headers TEXT,request_body BLOB,status INTEGER,reason TEXT,response_headers TEXT,response_body BLOB,state TEXT,duration INTEGER,error TEXT,bytes INTEGER,project_id TEXT NOT NULL DEFAULT 'default')");
            db.execSQL(
                    "CREATE TABLE projects (id TEXT PRIMARY KEY,name TEXT NOT NULL COLLATE NOCASE UNIQUE,created INTEGER NOT NULL,updated INTEGER NOT NULL)");
            db.execSQL(
                    "INSERT INTO projects VALUES('default','Default project',1,1),('other','Other',1,1)");
            for (String[] row :
                    List.of(
                            new String[] {"late", "20", "default"},
                            new String[] {"early", "10", "default"},
                            new String[] {"tie", "10", "default"},
                            new String[] {"other", "1", "other"}))
                db.execSQL(
                        "INSERT INTO history(id,time,source,method,url,request_headers,request_body,state,duration,error,bytes,project_id) VALUES(?,?,'Browser','POST','https://example.org/old?q=1','Host: example.org','legacy-request','Completed',12,'',11,?)",
                        new Object[] {row[0], Long.parseLong(row[1]), row[2]});
            db.setVersion(3);
        }
        store = new HistoryStore(context, dbName);
        assertEquals(1, store.get("default", "early").sequenceNumber());
        assertEquals(2, store.get("default", "tie").sequenceNumber());
        assertEquals(3, store.get("default", "late").sequenceNumber());
        assertEquals(1, store.get("other", "other").sequenceNumber());
        Exchange early = store.get("default", "early");
        assertArrayEquals(original, early.request().body());
        assertEquals("https://example.org/old?q=1", early.request().uri().toString());
        assertEquals("Browser", early.source());
        assertEquals(12, early.durationMs());
        assertEquals(11, early.bytes());
        assertEquals(4, store.save(exchange("new", 30, "new", new byte[0], "Completed")));
    }

    @Test
    public void http2ProtocolAndTrailersSurviveHistoryPagingRestartAndWorkspace() throws Exception {
        Request request =
                new Request(
                        "POST",
                        uri("https://example.org/h2"),
                        List.of(new Header("host", "example.org")),
                        new byte[] {0, 1, 2},
                        Protocol.HTTP_2,
                        List.of(new Header("x-request-end", "yes")));
        Response response =
                new Response(
                        200,
                        "",
                        List.of(new Header("content-type", "application/octet-stream")),
                        new byte[] {3, 4, 5},
                        Protocol.HTTP_2,
                        List.of(new Header("grpc-status", "0")));
        store.save(new Exchange("h2", 1, "Repeater", request, response, "Completed", 12, ""));
        store.saveWorkspace(
                "default",
                new Workspace(
                        "https://example.org",
                        "https://example.org/h2",
                        request.raw(),
                        "",
                        request,
                        response.preview()));
        store.close();
        store = new HistoryStore(context, dbName);
        Exchange full = store.get("default", "h2"), page = store.page("default", "", null).get(0);
        assertEquals(Protocol.HTTP_2, page.request().protocol());
        assertEquals(Protocol.HTTP_2, page.response().protocol());
        assertEquals(Protocol.HTTP_2, page.summary().response().protocol());
        assertEquals(1, page.sequenceNumber());
        assertEquals(request.trailers(), full.request().trailers());
        assertEquals(response.trailers(), full.response().trailers());
        assertArrayEquals(request.body(), full.request().body());
        assertArrayEquals(response.body(), full.response().body());
        Request restored = store.workspace("default").original();
        assertEquals(Protocol.HTTP_2, restored.protocol());
        assertEquals(request.trailers(), restored.trailers());
        assertArrayEquals(request.body(), restored.body());
    }

    @Test
    public void projectsIsolateClearDeleteWorkspaceAndLateWrites() throws Exception {
        var a = store.createProject("Alpha");
        var b = store.createProject("Beta");
        byte[] binary = {0, 1, (byte) 255, 13, 10};
        store.save(a.id(), exchange("alpha", 1, "alpha", binary, "Completed"));
        store.save(b.id(), exchange("beta", 2, "beta", binary, "Completed"));
        Workspace draft =
                new Workspace(
                        "https://example.org/",
                        "http://example.com/draft",
                        "invalid raw draft 🚀",
                        "example.org",
                        new Request("POST", uri("http://example.com/draft"), List.of(), binary),
                        "last response");
        store.saveWorkspace(a.id(), draft);
        store.saveWorkspace(b.id(), draft);
        store.clear(a.id());
        assertEquals(0, store.count(a.id(), ""));
        assertEquals(1, store.count(b.id(), ""));
        assertArrayEquals(binary, store.get(b.id(), "beta").request().body());
        assertEquals("keep-me", store.get(b.id(), "beta").request().headers().get(0).value());
        store.close();
        store = new HistoryStore(context, dbName);
        assertEquals(draft.repeaterRaw(), store.workspace(a.id()).repeaterRaw());
        assertArrayEquals(binary, store.workspace(a.id()).original().body());
        store.deleteProject(a.id());
        store.save(a.id(), exchange("late", 3, "late", binary, "Completed"));
        assertFalse(store.exists(a.id()));
        assertEquals(0, store.count(a.id(), ""));
        assertEquals(1, store.count(b.id(), ""));
        assertEquals("last response", store.workspace(b.id()).response());
        assertFalse(
                new File(context.getNoBackupFilesDir(), dbName + "-bodies/" + a.id() + "-workspace")
                        .exists());
        try {
            store.createProject(" beta ");
            fail("Duplicate project allowed");
        } catch (IllegalArgumentException expected) {
        }
    }

    @Test
    public void versionTwoMigrationPreservesExistingHistoryAndBodyFiles() throws Exception {
        store.close();
        context.deleteDatabase(dbName);
        File bodies = new File(context.getNoBackupFilesDir(), dbName + "-bodies");
        bodies.mkdirs();
        Files.write(
                new File(bodies, "legacy-request").toPath(),
                "legacy body".getBytes(StandardCharsets.UTF_8));
        try (SQLiteDatabase db = context.openOrCreateDatabase(dbName, 0, null)) {
            db.execSQL(
                    "CREATE TABLE history (id TEXT PRIMARY KEY,time INTEGER,source TEXT,method TEXT,url TEXT,request_headers TEXT,request_body BLOB,status INTEGER,reason TEXT,response_headers TEXT,response_body BLOB,state TEXT,duration INTEGER,error TEXT,bytes INTEGER)");
            db.execSQL(
                    "INSERT INTO history(id,time,source,method,url,request_headers,request_body,state,duration,error,bytes) VALUES('legacy',1,'Browser','POST','http://example.com/old','Host: example.com','legacy-request','Completed',1,'',11)");
            db.setVersion(2);
        }
        store = new HistoryStore(context, dbName);
        assertEquals(1, store.projects().size());
        assertEquals(
                HistoryStore.defaultProjectName(store.projects().get(0).created()),
                store.projects().get(0).name());
        assertEquals(1, store.load().size());
        assertEquals(
                "legacy body",
                new String(
                        store.get("default", "legacy").request().body(), StandardCharsets.UTF_8));
        assertEquals(1, store.get("default", "legacy").sequenceNumber());
    }

    @Test
    public void pendingCaptureIsDurableAndRecoversAsInterrupted() throws Exception {
        store.save(
                exchange(
                        "pending",
                        1,
                        "pending",
                        "not lost".getBytes(StandardCharsets.UTF_8),
                        "Pending"));
        store.close();
        store = new HistoryStore(context, dbName);
        store.recoverInterrupted();
        Exchange restored = store.get("default", "pending");
        assertEquals("Interrupted", restored.state());
        assertEquals("not lost", new String(restored.request().body(), StandardCharsets.UTF_8));
        assertFalse(restored.error().isEmpty());
    }

    @Test
    public void lateNetworkResponseStaysInOriginalProjectAfterSwitch() throws Exception {
        Session session = Session.get(context);
        session.ready.get(20, TimeUnit.SECONDS);
        String original = session.projectId();
        boolean running = session.engine.running();
        var a = session.createProject("Routing A " + UUID.randomUUID()).get(10, TimeUnit.SECONDS);
        var b = session.createProject("Routing B " + UUID.randomUUID()).get(10, TimeUnit.SECONDS);
        ExecutorService io = Executors.newSingleThreadExecutor();
        CountDownLatch received = new CountDownLatch(1), release = new CountDownLatch(1);
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            session.openProject(a.id()).get(10, TimeUnit.SECONDS);
            ProxyEngine owner = session.engine;
            Future<?> upstream =
                    io.submit(
                            () -> {
                                try (Socket client = server.accept()) {
                                    readHead(client.getInputStream());
                                    received.countDown();
                                    release.await(10, TimeUnit.SECONDS);
                                    writeResponse(
                                            client.getOutputStream(),
                                            new Response(
                                                    200,
                                                    "OK",
                                                    List.of(),
                                                    "late response"
                                                            .getBytes(StandardCharsets.UTF_8)),
                                            false);
                                } catch (Exception e) {
                                    throw new RuntimeException(e);
                                }
                            });
            CompletableFuture<Exchange> replay =
                    CompletableFuture.supplyAsync(
                            () -> {
                                try {
                                    return owner.replay(
                                            new Request(
                                                    "GET",
                                                    uri(
                                                            "http://127.0.0.1:"
                                                                    + server.getLocalPort()
                                                                    + "/slow"),
                                                    List.of(),
                                                    new byte[0]));
                                } catch (Exception e) {
                                    throw new RuntimeException(e);
                                }
                            });
            assertTrue(received.await(10, TimeUnit.SECONDS));
            session.saveWorkspace(
                    a.id(),
                    new Workspace(
                            "https://example.org/a",
                            "https://example.org/replay",
                            "POST /draft HTTP/1.1\n\nalpha",
                            "a-scope",
                            null,
                            "response A"));
            session.openProject(b.id()).get(10, TimeUnit.SECONDS);
            release.countDown();
            Exchange result = replay.get(10, TimeUnit.SECONDS);
            upstream.get(10, TimeUnit.SECONDS);
            session.flush().get(10, TimeUnit.SECONDS);
            assertTrue(session.history().isEmpty());
            assertEquals(0, session.historyCount);
            assertEquals(
                    "late response",
                    new String(
                            session.exchange(a.id(), result.id())
                                    .get(10, TimeUnit.SECONDS)
                                    .response()
                                    .body(),
                            StandardCharsets.UTF_8));
            session.openProject(a.id()).get(10, TimeUnit.SECONDS);
            assertEquals("", session.engine.scope());
            assertEquals("response A", session.workspace().response());
            assertEquals(1, session.history().size());
            assertEquals(1, session.history().get(0).sequenceNumber());
        } finally {
            release.countDown();
            io.shutdownNow();
            session.openProject(original).get(10, TimeUnit.SECONDS);
            session.deleteProject(a.id()).get(10, TimeUnit.SECONDS);
            session.deleteProject(b.id()).get(10, TimeUnit.SECONDS);
            if (running) session.engine.start(session.proxyPort());
        }
    }

    private AccessibilityNodeInfo accessibilityNode(String resource) throws Exception {
        for (int i = 0; i < 100; i++) {
            AccessibilityNodeInfo root =
                    InstrumentationRegistry.getInstrumentation()
                            .getUiAutomation()
                            .getRootInActiveWindow();
            if (root != null) {
                var nodes = root.findAccessibilityNodeInfosByViewId(resource);
                if (!nodes.isEmpty()) return nodes.get(0);
            }
            Thread.sleep(50);
        }
        throw new AssertionError("Missing control: " + resource);
    }

    private void acceptProjectSwitchWhenShown() throws Exception {
        var automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        for (int i = 0; i < 40; i++) {
            var root = automation.getRootInActiveWindow();
            if (root != null
                    && !root.findAccessibilityNodeInfosByText(
                                    context.getString(R.string.projects_switch_message))
                            .isEmpty()) {
                accessibilityClick("android:id/button1");
                return;
            }
            Thread.sleep(50);
        }
    }

    private void accessibilityClick(String resource) throws Exception {
        assertTrue(accessibilityNode(resource).performAction(AccessibilityNodeInfo.ACTION_CLICK));
    }

    private void setProjectName(String name) throws Exception {
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, name);
        assertTrue(
                accessibilityNode(BuildConfig.APPLICATION_ID + ":id/project_name")
                        .performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args));
    }

    private void clickText(String text) throws Exception {
        for (int i = 0; i < 100; i++) {
            var root =
                    InstrumentationRegistry.getInstrumentation()
                            .getUiAutomation()
                            .getRootInActiveWindow();
            if (root != null)
                for (var node : root.findAccessibilityNodeInfosByText(text))
                    if (text.contentEquals(node.getText())) {
                        for (var target = node; target != null; target = target.getParent())
                            if (target.isClickable()
                                    && target.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                                return;
                    }
            Thread.sleep(50);
        }
        throw new AssertionError("Missing action " + text);
    }

    private void closeFromSettings(ActivityScenario<MainActivity> scenario, Session session)
            throws Exception {
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_settings);
                    a.findViewById(R.id.project_close).performClick();
                });
        long end = System.currentTimeMillis() + 8000;
        while ((!session.projectId().isEmpty() || session.changingProject)
                && System.currentTimeMillis() < end) Thread.sleep(50);
        assertEquals("", session.projectId());
        assertNull(session.engine);
        Thread.sleep(300);
        scenario.onActivity(
                a -> {
                    assertEquals(
                            android.view.View.VISIBLE,
                            a.findViewById(R.id.projects_screen).getVisibility());
                    assertEquals(
                            android.view.View.GONE,
                            a.findViewById(R.id.navigation).getVisibility());
                });
    }

    @Test
    public void materialProjectControlsCreateOpenAndDeleteWithoutTouchingExistingProject()
            throws Exception {
        var automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        var info = automation.getServiceInfo();
        info.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
        automation.setServiceInfo(info);
        Session session = Session.get(context);
        String original = session.projectId();
        String name = "UI project " + UUID.randomUUID().toString().substring(0, 8);
        String renamed = name + " renamed";
        try (ActivityScenario<MainActivity> scenario =
                ActivityScenario.launch(MainActivity.class)) {
            Thread.sleep(500);
            closeFromSettings(scenario, session);
            scenario.recreate();
            Thread.sleep(300);
            assertNull(session.engine);
            scenario.onActivity(
                    a -> {
                        var menu =
                                ((BottomNavigationView) a.findViewById(R.id.navigation)).getMenu();
                        assertEquals(3, menu.size());
                        assertEquals(R.id.nav_browser, menu.getItem(0).getItemId());
                        assertEquals(R.id.nav_tools, menu.getItem(1).getItemId());
                        assertEquals(R.id.nav_settings, menu.getItem(2).getItemId());
                        a.findViewById(R.id.project_create).performClick();
                    });
            assertTrue(
                    accessibilityNode(BuildConfig.APPLICATION_ID + ":id/project_name")
                            .getText()
                            .toString()
                            .startsWith("Project · "));
            setProjectName(name);
            accessibilityClick("android:id/button1");
            long end = System.currentTimeMillis() + 8000;
            while (session.projectId().isEmpty() && System.currentTimeMillis() < end)
                Thread.sleep(50);
            assertEquals(name, session.project().name());
            String id = session.projectId();
            Thread.sleep(300);
            scenario.onActivity(
                    a ->
                            ((EditText) a.findViewById(R.id.repeater_raw))
                                    .setText(
                                            "POST /saved HTTP/2\nHost: example.com\n\nproject draft"));
            closeFromSettings(scenario, session);
            scenario.onActivity(
                    a ->
                            a.findViewById(R.id.projects_screen)
                                    .findViewWithTag("options:" + id)
                                    .performClick());
            clickText("Rename");
            setProjectName(renamed);
            accessibilityClick("android:id/button1");
            end = System.currentTimeMillis() + 5000;
            while (session.projects().stream().noneMatch(p -> p.name().equals(renamed))
                    && System.currentTimeMillis() < end) Thread.sleep(50);
            assertTrue(
                    session.projects().stream()
                            .anyMatch(p -> p.id().equals(id) && p.name().equals(renamed)));
            Thread.sleep(300);
            scenario.onActivity(
                    a ->
                            a.findViewById(R.id.projects_screen)
                                    .findViewWithTag("open:" + id)
                                    .performClick());
            end = System.currentTimeMillis() + 8000;
            while (!session.projectId().equals(id) && System.currentTimeMillis() < end)
                Thread.sleep(50);
            assertEquals(id, session.projectId());
            assertTrue(session.workspace().repeaterRaw().contains("POST /saved HTTP/2"));
            scenario.recreate();
            Thread.sleep(300);
            assertEquals(id, session.projectId());
            closeFromSettings(scenario, session);
            scenario.onActivity(
                    a ->
                            a.findViewById(R.id.projects_screen)
                                    .findViewWithTag("options:" + id)
                                    .performClick());
            clickText("Delete");
            accessibilityClick("android:id/button1");
            end = System.currentTimeMillis() + 5000;
            while (session.projects().stream().anyMatch(p -> p.id().equals(id))
                    && System.currentTimeMillis() < end) Thread.sleep(50);
            assertFalse(session.projects().stream().anyMatch(p -> p.id().equals(id)));
            assertEquals("", session.projectId());
        } finally {
            session.openProject(original).get(10, TimeUnit.SECONDS);
            for (var project : session.projects())
                if (project.name().equals(name) || project.name().equals(renamed))
                    session.deleteProject(project.id()).get(10, TimeUnit.SECONDS);
        }
    }

    @Test
    public void renameValidatesNamesPreservesDataAndDeletingLastProjectLeavesEmptyStore()
            throws Exception {
        var p = store.createProject("Rename fixture");
        store.save(p.id(), exchange("keep", 1, "path", new byte[] {1}, "Completed"));
        store.renameProject(p.id(), "Renamed fixture");
        assertEquals(1, store.count(p.id(), ""));
        assertEquals(1, store.get(p.id(), "keep").sequenceNumber());
        for (String invalid :
                List.of(
                        " ",
                        store.projects().stream()
                                .filter(item -> item.id().equals("default"))
                                .findFirst()
                                .orElseThrow()
                                .name(),
                        "x".repeat(81))) {
            try {
                store.renameProject(p.id(), invalid);
                fail("Invalid name accepted");
            } catch (IllegalArgumentException expected) {
            }
        }
        store.close();
        store = new HistoryStore(context, dbName);
        assertTrue(
                store.projects().stream()
                        .anyMatch(
                                item ->
                                        item.id().equals(p.id())
                                                && item.name().equals("Renamed fixture")));
        for (var item : store.projects()) store.deleteProject(item.id());
        assertTrue(store.projects().isEmpty());
        store.close();
        store = new HistoryStore(context, dbName);
        assertTrue(store.projects().isEmpty());
    }

    @Test
    public void closingProjectReleasesLiveDraftsAndReopeningRestoresThemFromDisk()
            throws Exception {
        Session session = Session.get(context);
        String owner = session.projectId();
        byte[] body = new byte[64 * 1024];
        Arrays.fill(body, (byte) 7);
        var model = session.repeaterTabs();
        var tab =
                model.add(
                        new Request("POST", uri("https://example.test/durable"), List.of(), body));
        session.saveWorkspace(owner, Workspace.empty().withRepeater(model.snapshot()));
        session.flush().get(10, TimeUnit.SECONDS);
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            Thread.sleep(300);
            session.closeProject().get(10, TimeUnit.SECONDS);
            Thread.sleep(300);
            assertNull(session.repeaterTabs().selected().original);
            scenario.onActivity(
                    a -> {
                        assertTrue(a.browserTabs.tabs().isEmpty());
                        assertEquals(
                                RepeaterTabs.DEFAULT_RAW,
                                ((EditText) a.findViewById(R.id.repeater_raw))
                                        .getText()
                                        .toString());
                    });
            session.openProject(owner).get(10, TimeUnit.SECONDS);
            Thread.sleep(300);
            assertArrayEquals(body, session.repeaterTabs().find(tab.id).original.body());
            scenario.onActivity(a -> assertFalse(a.browserTabs.tabs().isEmpty()));
        }
    }
}

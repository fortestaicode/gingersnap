package io.frankheat.gingersnap;

import android.content.*;
import android.util.AtomicFile;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import static io.frankheat.gingersnap.HttpCodec.*;
import static org.junit.Assert.*;

/** Opt-in staged tests: the host replaces the APK or kills this process between stages. */
@RunWith(AndroidJUnit4.class)
public class UpgradeProcessRecoveryTest {
    @Rule public final org.junit.rules.TestName testName = new org.junit.rules.TestName();
    private Context context;
    private Session session;
    private HistoryStore store;
    private AtomicFile marker;
    private static final String PREFIX = "Upgrade recovery audit ";

    @Before
    public void setup() throws Exception {
        Assume.assumeTrue(
                "Explicit staged recovery audit only",
                "true".equals(InstrumentationRegistry.getArguments().getString("recovery_audit")));
        Assume.assumeTrue(
                "Select exactly one recovery stage",
                testName.getMethodName()
                        .equals(
                                InstrumentationRegistry.getArguments()
                                        .getString("recovery_stage")));
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        session = Session.get(context);
        session.ready.get(20, TimeUnit.SECONDS);
        store = new HistoryStore(context);
        marker =
                new AtomicFile(
                        new File(context.getNoBackupFilesDir(), "upgrade-recovery-audit.json"));
    }

    @After
    public void close() {
        if (store != null) store.close();
    }

    private JSONObject read() throws Exception {
        return new JSONObject(new String(marker.readFully(), StandardCharsets.UTF_8));
    }

    private void save(JSONObject value) throws Exception {
        FileOutputStream output = marker.startWrite();
        try {
            output.write(value.toString().getBytes(StandardCharsets.UTF_8));
            marker.finishWrite(output);
        } catch (Exception error) {
            marker.failWrite(output);
            throw error;
        }
    }

    private void report(String text) {
        var status = new android.os.Bundle();
        status.putString("stream", text + "\n");
        InstrumentationRegistry.getInstrumentation().sendStatus(2, status);
    }

    private static String hash(byte[] bytes) throws Exception {
        return Base64.getEncoder()
                .encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static String hash(File file) throws Exception {
        try (InputStream input = new FileInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] block = new byte[65536];
            int count;
            while ((count = input.read(block)) != -1) digest.update(block, 0, count);
            return Base64.getEncoder().encodeToString(digest.digest());
        }
    }

    private static byte[] large() {
        byte[] bytes = new byte[4 * 1024 * 1024 + 17];
        new Random(671).nextBytes(bytes);
        return bytes;
    }

    private static Request request(String path) {
        return new Request(
                "GET",
                URI.create("https://audit.test/" + path),
                List.of(new Header("X-Audit", "preserve")),
                new byte[0]);
    }

    private static void await(BooleanSupplier ready) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (!ready.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(30);
        assertTrue("Recovery audit operation did not settle", ready.getAsBoolean());
    }

    private JSONObject preferenceSnapshot(String name, String... keys) throws Exception {
        var prefs = context.getSharedPreferences(name, 0);
        var result = new JSONObject();
        for (String key : keys)
            result.put(
                    key,
                    new JSONObject()
                            .put("present", prefs.contains(key))
                            .put(
                                    "value",
                                    prefs.contains(key)
                                            ? prefs.getAll().get(key)
                                            : JSONObject.NULL));
        return result;
    }

    private void restorePreferences(JSONObject values) throws Exception {
        for (String name : List.of("settings", "browser_settings")) {
            var editor = context.getSharedPreferences(name, 0).edit();
            var saved = values.getJSONObject(name);
            for (var keys = saved.keys(); keys.hasNext(); ) {
                String key = keys.next();
                JSONObject entry = saved.getJSONObject(key);
                if (!entry.getBoolean("present")) editor.remove(key);
                else {
                    Object value = entry.get("value");
                    if (value instanceof Boolean b) editor.putBoolean(key, b);
                    else if (value instanceof Integer i) editor.putInt(key, i);
                    else if (value instanceof String s) editor.putString(key, s);
                    else throw new IllegalStateException("Unexpected preference type");
                }
            }
            assertTrue(editor.commit());
        }
    }

    @Test
    public void prepareCommittedFixtures() throws Exception {
        assertFalse("Clean up the previous staged audit first", marker.getBaseFile().exists());
        JSONObject state =
                new JSONObject()
                        .put("name", PREFIX + UUID.randomUUID())
                        .put("original_project", session.projectId())
                        .put("ca", hash(session.ca.encoded()))
                        .put(
                                "lock_enabled",
                                context.getSharedPreferences("app_lock", 0)
                                        .getBoolean("enabled", false));
        state.put(
                "settings",
                preferenceSnapshot(
                        "settings",
                        "proxy_enabled",
                        "proxy_auto_start",
                        "proxy_port",
                        "proxy_listen_address",
                        "editor_font_size"));
        state.put("browser_settings", preferenceSnapshot("browser_settings", "search_engine"));
        JSONArray originals = new JSONArray();
        for (var project : store.projects())
            originals.put(
                    new JSONObject()
                            .put("id", project.id())
                            .put("count", project.count())
                            .put("name", project.name()));
        state.put("originals", originals);
        state.put("downloads", new JSONArray());
        save(state);
        String owner =
                session.createProject(state.getString("name")).get(15, TimeUnit.SECONDS).id();
        state.put("project", owner);
        save(state);
        int port;
        try (var free = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = free.getLocalPort();
        }
        assertTrue(
                context.getSharedPreferences("settings", 0)
                        .edit()
                        .putBoolean("proxy_auto_start", true)
                        .putBoolean("proxy_enabled", true)
                        .putInt("proxy_port", port)
                        .putString("proxy_listen_address", "127.0.0.1")
                        .putInt("editor_font_size", 11)
                        .commit());
        assertTrue(
                context.getSharedPreferences("browser_settings", 0)
                        .edit()
                        .putString("search_engine", "GOOGLE")
                        .commit());
        session.openProject(owner).get(15, TimeUnit.SECONDS);
        Response binary =
                new Response(
                        200,
                        "OK",
                        List.of(new Header("Content-Type", "application/octet-stream")),
                        large());
        for (int i = 0; i < 128; i++)
            store.save(
                    owner,
                    new ProxyEngine.Exchange(
                            owner + "-complete-" + i,
                            i,
                            "Browser",
                            request("item/" + i),
                            i == 0
                                    ? binary
                                    : new Response(
                                            200,
                                            "OK",
                                            List.of(new Header("Content-Type", "application/json")),
                                            ("{\"id\":" + i + "}")
                                                    .getBytes(StandardCharsets.UTF_8)),
                            "Completed",
                            4,
                            ""));
        store.save(
                owner,
                new ProxyEngine.Exchange(
                        owner + "-pending",
                        200,
                        "Browser",
                        request("pending"),
                        null,
                        "Pending",
                        0,
                        ""));
        String draft =
                "POST /draft HTTP/1.1\nHost: audit.test\nContent-Type: text/plain\n\n"
                        + "draft body\n".repeat(20000);
        var tabs = new RepeaterTabs(Workspace.empty().repeater());
        var tab =
                tabs.add(
                        new Request(
                                "POST",
                                URI.create("https://audit.test/draft"),
                                List.of(),
                                new byte[0]));
        tab.raw = draft;
        tab.responseId = "audit-response";
        tab.response = "Saved binary response";
        tabs.rename(tab.id, "Preserved draft");
        var browser =
                new BrowserState(
                        List.of(
                                new BrowserState.Tab(
                                        "audit-browser-a", "https://audit.test/a", "First", true),
                                new BrowserState.Tab(
                                        "audit-browser-b",
                                        "https://audit.test/b",
                                        "Second",
                                        true,
                                        true)),
                        "audit-browser-b");
        var workspace =
                new Workspace(
                        "https://audit.test/b",
                        tab.url,
                        draft,
                        "",
                        tab.original,
                        tab.response,
                        browser,
                        tab.responseId,
                        tabs.snapshot());
        store.saveRepeaterResponse(owner, tab.id, binary, tab.responseId);
        session.saveWorkspace(owner, workspace);
        session.flush().get(20, TimeUnit.SECONDS);
        state.put("tab", tab.id)
                .put("draft_hash", hash(draft.getBytes(StandardCharsets.UTF_8)))
                .put("binary_hash", hash(large()));
        var downloads = DownloadController.get(context);
        String id = UUID.randomUUID().toString();
        state.getJSONArray("downloads").put(id);
        save(state);
        byte[] saved = "Completed download survives replacement".getBytes(StandardCharsets.UTF_8);
        Files.write(downloads.file(id).toPath(), saved);
        downloads.store.create(
                new DownloadStore.Item(
                        id,
                        "https://audit.test/saved",
                        "saved.bin",
                        "application/octet-stream",
                        "Completed",
                        saved.length,
                        saved.length,
                        1,
                        "",
                        owner,
                        owner + "-complete-0"));
        state.put("completed_download", id).put("download_hash", hash(saved));
        state.put("prepared", true);
        save(state);
        report(
                "AUDIT_PREPARED: 129 captures, large Repeater draft, two browser tabs and completed download");
    }

    private void verifyCommitted(JSONObject state) throws Exception {
        assertEquals("Installed CA changed", state.getString("ca"), hash(session.ca.encoded()));
        assertEquals(
                state.getBoolean("lock_enabled"),
                context.getSharedPreferences("app_lock", 0).getBoolean("enabled", false));
        assertEquals(11, new AppSettings(context).editorFontSize());
        assertEquals(BrowserAddress.Engine.GOOGLE, new BrowserPreferences(context).searchEngine());
        String owner = state.getString("project");
        assertEquals(
                state.getString("name"),
                store.projects().stream()
                        .filter(p -> p.id().equals(owner))
                        .findFirst()
                        .orElseThrow()
                        .name());
        assertEquals("Interrupted", store.get(owner, owner + "-pending").state());
        assertEquals(
                state.getString("binary_hash"),
                hash(store.get(owner, owner + "-complete-0").response().body()));
        for (int i = 1; i < 128; i++)
            assertEquals("Completed", store.get(owner, owner + "-complete-" + i).state());
        Workspace workspace = store.workspace(owner);
        var selected = new RepeaterTabs(workspace.repeater()).selected();
        assertEquals("Preserved draft", selected.name);
        assertEquals(
                state.getString("draft_hash"), hash(selected.raw.getBytes(StandardCharsets.UTF_8)));
        assertEquals("audit-browser-b", workspace.browser().selected());
        assertEquals(2, workspace.browser().tabs().size());
        assertTrue(workspace.browser().tabs().get(1).desktop());
        assertEquals(
                state.getString("binary_hash"),
                hash(
                        store.repeaterResponse(owner, state.getString("tab"), "audit-response")
                                .body()));
        var downloads = DownloadController.get(context);
        String id = state.getString("completed_download");
        assertEquals("Completed", downloads.store.get(id).state());
        assertEquals(state.getString("download_hash"), hash(downloads.file(id)));
        try (var check = store.getReadableDatabase().rawQuery("PRAGMA integrity_check", null)) {
            assertTrue(check.moveToFirst());
            assertEquals("ok", check.getString(0));
        }
        JSONArray originals = state.getJSONArray("originals");
        for (int i = 0; i < originals.length(); i++) {
            JSONObject expected = originals.getJSONObject(i);
            var actual =
                    store.projects().stream()
                            .filter(p -> p.id().equals(expected.optString("id")))
                            .findFirst()
                            .orElseThrow();
            assertEquals(expected.getLong("count"), actual.count());
            assertEquals(expected.getString("name"), actual.name());
        }
    }

    private void verifyProxyRoundTrip() throws Exception {
        var worker = Executors.newSingleThreadExecutor();
        try (var origin = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            var sent =
                    worker.submit(
                            () -> {
                                try (Socket socket = origin.accept()) {
                                    readHead(socket.getInputStream());
                                    writeResponse(
                                            socket.getOutputStream(),
                                            new Response(
                                                    200,
                                                    "OK",
                                                    List.of(
                                                            new Header(
                                                                    "Content-Type", "text/plain")),
                                                    "recovered".getBytes(StandardCharsets.UTF_8)),
                                            false);
                                }
                                return null;
                            });
            try (Socket browser = new Socket("127.0.0.1", session.engine.port())) {
                browser.setSoTimeout(5000);
                browser.getOutputStream()
                        .write(
                                ("GET http://127.0.0.1:"
                                                + origin.getLocalPort()
                                                + "/health HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
                                        .getBytes(StandardCharsets.US_ASCII));
                browser.getOutputStream().flush();
                var head = readHead(browser.getInputStream());
                assertTrue(head.line(), head.line().contains("200"));
                assertEquals(
                        "recovered",
                        new String(
                                readBody(browser.getInputStream(), head.headers(), true),
                                StandardCharsets.UTF_8));
            }
            sent.get(5, TimeUnit.SECONDS);
            session.flush().get(15, TimeUnit.SECONDS);
        } finally {
            worker.shutdownNow();
        }
    }

    @Test
    public void verifyAfterPackageReplacement() throws Exception {
        JSONObject state = read();
        assertTrue(state.getBoolean("prepared"));
        assertTrue("A new process starts on project home", session.projectId().isEmpty());
        verifyCommitted(state);
        session.openProject(state.getString("project")).get(15, TimeUnit.SECONDS);
        assertTrue("Project-open startup policy must remain enabled", session.proxyEnabled());
        session.startProxy();
        assertTrue(session.engine.running());
        verifyProxyRoundTrip();
        state.put("updated", true);
        save(state);
        report(
                "AUDIT_UPDATE_VERIFIED: CA, preferences, captures, workspace, downloads and project-open startup preserved");
    }

    @Test
    public void holdWritesUntilHostKillsProcess() throws Exception {
        JSONObject state = read();
        assertTrue(state.getBoolean("updated"));
        String owner = state.getString("project");
        session.openProject(owner).get(15, TimeUnit.SECONDS);
        assertTrue(session.proxyEnabled());
        session.startProxy();
        assertTrue(session.engine.running());
        var workers = Executors.newCachedThreadPool();
        var sockets = ConcurrentHashMap.<Socket>newKeySet();
        try (var origin = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            workers.submit(
                    () -> {
                        while (!Thread.currentThread().isInterrupted())
                            try {
                                Socket socket = origin.accept();
                                sockets.add(socket);
                                workers.submit(
                                        () -> {
                                            try (socket) {
                                                readHead(socket.getInputStream());
                                                var output = socket.getOutputStream();
                                                output.write(
                                                        "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: 100000000\r\n\r\n"
                                                                .getBytes(
                                                                        StandardCharsets.US_ASCII));
                                                output.write(new byte[768 * 1024]);
                                                output.flush();
                                                new CountDownLatch(1).await(120, TimeUnit.SECONDS);
                                            } catch (Exception ignored) {
                                            } finally {
                                                sockets.remove(socket);
                                            }
                                        });
                            } catch (IOException stopped) {
                                break;
                            }
                    });
            String target = "http://127.0.0.1:" + origin.getLocalPort();
            workers.submit(
                    () -> {
                        try (Socket browser = new Socket("127.0.0.1", session.engine.port())) {
                            browser.getOutputStream()
                                    .write(
                                            ("GET "
                                                            + target
                                                            + "/capture HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
                                                    .getBytes(StandardCharsets.US_ASCII));
                            browser.getOutputStream().flush();
                            readHead(browser.getInputStream());
                            byte[] bytes = new byte[8192];
                            while (browser.getInputStream().read(bytes) != -1) {}
                        } catch (Exception ignored) {
                        }
                    });
            var downloads = DownloadController.get(context);
            String id =
                    downloads.start(
                            new DownloadController.Info(
                                    target + "/download",
                                    "Recovery audit",
                                    "",
                                    "application/octet-stream",
                                    -1,
                                    ""));
            state.getJSONArray("downloads").put(id);
            state.put("active_download", id).put("target", target);
            save(state);
            await(() -> downloads.store.get(id).received() >= 768 * 1024);
            session.flush().get(15, TimeUnit.SECONDS);
            await(
                    () -> {
                        try (var rows =
                                store.getReadableDatabase()
                                        .rawQuery(
                                                "SELECT COUNT(*) FROM history WHERE project_id=? AND url=? AND state='In progress'",
                                                new String[] {owner, target + "/capture"})) {
                            return rows.moveToFirst() && rows.getInt(0) == 1;
                        }
                    });
            String partial = UUID.randomUUID().toString();
            state.getJSONArray("downloads").put(partial);
            state.put("partial_download", partial);
            save(state);
            downloads.store.create(
                    new DownloadStore.Item(
                            partial,
                            target + "/saving",
                            "partial.bin",
                            "application/octet-stream",
                            "Saving",
                            4,
                            100,
                            2,
                            "",
                            owner,
                            ""));
            Files.write(
                    new File(context.getFilesDir(), "downloads/" + partial + ".part").toPath(),
                    new byte[] {1, 2, 3, 4});
            var workspace = new AtomicFile(new File(store.bodyDirectory(), owner + "-workspace"));
            var response =
                    new AtomicFile(
                            new File(
                                    store.bodyDirectory(),
                                    owner + "-workspace-repeater-" + state.getString("tab")));
            try (FileOutputStream draft = workspace.startWrite();
                    FileOutputStream reply = response.startWrite()) {
                draft.write("{\"incomplete\":".getBytes(StandardCharsets.UTF_8));
                draft.getFD().sync();
                reply.write(new byte[] {1, 2, 3});
                reply.getFD().sync();
                String orphan = owner + "-workspace-body-" + UUID.randomUUID();
                Files.write(new File(store.bodyDirectory(), orphan).toPath(), new byte[] {7, 8, 9});
                state.put("orphan", orphan);
                JSONArray captures = new JSONArray();
                File[] files =
                        store.bodyDirectory()
                                .listFiles((dir, name) -> name.startsWith("gingersnap-body-"));
                if (files != null) for (File file : files) captures.put(file.getName());
                assertTrue(
                        "An active large capture must have spilled to disk", captures.length() > 0);
                state.put("temporary_captures", captures).put("kill_ready", true);
                save(state);
                var db = store.getWritableDatabase();
                db.beginTransaction();
                try {
                    db.execSQL(
                            "UPDATE projects SET name=? WHERE id=?",
                            new Object[] {"Uncommitted recovery audit rename", owner});
                    report("AUDIT_READY_FOR_KILL");
                    new CountDownLatch(1).await(120, TimeUnit.SECONDS);
                    fail("Host did not terminate the process");
                } finally {
                    db.endTransaction();
                }
            }
        } finally {
            for (Socket socket : sockets) socket.close();
            workers.shutdownNow();
        }
    }

    @Test
    public void verifyAfterProcessDeathAndCleanup() throws Exception {
        JSONObject state = read();
        try {
            assertTrue(state.getBoolean("kill_ready"));
            assertTrue(session.projectId().isEmpty());
            verifyCommitted(state);
            String owner = state.getString("project");
            var downloads = DownloadController.get(context);
            for (String key : List.of("active_download", "partial_download")) {
                String id = state.getString(key);
                assertEquals("Interrupted", downloads.store.get(id).state());
                assertFalse(new File(context.getFilesDir(), "downloads/" + id + ".part").exists());
                assertFalse(downloads.file(id).exists());
            }
            assertEquals(0, downloads.activeCount());
            assertFalse(new File(store.bodyDirectory(), state.getString("orphan")).exists());
            JSONArray captures = state.getJSONArray("temporary_captures");
            for (int i = 0; i < captures.length(); i++)
                assertFalse(new File(store.bodyDirectory(), captures.getString(i)).exists());
            try (var rows =
                    store.getReadableDatabase()
                            .rawQuery(
                                    "SELECT state FROM history WHERE project_id=? AND url=?",
                                    new String[] {owner, state.getString("target") + "/capture"})) {
                assertTrue(rows.moveToFirst());
                assertEquals("Interrupted", rows.getString(0));
            }
            session.openProject(owner).get(15, TimeUnit.SECONDS);
            assertTrue(session.proxyEnabled());
            session.startProxy();
            assertTrue(session.engine.running());
            verifyProxyRoundTrip();
            report(
                    "AUDIT_DEATH_VERIFIED: committed data intact, uncommitted rename rolled back, interrupted transfers recovered, temporary files removed");
        } finally {
            cleanup(state);
        }
    }

    @Test
    public void cleanupStagedAudit() throws Exception {
        if (marker.getBaseFile().exists()) cleanup(read());
    }

    private void cleanup(JSONObject state) throws Exception {
        session.closeProject().get(15, TimeUnit.SECONDS);
        var downloads = DownloadController.get(context);
        JSONArray ids = state.optJSONArray("downloads");
        if (ids != null) for (int i = 0; i < ids.length(); i++) downloads.delete(ids.getString(i));
        for (var project : session.projects())
            if (project.name().equals(state.getString("name"))
                    || project.id().equals(state.optString("project")))
                session.deleteProject(project.id()).get(20, TimeUnit.SECONDS);
        restorePreferences(state);
        String original = state.optString("original_project");
        if (!original.isEmpty()) {
            session.openProject(original).get(15, TimeUnit.SECONDS);
            session.changeProxyEnabled(
                            state.getJSONObject("settings")
                                    .getJSONObject("proxy_enabled")
                                    .optBoolean("value", true))
                    .get(15, TimeUnit.SECONDS);
            restorePreferences(state);
        }
        assertEquals(state.getString("ca"), hash(session.ca.encoded()));
        marker.delete();
        report("AUDIT_CLEANUP_COMPLETE");
    }
}

package io.frankheat.gingersnap;

import android.content.Context;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.Exchange;

@RunWith(AndroidJUnit4.class)
public class ProjectInfoFlowTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();
    private HistoryStore store;
    private Context context;
    private String database;
    private ActivityScenario<MainActivity> scenario;

    @Before
    public void setup() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        database = "project-info-" + UUID.randomUUID() + ".db";
        store = new HistoryStore(context, database);
    }

    @After
    public void cleanup() throws Exception {
        if (scenario != null) scenario.close();
        store.close();
        context.deleteDatabase(database);
        File folder = new File(context.getNoBackupFilesDir(), database + "-bodies");
        if (folder.exists())
            try (var walk = Files.walk(folder.toPath())) {
                for (Path path : walk.sorted(Comparator.reverseOrder()).toList())
                    Files.deleteIfExists(path);
            }
    }

    private Exchange exchange(String id, String host, long time, int bytes) {
        return new Exchange(
                id,
                time,
                "Browser",
                new Request(
                        "GET",
                        java.net.URI.create("https://" + host + "/" + id),
                        List.of(),
                        new byte[0]),
                new Response(200, "OK", List.of(), new byte[bytes]),
                "Completed",
                15,
                "");
    }

    @Test
    public void snapshotMeasuresOnlyThisProjectsFilesAndIncludesRepeaterBackups() throws Exception {
        var a = store.createProject("Info A");
        var b = store.createProject("Info B");
        store.save(a.id(), exchange("a1", "one.example", 10, 4000));
        store.save(a.id(), exchange("a2", "two.example", 20, 9000));
        store.save(a.id(), exchange("a3", "one.example", 30, 0));
        store.save(b.id(), exchange("b1", "other.example", 99, 80000));
        RepeaterTabs tabs = new RepeaterTabs(Workspace.empty().repeater());
        tabs.add(null);
        store.saveWorkspace(a.id(), Workspace.empty().withRepeater(tabs.snapshot()));
        String tab = tabs.selected().id;
        store.saveRepeaterResponse(a.id(), tab, new Response(200, "OK", List.of(), new byte[6000]));
        var info = store.projectInfo(a.id(), tabs.entries().stream().map(x -> x.id).toList());
        assertEquals(3, info.project().count());
        assertEquals(2, info.hosts());
        assertEquals(30, info.lastRequest());
        assertEquals(2, info.repeaterTabs());
        assertTrue(info.bodyStorage() >= 13000);
        assertTrue(info.workspaceStorage() >= 6000);
        assertEquals(info.bodyStorage() + info.workspaceStorage(), info.storage());
        File folder = new File(context.getNoBackupFilesDir(), database + "-bodies"),
                saved = new File(folder, a.id() + "-workspace-repeater-" + tab);
        Files.move(saved.toPath(), new File(saved.getPath() + ".bak").toPath());
        assertEquals(
                info.workspaceStorage(),
                store.projectInfo(a.id(), tabs.entries().stream().map(x -> x.id).toList())
                        .workspaceStorage());
        store.clear(a.id());
        info = store.projectInfo(a.id(), tabs.entries().stream().map(x -> x.id).toList());
        assertEquals(0, info.project().count());
        assertEquals(0, info.hosts());
        assertEquals(-1, info.lastRequest());
        assertEquals(0, info.bodyStorage());
        assertTrue(info.workspaceStorage() > 0);
        assertEquals(1, store.projectInfo(b.id(), List.of()).project().count());
        android.os.CancellationSignal cancel = new android.os.CancellationSignal();
        cancel.cancel();
        assertThrows(
                android.os.OperationCanceledException.class,
                () -> store.projectInfo(a.id(), List.of(), cancel));
        store.deleteProject(a.id());
        assertThrows(IOException.class, () -> store.projectInfo(a.id(), List.of()));
    }

    private String text(android.app.Activity a, int id) {
        return ((TextView) a.findViewById(id)).getText().toString();
    }

    private void awaitValue(int id, String value) throws Exception {
        boolean[] ready = {false};
        long end = System.currentTimeMillis() + 7000;
        while (!ready[0] && System.currentTimeMillis() < end) {
            scenario.onActivity(
                    a -> {
                        var view = a.findViewById(id);
                        ready[0] =
                                view instanceof TextView t && t.getText().toString().equals(value);
                    });
            if (!ready[0]) Thread.sleep(30);
        }
        assertTrue("Expected project info value " + value, ready[0]);
    }

    @Test
    public void navigationRefreshAndRecreationKeepTheProjectAndDrafts() throws Exception {
        Session session = Session.get(context);
        session.ready.get(20, TimeUnit.SECONDS);
        session.exchange(exchange("info-ui-1", "one.example", 10, 4096));
        session.flush().get(10, TimeUnit.SECONDS);
        String owner = session.projectId();
        byte[] ca = session.ca.encoded();
        ProxyEngine engine = session.engine;
        scenario = ActivityScenario.launch(MainActivity.class);
        scenario.onActivity(
                a -> {
                    ((android.widget.EditText) a.findViewById(R.id.repeater_raw))
                            .setText("GET /project-info-draft HTTP/1.1\nHost: example.test\n\n");
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_settings);
                    assertTrue(SettingsTestNavigation.click(a, R.id.settings_project_info));
                });
        awaitValue(R.id.project_info_requests, "1");
        awaitValue(R.id.project_info_hosts, "1");
        scenario.onActivity(
                a -> {
                    assertEquals(session.project().name(), text(a, R.id.project_info_name));
                    assertTrue(text(a, R.id.repeater_raw).contains("/project-info-draft"));
                    assertTrue(
                            ((SettingsView) a.findViewById(R.id.settings_screen))
                                    .projectInfoOpen());
                });
        scenario.recreate();
        awaitValue(R.id.project_info_requests, "1");
        scenario.onActivity(
                a -> assertTrue(text(a, R.id.repeater_raw).contains("/project-info-draft")));
        session.exchange(exchange("info-ui-2", "two.example", 20, 8192));
        session.flush().get(10, TimeUnit.SECONDS);
        scenario.onActivity(
                a -> {
                    assertEquals("1", text(a, R.id.project_info_requests));
                    var toolbar = findToolbar(a.findViewById(R.id.project_info_screen));
                    toolbar.getMenu().performIdentifierAction(R.id.project_info_refresh, 0);
                });
        awaitValue(R.id.project_info_requests, "2");
        awaitValue(R.id.project_info_hosts, "2");
        scenario.onActivity(
                a -> {
                    a.getOnBackPressedDispatcher().onBackPressed();
                    assertNotNull(a.findViewById(R.id.settings_project_info));
                    assertNull(a.findViewById(R.id.project_info_screen));
                });
        assertEquals(owner, session.projectId());
        assertSame(engine, session.engine);
        assertArrayEquals(ca, session.ca.encoded());
    }

    private com.google.android.material.appbar.MaterialToolbar findToolbar(android.view.View root) {
        if (root instanceof com.google.android.material.appbar.MaterialToolbar toolbar)
            return toolbar;
        if (root instanceof android.view.ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) {
                var toolbar = findToolbar(group.getChildAt(i));
                if (toolbar != null) return toolbar;
            }
        return null;
    }
}

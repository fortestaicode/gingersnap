package io.frankheat.gingersnap;

import android.content.Context;
import android.util.AtomicFile;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.*;
import java.net.URI;
import java.nio.file.Files;
import java.util.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static org.junit.Assert.*;

/** Reopen persisted data after leaving writes in the state produced by process death. */
@RunWith(AndroidJUnit4.class)
public class ProjectRecoveryTest {
    private Context context;
    private HistoryStore store;
    private String database;
    private File root;

    @Before
    public void setup() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        database = "project-recovery-" + UUID.randomUUID() + ".db";
        store = new HistoryStore(context, database);
        root = store.bodyDirectory();
        store.getWritableDatabase();
    }

    @After
    public void cleanup() throws Exception {
        store.close();
        context.deleteDatabase(database);
        try (var paths = Files.walk(root.toPath())) {
            for (var path : paths.sorted(Comparator.reverseOrder()).toList())
                Files.deleteIfExists(path);
        }
    }

    private void reopen() {
        store.close();
        store = new HistoryStore(context, database);
        store.recoverInterrupted();
    }

    private void interruptedWrite(File target) throws Exception {
        // Close the descriptor without finishWrite/failWrite, just as process termination would.
        try (var output = new AtomicFile(target).startWrite()) {
            output.write(new byte[] {'{', '"', 'b', 'r', 'o', 'k', 'e', 'n'});
            output.getFD().sync();
        }
    }

    @Test
    public void incompleteWorkspaceReplacementKeepsLargeDraftAndBrowserTabs() throws Exception {
        byte[] body = new byte[2 * 1024 * 1024];
        new Random(42).nextBytes(body);
        Request request =
                new Request(
                        "POST",
                        URI.create("https://example.test/upload"),
                        List.of(new Header("Content-Type", "application/octet-stream")),
                        body);
        RepeaterTabs tabs = new RepeaterTabs(Workspace.empty().repeater());
        var tab = tabs.add(request);
        tabs.rename(tab.id, "Unsaved upload");
        Workspace saved = Workspace.empty().withRepeater(tabs.snapshot());
        store.saveWorkspace("default", saved);
        interruptedWrite(new File(root, "default-workspace"));
        reopen();
        Workspace restored = store.workspace("default");
        assertEquals(saved.browser(), restored.browser());
        assertEquals(tab.id, restored.repeater().selected());
        var draft = new RepeaterTabs(restored.repeater()).selected();
        assertEquals("Unsaved upload", draft.name);
        assertEquals(tab.raw, draft.raw);
        assertArrayEquals(body, draft.original.body());
        store.saveWorkspace("default", restored);
        reopen();
        assertArrayEquals(
                body,
                new RepeaterTabs(store.workspace("default").repeater()).selected().original.body());
    }

    @Test
    public void incompleteRepeaterResponseReplacementRetainsThePreviousPair() throws Exception {
        String tab = UUID.randomUUID().toString();
        Response response =
                new Response(
                        200,
                        "OK",
                        List.of(new Header("Content-Type", "application/octet-stream")),
                        new byte[] {0, 1, (byte) 255});
        store.saveRepeaterResponse("default", tab, response, "previous");
        interruptedWrite(new File(root, "default-workspace-repeater-" + tab));
        reopen();
        assertArrayEquals(
                response.body(), store.repeaterResponse("default", tab, "previous").body());
        assertNull(store.repeaterResponse("default", tab, "next"));
    }

    @Test
    public void startupMarksOnlyUnfinishedCapturesAndPreservesTheirBodies() throws Exception {
        Request request =
                new Request(
                        "POST",
                        URI.create("https://example.test/upload"),
                        List.of(),
                        new byte[] {4, 5, 6});
        for (String state : List.of("Pending", "In progress", "Completed"))
            store.save(
                    new ProxyEngine.Exchange(
                            state.replace(" ", "-"),
                            1,
                            "Browser",
                            request,
                            state.equals("Completed")
                                    ? new Response(200, "OK", List.of(), new byte[] {7, 8})
                                    : null,
                            state,
                            1,
                            ""));
        reopen();
        for (String state : List.of("Pending", "In progress", "Completed")) {
            var capture = store.get("default", state.replace(" ", "-"));
            assertEquals(state.equals("Completed") ? "Completed" : "Interrupted", capture.state());
            assertArrayEquals(request.body(), capture.request().body());
            if (state.equals("Completed"))
                assertArrayEquals(new byte[] {7, 8}, capture.response().body());
        }
        assertEquals(3, store.projects().get(0).count());
        reopen();
        assertEquals(3, store.projects().get(0).count());
    }
}

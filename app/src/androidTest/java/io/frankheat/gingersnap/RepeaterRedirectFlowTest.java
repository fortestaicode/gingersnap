package io.frankheat.gingersnap;

import android.view.View;
import android.widget.EditText;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;

public class RepeaterRedirectFlowTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;
    private Session session;
    private ServerSocket server;
    private ExecutorService io;
    private final BlockingQueue<String> paths = new LinkedBlockingQueue<>();

    @Before
    public void setup() throws Exception {
        session = Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        io = Executors.newSingleThreadExecutor();
        io.submit(
                () -> {
                    while (!Thread.currentThread().isInterrupted())
                        try (var socket = server.accept()) {
                            var head = readHead(socket.getInputStream());
                            String path = head.line().split(" ")[1];
                            paths.add(path);
                            Response response =
                                    path.equals("/start")
                                            ? new Response(
                                                    302,
                                                    "Found",
                                                    List.of(new Header("Location", "/next")),
                                                    new byte[0])
                                            : path.equals("/next")
                                                    ? new Response(
                                                            307,
                                                            "Temporary Redirect",
                                                            List.of(
                                                                    new Header(
                                                                            "Location", "/final")),
                                                            new byte[0])
                                                    : new Response(
                                                            200, "OK", List.of(), new byte[] {1});
                            writeResponse(socket.getOutputStream(), response, false);
                        } catch (Exception done) {
                            break;
                        }
                    return null;
                });
        scenario = ActivityScenario.launch(MainActivity.class);
        scenario.onActivity(this::tool);
    }

    @After
    public void cleanup() throws Exception {
        if (scenario != null) {
            scenario.onActivity(
                    a ->
                            a.setRequestedOrientation(
                                    android.content.pm.ActivityInfo
                                            .SCREEN_ORIENTATION_UNSPECIFIED));
            scenario.close();
        }
        if (server != null) server.close();
        if (io != null) io.shutdownNow();
    }

    private void tool(MainActivity a) {
        ((BottomNavigationView) a.findViewById(R.id.navigation)).setSelectedItemId(R.id.nav_tools);
        TabLayout tabs = a.findViewById(R.id.tool_tabs);
        for (int i = 0; i < tabs.getTabCount(); i++)
            if (tabs.getTabAt(i).getTag() == ToolLayout.Tool.REPEATER) tabs.getTabAt(i).select();
    }

    private <T> T read(Function<MainActivity, T> fn) {
        var result = new AtomicReference<T>();
        scenario.onActivity(a -> result.set(fn.apply(a)));
        return result.get();
    }

    private void await(BooleanSupplier condition) throws Exception {
        long end = System.currentTimeMillis() + 10000;
        while (System.currentTimeMillis() < end) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(40);
        }
        assertTrue("Redirect UI did not settle", condition.getAsBoolean());
    }

    private boolean followShown() {
        return read(a -> a.findViewById(R.id.repeater_follow_redirect).isShown());
    }

    private void send() {
        scenario.onActivity(
                a -> {
                    ((RequestDestinationView) a.findViewById(R.id.repeater_url))
                            .setText("http://127.0.0.1:" + server.getLocalPort() + "/");
                    ((EditText) a.findViewById(R.id.repeater_raw))
                            .setText("GET /start HTTP/1.1\nHost: 127.0.0.1\n\n");
                    a.findViewById(R.id.replay_send).performClick();
                });
    }

    @Test
    public void oneClickFollowsOneHopAndArrowsNeverResend() throws Exception {
        assertFalse(followShown());
        send();
        assertEquals("/start", paths.poll(8, TimeUnit.SECONDS));
        await(this::followShown);
        assertNull(paths.poll(200, TimeUnit.MILLISECONDS));
        String tab = session.repeaterTabs().selected().id;
        scenario.onActivity(
                a -> {
                    ((EditText) a.findViewById(R.id.repeater_raw))
                            .setText("GET /wrong-draft HTTP/1.1\nHost: wrong.test\n\n");
                    a.findViewById(R.id.repeater_follow_redirect).performClick();
                });
        assertEquals("/next", paths.poll(8, TimeUnit.SECONDS));
        await(this::followShown);
        assertNull(paths.poll(200, TimeUnit.MILLISECONDS));
        assertEquals(tab, session.repeaterTabs().selected().id);
        scenario.onActivity(a -> a.findViewById(R.id.repeater_follow_redirect).performClick());
        assertEquals("/final", paths.poll(8, TimeUnit.SECONDS));
        await(() -> !session.repeaterTabs().selected().busy && !followShown());
        assertEquals(3, session.repeaterTabs().selected().history.size());
        scenario.onActivity(a -> a.findViewById(R.id.repeater_history_back).performClick());
        await(this::followShown);
        assertTrue(
                read(
                        a ->
                                ((EditText) a.findViewById(R.id.repeater_raw))
                                        .getText()
                                        .toString()
                                        .contains("/next")));
        assertNull(paths.poll(200, TimeUnit.MILLISECONDS));
    }

    @Test
    public void redirectStillWorksAfterHistoryClearProjectReopenAndDraftChange() throws Exception {
        send();
        assertEquals("/start", paths.poll(8, TimeUnit.SECONDS));
        await(this::followShown);
        String owner = session.projectId();
        session.flush().get(10, TimeUnit.SECONDS);
        session.clearHistory().get(10, TimeUnit.SECONDS);
        session.closeProject().get();
        session.openProject(owner).get();
        scenario.recreate();
        scenario.onActivity(this::tool);
        await(this::followShown);
        scenario.onActivity(
                a -> {
                    ((EditText) a.findViewById(R.id.repeater_raw)).setText("invalid unsent draft");
                    a.findViewById(R.id.repeater_follow_redirect).performClick();
                });
        assertEquals("/next", paths.poll(8, TimeUnit.SECONDS));
        await(this::followShown);
        assertEquals(2, session.repeaterTabs().selected().history.size());
    }

    @Test
    public void landscapeKeepsFollowSendAndOptionsInsideTheEditor() throws Exception {
        send();
        assertEquals("/start", paths.poll(8, TimeUnit.SECONDS));
        await(this::followShown);
        scenario.onActivity(
                a ->
                        a.setRequestedOrientation(
                                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE));
        await(
                () ->
                        read(
                                a ->
                                        a.getResources().getConfiguration().orientation
                                                == android.content.res.Configuration
                                                        .ORIENTATION_LANDSCAPE));
        await(this::followShown);
        Thread.sleep(400);
        scenario.onActivity(
                a -> {
                    for (int id :
                            new int[] {
                                R.id.repeater_follow_redirect,
                                R.id.replay_send,
                                R.id.repeater_tab_options
                            }) {
                        View button = a.findViewById(id);
                        var visible = new android.graphics.Rect();
                        assertTrue(button.getGlobalVisibleRect(visible));
                        assertEquals(
                                "Button clipped horizontally", button.getWidth(), visible.width());
                        assertEquals(
                                "Button clipped vertically", button.getHeight(), visible.height());
                    }
                });
        scenario.onActivity(a -> a.findViewById(R.id.repeater_follow_redirect).performClick());
        assertEquals("/next", paths.poll(8, TimeUnit.SECONDS));
        await(this::followShown);
    }

    @Test
    public void actualSentBodySidecarSurvivesWorkspaceCleanupAndRoundTrip() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var folder = new java.io.File(context.getCacheDir(), "redirect-body-" + UUID.randomUUID());
        assertTrue(folder.mkdirs());
        try {
            byte[] bytes = new byte[300 * 1024];
            Arrays.fill(bytes, (byte) 73);
            Request actual =
                    new Request(
                            "POST",
                            URI.create("https://example.com/actual"),
                            List.of(new Header("Content-Type", "application/octet-stream")),
                            bytes);
            var tabs = new RepeaterTabs(Workspace.empty().repeater());
            var entry = tabs.selected();
            entry.startingSend();
            entry.responseId = "response-id";
            entry.completedSend(actual);
            byte[] encoded =
                    Workspace.empty().withRepeater(tabs.snapshot()).encode(folder, "fixture");
            var references = RequestFiles.references(encoded);
            assertFalse(references.isEmpty());
            RequestFiles.cleanup(folder, "fixture-workspace-body-", references);
            var restored =
                    new RepeaterTabs(Workspace.decode(encoded, folder, "fixture").repeater())
                            .selected()
                            .sentRequest();
            assertNotNull(restored);
            assertEquals(actual.uri(), restored.uri());
            assertArrayEquals(bytes, restored.body());
        } finally {
            var files = folder.listFiles();
            if (files != null) for (var file : files) file.delete();
            folder.delete();
        }
    }
}

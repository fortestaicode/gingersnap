package io.frankheat.gingersnap;

import android.view.*;
import android.widget.*;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;

@RunWith(AndroidJUnit4.class)
public class IncompleteResponseFlowTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private Session session;
    private ActivityScenario<MainActivity> scenario;
    private ExchangeDetailsDialog details;
    private ServerSocket origin;
    private ExecutorService io;

    @Before
    public void setup() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        session = Session.get(context);
        origin = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        io = Executors.newCachedThreadPool();
        io.submit(
                () -> {
                    while (!origin.isClosed())
                        try {
                            Socket socket = origin.accept();
                            io.submit(
                                    () -> {
                                        try (socket) {
                                            socket.setSoTimeout(5000);
                                            readHead(socket.getInputStream());
                                            socket.getOutputStream()
                                                    .write(
                                                            "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nTransfer-Encoding: chunked\r\n\r\n11\r\ncaptured-fragment\r\n"
                                                                    .getBytes(
                                                                            StandardCharsets
                                                                                    .US_ASCII));
                                            socket.getOutputStream().flush();
                                        } catch (Exception ignored) {
                                        }
                                    });
                        } catch (IOException closed) {
                            break;
                        }
                });
        scenario = ActivityScenario.launch(MainActivity.class);
        await(() -> session.engine != null && session.engine.running());
        Thread.sleep(300);
    }

    @After
    public void cleanup() throws Exception {
        if (details != null && scenario != null) scenario.onActivity(a -> details.dismiss());
        if (scenario != null) scenario.close();
        if (origin != null) origin.close();
        if (io != null) io.shutdownNow();
    }

    private String url() {
        return "http://127.0.0.1:" + origin.getLocalPort() + "/interrupted";
    }

    private <T> T read(Function<MainActivity, T> value) {
        var result = new AtomicReference<T>();
        scenario.onActivity(a -> result.set(value.apply(a)));
        return result.get();
    }

    private void await(BooleanSupplier condition) throws Exception {
        long end = System.currentTimeMillis() + 12000;
        while (System.currentTimeMillis() < end) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(40);
        }
        fail("Incomplete response did not settle: " + session.error);
    }

    private ProxyEngine.Exchange captured() {
        return session.history().stream()
                .filter(
                        x ->
                                x.request().uri().toString().equals(url())
                                        && x.state().equals("Error"))
                .findFirst()
                .orElse(null);
    }

    private String visibleText(View view) {
        StringBuilder text = new StringBuilder();
        if (view instanceof TextView label && label.isShown())
            text.append(label.getText()).append('\n');
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++)
                text.append(visibleText(group.getChildAt(i)));
        return text.toString();
    }

    private View repeaterView(MainActivity activity, int id) {
        View root = activity.findViewById(R.id.repeater_raw);
        while (!(root instanceof ToolMessageWorkspace)) root = (View) root.getParent();
        return root.findViewById(id);
    }

    @Test
    public void browserHistoryKeepsHeadersBodyAndExplicitDiagnosticsAcrossProjectReopen()
            throws Exception {
        scenario.onActivity(
                a -> {
                    EditText address = a.findViewById(R.id.address);
                    address.setText(url());
                    address.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_GO);
                });
        await(() -> captured() != null);
        var saved =
                session.exchange(session.projectId(), captured().id()).get(10, TimeUnit.SECONDS);
        assertEquals(200, saved.response().status());
        assertArrayEquals(
                "captured-fragment".getBytes(StandardCharsets.US_ASCII), saved.response().body());
        assertTrue(saved.error(), saved.error().contains("terminating chunk"));
        scenario.onActivity(
                a -> {
                    details = new ExchangeDetailsDialog(a, saved, Map.of());
                    details.show();
                    ((TabLayout) details.findViewById(R.id.exchange_tabs)).getTabAt(1).select();
                });
        await(
                () ->
                        read(
                                a ->
                                        visibleText(
                                                        details.findViewById(
                                                                R.id.exchange_response_pane))
                                                .contains("captured-fragment")));
        assertTrue(
                read(
                        a ->
                                ((TextView) details.findViewById(R.id.exchange_diagnostics))
                                        .getText()
                                        .toString()
                                        .contains("17 body bytes")));
        scenario.onActivity(a -> details.dismiss());
        details = null;
        String owner = session.projectId();
        scenario.close();
        scenario = null;
        session.closeProject().get(10, TimeUnit.SECONDS);
        session.openProject(owner).get(10, TimeUnit.SECONDS);
        var restored = session.exchange(owner, saved.id()).get(10, TimeUnit.SECONDS);
        assertEquals("Error", restored.state());
        assertArrayEquals(saved.response().body(), restored.response().body());
        assertEquals(saved.error(), restored.error());
    }

    @Test
    public void intruderCountsPartialHttp200AsAnErrorAndKeepsTheMessage() throws Exception {
        String owner = session.projectId();
        var spec =
                IntruderSpec.from(new Request("GET", URI.create(url()), List.of(), new byte[0]))
                        .payload(
                                0,
                                new IntruderSpec.Payload(
                                        IntruderSpec.Kind.NULL,
                                        "",
                                        "",
                                        "1",
                                        "1",
                                        "1",
                                        1,
                                        1,
                                        List.of()));
        var tab = session.intruder.create(owner, spec).get(10, TimeUnit.SECONDS);
        var run = session.intruder.start(owner, tab.id(), spec).get(10, TimeUnit.SECONDS);
        await(
                () -> {
                    try {
                        return session.intruder
                                .runs(owner, tab.id())
                                .get(2, TimeUnit.SECONDS)
                                .get(0)
                                .state()
                                .equals("Completed");
                    } catch (Exception e) {
                        return false;
                    }
                });
        assertEquals(1, session.intruder.runs(owner, tab.id()).get().get(0).errors());
        var result = session.intruder.exchange(owner, run.id(), 1).get(10, TimeUnit.SECONDS);
        assertEquals("Error", result.state());
        assertEquals(200, result.response().status());
        assertArrayEquals(
                "captured-fragment".getBytes(StandardCharsets.US_ASCII), result.response().body());
        assertTrue(result.error(), result.error().contains("terminating chunk"));
    }

    @Test
    public void repeaterShowsThePartialResponseWarningAndPersistsItIndependentlyOfHistory()
            throws Exception {
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_tools);
                    TabLayout tools = a.findViewById(R.id.tool_tabs);
                    for (int i = 0; i < tools.getTabCount(); i++)
                        if (tools.getTabAt(i).getTag() == ToolLayout.Tool.REPEATER)
                            tools.getTabAt(i).select();
                    ((RequestDestinationView) a.findViewById(R.id.repeater_url)).setText(url());
                    ((EditText) a.findViewById(R.id.repeater_raw))
                            .setText("GET /interrupted HTTP/1.1\n\n");
                    a.findViewById(R.id.replay_send).performClick();
                });
        await(
                () ->
                        captured() != null
                                && read(
                                        a ->
                                                repeaterView(a, R.id.tool_response_diagnostics)
                                                        .isShown()));
        await(
                () ->
                        read(
                                a ->
                                        visibleText(repeaterView(a, R.id.tool_response_pane))
                                                .contains("captured-fragment")));
        assertTrue(
                read(
                        a ->
                                ((TextView) repeaterView(a, R.id.tool_response_diagnostics))
                                        .getText()
                                        .toString()
                                        .contains("Incomplete upstream response")));
        session.clearHistory().get(10, TimeUnit.SECONDS);
        scenario.recreate();
        await(() -> read(a -> repeaterView(a, R.id.tool_response_diagnostics).isShown()));
        await(
                () ->
                        read(
                                a ->
                                        visibleText(repeaterView(a, R.id.tool_response_pane))
                                                .contains("captured-fragment")));
        assertTrue(
                read(
                        a ->
                                ((TextView) repeaterView(a, R.id.tool_response_diagnostics))
                                        .getText()
                                        .toString()
                                        .contains("terminating chunk")));
    }
}

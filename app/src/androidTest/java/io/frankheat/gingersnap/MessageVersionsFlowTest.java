package io.frankheat.gingersnap;

import android.view.View;
import android.widget.EditText;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import org.junit.runner.RunWith;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class MessageVersionsFlowTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;
    private Session session;
    private ExchangeDetailsDialog details;

    @After
    public void cleanup() {
        if (session != null && session.engine != null) session.engine.setIntercept(false);
        if (scenario != null) {
            scenario.onActivity(
                    a -> {
                        if (details != null) details.dismiss();
                    });
            scenario.close();
        }
    }

    private <T> T read(Function<MainActivity, T> action) {
        var result = new AtomicReference<T>();
        scenario.onActivity(a -> result.set(action.apply(a)));
        return result.get();
    }

    private void await(BooleanSupplier condition) throws Exception {
        long until = System.currentTimeMillis() + 10000;
        while (System.currentTimeMillis() < until) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(30);
        }
        assertTrue("Message versions did not settle", condition.getAsBoolean());
    }

    private void launch() {
        session = Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        scenario = ActivityScenario.launch(MainActivity.class);
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_tools);
                    TabLayout tabs = a.findViewById(R.id.tool_tabs);
                    for (int i = 0; i < tabs.getTabCount(); i++)
                        if (tabs.getTabAt(i).getTag() == ToolLayout.Tool.INTERCEPT)
                            tabs.getTabAt(i).select();
                });
        session.engine.setInterceptionPolicy(new InterceptPolicy(true, true, ""));
        session.engine.setIntercept(true);
    }

    private void choose(String label) throws Exception {
        scenario.onActivity(a -> a.findViewById(R.id.intercept_version_picker).performClick());
        clickChoice(label);
        await(
                () ->
                        read(
                                a ->
                                        label.contentEquals(
                                                ((android.widget.TextView)
                                                                a.findViewById(
                                                                        R.id
                                                                                .intercept_version_picker))
                                                        .getText())));
    }

    private void clickChoice(String label) throws Exception {
        Thread.sleep(250);
        var ui = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        long until = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < until) {
            var root = ui.getRootInActiveWindow();
            if (root != null)
                for (var node : root.findAccessibilityNodeInfosByText(label))
                    if (label.contentEquals(java.util.Objects.toString(node.getText(), ""))
                            && node.isVisibleToUser()) {
                        var rect = new android.graphics.Rect();
                        node.getBoundsInScreen(rect);
                        long now = android.os.SystemClock.uptimeMillis();
                        var down =
                                android.view.MotionEvent.obtain(
                                        now,
                                        now,
                                        android.view.MotionEvent.ACTION_DOWN,
                                        rect.exactCenterX(),
                                        rect.exactCenterY(),
                                        0);
                        var up =
                                android.view.MotionEvent.obtain(
                                        now,
                                        now + 20,
                                        android.view.MotionEvent.ACTION_UP,
                                        rect.exactCenterX(),
                                        rect.exactCenterY(),
                                        0);
                        down.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
                        up.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
                        try {
                            assertTrue(ui.injectInputEvent(down, true));
                            assertTrue(ui.injectInputEvent(up, true));
                        } finally {
                            down.recycle();
                            up.recycle();
                        }
                        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                        return;
                    }
            Thread.sleep(40);
        }
        fail("Missing active version choice: " + label);
    }

    private boolean versionShown() {
        return read(
                a -> {
                    View picker = a.findViewById(R.id.intercept_version_picker);
                    return picker != null && picker.isShown();
                });
    }

    private ToolMessageWorkspace workspace(MainActivity a) {
        View view = a.findViewById(R.id.intercept_raw);
        while (!(view instanceof ToolMessageWorkspace)) view = (View) view.getParent();
        return (ToolMessageWorkspace) view;
    }

    private String visibleOriginal() {
        return read(a -> workspace(a).requestView.searchText().toString());
    }

    private void screenshot(String name) throws Exception {
        Thread.sleep(350);
        var image = InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (var out =
                new java.io.FileOutputStream(
                        new java.io.File(
                                InstrumentationRegistry.getInstrumentation()
                                        .getTargetContext()
                                        .getCacheDir(),
                                name))) {
            image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
        } finally {
            image.recycle();
        }
    }

    @Test
    public void originalPreviewNeverReplacesTheForwardedDraftAndHistoryKeepsBothVersions()
            throws Exception {
        launch();
        try (var origin = new UploadFixture();
                var socket = new Socket("127.0.0.1", session.engine.port())) {
            socket.setSoTimeout(10000);
            socket.getOutputStream()
                    .write(
                            ("GET "
                                            + origin.url()
                                            + "?before=1 HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
                                    .getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();
            await(
                    () ->
                            session.engine.pending().size() == 1
                                    && read(
                                            a ->
                                                    ((EditText) a.findViewById(R.id.intercept_raw))
                                                            .getText()
                                                            .toString()
                                                            .contains("before=1")));
            String id = session.engine.pending().get(0).exchange().id();
            assertFalse(versionShown());
            scenario.onActivity(
                    a -> {
                        EditText raw = a.findViewById(R.id.intercept_raw);
                        raw.setText(raw.getText().toString().replace("before=1", "after=2"));
                    });
            await(this::versionShown);
            choose("Original request");
            await(
                    () ->
                            visibleOriginal().contains("before=1")
                                    && !read(a -> a.findViewById(R.id.intercept_raw).isShown()));
            choose("Modified request");
            assertTrue(
                    read(
                            a ->
                                    ((EditText) a.findViewById(R.id.intercept_raw))
                                            .getText()
                                            .toString()
                                            .contains("after=2")));
            choose("Original request");
            scenario.onActivity(
                    a -> {
                        workspace(a).currentMode(HttpMessageDocument.Mode.RAW);
                        a.findViewById(R.id.forward).performClick();
                    });
            var received = origin.received.poll(8, TimeUnit.SECONDS);
            assertNotNull(received);
            assertTrue(received.head().line().contains("after=2"));
            await(
                    () ->
                            session.engine.pending().size() == 1
                                    && session.engine.pending().get(0).responseStage()
                                    && read(
                                            a ->
                                                    ((EditText) a.findViewById(R.id.intercept_raw))
                                                            .getText()
                                                            .toString()
                                                            .contains("received 0")));
            assertFalse(versionShown());
            scenario.onActivity(
                    a -> {
                        EditText raw = a.findViewById(R.id.intercept_raw);
                        raw.setText(
                                raw.getText().toString().replace("received 0", "changed response"));
                    });
            await(this::versionShown);
            choose("Original response");
            await(() -> visibleOriginal().contains("received 0"));
            screenshot("intercept-original-version.png");
            scenario.onActivity(a -> a.findViewById(R.id.forward).performClick());
            Head head = readHead(socket.getInputStream());
            assertEquals(
                    "changed response",
                    new String(
                            readBody(socket.getInputStream(), head.headers(), false),
                            StandardCharsets.UTF_8));
            session.flush().get(10, TimeUnit.SECONDS);
            var exchange = session.exchange(session.projectId(), id).get(10, TimeUnit.SECONDS);
            assertEquals("before=1", exchange.originalRequest().uri().getQuery());
            assertEquals("after=2", exchange.request().uri().getQuery());
            assertEquals(
                    "received 0",
                    new String(exchange.originalResponse().body(), StandardCharsets.UTF_8));
            assertEquals(
                    "changed response",
                    new String(exchange.response().body(), StandardCharsets.UTF_8));
            scenario.onActivity(
                    a -> {
                        details = new ExchangeDetailsDialog(a, exchange, Map.of());
                        details.show();
                    });
            await(
                    () ->
                            read(
                                    a ->
                                            ((TabLayout) details.findViewById(R.id.exchange_tabs))
                                                            .getTabAt(0)
                                                            .getCustomView()
                                                            .getWidth()
                                                    > 0));
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(
                    a -> {
                        TabLayout tabs = details.findViewById(R.id.exchange_tabs);
                        assertEquals("Modified request", tabs.getTabAt(0).getText());
                        assertEquals("Modified response", tabs.getTabAt(1).getText());
                        tabs.getTabAt(0).getCustomView().performClick();
                    });
            clickChoice("Original request");
            try {
                await(
                        () ->
                                read(
                                        a ->
                                                ((HttpMessageView)
                                                                details.findViewById(
                                                                                R.id
                                                                                        .exchange_message_list)
                                                                        .getParent())
                                                        .searchText()
                                                        .toString()
                                                        .contains("before=1")));
            } catch (AssertionError failed) {
                throw new AssertionError(
                        read(
                                a ->
                                        "Tab="
                                                + ((TabLayout)
                                                                details.findViewById(
                                                                        R.id.exchange_tabs))
                                                        .getTabAt(0)
                                                        .getText()
                                                + " text="
                                                + ((HttpMessageView)
                                                                details.findViewById(
                                                                                R.id
                                                                                        .exchange_message_list)
                                                                        .getParent())
                                                        .searchText()),
                        failed);
            }
            scenario.onActivity(
                    a -> {
                        TabLayout tabs = details.findViewById(R.id.exchange_tabs);
                        tabs.getTabAt(1).getCustomView().performClick();
                    });
            clickChoice("Original response");
            await(
                    () ->
                            read(
                                    a ->
                                            ((HttpMessageView)
                                                            details.findViewById(
                                                                            R.id
                                                                                    .exchange_response_message_list)
                                                                    .getParent())
                                                    .searchText()
                                                    .toString()
                                                    .contains("received 0")));
            Thread.sleep(350);
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            try (var out =
                    new java.io.FileOutputStream(
                            new java.io.File(
                                    InstrumentationRegistry.getInstrumentation()
                                            .getTargetContext()
                                            .getCacheDir(),
                                    "message-original-versions.png"))) {
                var image =
                        InstrumentationRegistry.getInstrumentation()
                                .getUiAutomation()
                                .takeScreenshot();
                image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
                image.recycle();
            }
        }
    }

    @Test
    public void quietPrivacyChangesStayAccessibleWithoutHidingManualEdits() throws Exception {
        launch();
        String owner = session.projectId();
        session.saveMatchReplace(owner, List.of(MatchReplace.privacyHeaderRule()))
                .get(10, TimeUnit.SECONDS);
        try (var origin = new UploadFixture();
                var socket = new Socket("127.0.0.1", session.engine.port())) {
            socket.setSoTimeout(10000);
            socket.getOutputStream()
                    .write(
                            ("GET "
                                            + origin.url()
                                            + "?before=1 HTTP/1.1\r\nHost: 127.0.0.1\r\nX-Requested-With: io.frankheat.gingersnap\r\n\r\n")
                                    .getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();
            await(
                    () ->
                            session.engine.pending().size() == 1
                                    && read(
                                            a ->
                                                    ((EditText) a.findViewById(R.id.intercept_raw))
                                                            .getText()
                                                            .toString()
                                                            .contains("before=1")));
            String id = session.engine.pending().get(0).exchange().id();
            assertTrue(session.engine.pending().get(0).exchange().quietRequest());
            assertFalse(versionShown());
            assertFalse(
                    read(
                            a ->
                                    ((EditText) a.findViewById(R.id.intercept_raw))
                                            .getText()
                                            .toString()
                                            .contains("X-Requested-With")));
            scenario.onActivity(a -> a.findViewById(R.id.intercept_editor_options).performClick());
            clickChoice("Show original request");
            await(() -> visibleOriginal().contains("X-Requested-With"));
            scenario.onActivity(a -> a.findViewById(R.id.intercept_editor_options).performClick());
            clickChoice("Show sent request");
            await(() -> read(a -> a.findViewById(R.id.intercept_raw).isShown()));
            assertFalse(versionShown());
            scenario.onActivity(
                    a -> {
                        EditText raw = a.findViewById(R.id.intercept_raw);
                        raw.setText(raw.getText().toString().replace("before=1", "after=2"));
                    });
            await(this::versionShown);
            // Reverting only the manual edit returns to the quiet presentation.
            scenario.onActivity(
                    a -> {
                        EditText raw = a.findViewById(R.id.intercept_raw);
                        raw.setText(raw.getText().toString().replace("after=2", "before=1"));
                    });
            await(() -> !versionShown());
            scenario.onActivity(
                    a -> {
                        EditText raw = a.findViewById(R.id.intercept_raw);
                        raw.setText(raw.getText().toString().replace("before=1", "after=2"));
                        a.findViewById(R.id.forward).performClick();
                    });
            assertNotNull(origin.received.poll(8, TimeUnit.SECONDS));
            await(
                    () ->
                            session.engine.pending().stream()
                                            .anyMatch(ProxyEngine.Pending::responseStage)
                                    && read(
                                            a ->
                                                    ((EditText) a.findViewById(R.id.intercept_raw))
                                                            .getText()
                                                            .toString()
                                                            .contains("received 0")));
            scenario.onActivity(a -> a.findViewById(R.id.forward).performClick());
            Head head = readHead(socket.getInputStream());
            readBody(socket.getInputStream(), head.headers(), false);
            session.flush().get(10, TimeUnit.SECONDS);
            var captured = session.exchange(owner, id).get(10, TimeUnit.SECONDS);
            assertFalse(captured.quietRequest());
            assertNotNull(captured.originalRequest());
            assertEquals("before=1", captured.originalRequest().uri().getQuery());
            assertEquals("after=2", captured.request().uri().getQuery());
        }
    }

    @Test
    public void quietHistoryVersionsSurviveReopenAndAreAvailableFromTheMenu() throws Exception {
        launch();
        session.engine.setIntercept(false);
        String owner = session.projectId();
        var original =
                new Request(
                        "GET",
                        java.net.URI.create("https://example.com/test"),
                        List.of(new Header("X-Requested-With", "io.frankheat.gingersnap")),
                        new byte[0]);
        var sent = new Request("GET", original.uri(), List.of(), new byte[0]);
        String id = java.util.UUID.randomUUID().toString();
        var capture =
                new ProxyEngine.Exchange(
                                id,
                                System.currentTimeMillis(),
                                "Browser",
                                sent,
                                new Response(200, "OK", List.of(), new byte[0]),
                                "Completed",
                                1,
                                "")
                        .originals(original, null)
                        .quiet(true, false);
        session.exchange(capture);
        session.flush().get(10, TimeUnit.SECONDS);
        session.closeProject().get(10, TimeUnit.SECONDS);
        session.openProject(owner).get(10, TimeUnit.SECONDS);
        var stored = session.exchange(owner, id).get(10, TimeUnit.SECONDS);
        assertTrue(stored.quietRequest());
        assertNotNull(stored.originalRequest());
        scenario.onActivity(
                a -> {
                    details = new ExchangeDetailsDialog(a, stored, Map.of());
                    details.show();
                    assertEquals(
                            "Request",
                            ((TabLayout) details.findViewById(R.id.exchange_tabs))
                                    .getTabAt(0)
                                    .getText());
                });
        await(() -> read(a -> details.findViewById(R.id.exchange_send_to).getWidth() > 0));
        scenario.onActivity(a -> details.findViewById(R.id.exchange_send_to).performClick());
        clickChoice("Show original request");
        await(
                () ->
                        read(
                                a ->
                                        "Original request"
                                                .contentEquals(
                                                        ((TabLayout)
                                                                        details.findViewById(
                                                                                R.id.exchange_tabs))
                                                                .getTabAt(0)
                                                                .getText())));
        assertTrue(
                read(
                        a ->
                                ((HttpMessageView)
                                                details.findViewById(R.id.exchange_message_list)
                                                        .getParent())
                                        .searchText()
                                        .toString()
                                        .contains("io.frankheat.gingersnap")));
        scenario.onActivity(a -> details.findViewById(R.id.exchange_send_to).performClick());
        clickChoice("Show sent request");
        await(
                () ->
                        read(
                                a ->
                                        "Request"
                                                .contentEquals(
                                                        ((TabLayout)
                                                                        details.findViewById(
                                                                                R.id.exchange_tabs))
                                                                .getTabAt(0)
                                                                .getText())));
    }

    @Test
    public void unchangedForwardRetainsQuietPrivacyFlagThroughBothInterceptStages()
            throws Exception {
        launch();
        String owner = session.projectId();
        session.saveMatchReplace(owner, List.of(MatchReplace.privacyHeaderRule()))
                .get(10, TimeUnit.SECONDS);
        try (var origin = new UploadFixture();
                var socket = new Socket("127.0.0.1", session.engine.port())) {
            socket.setSoTimeout(10000);
            socket.getOutputStream()
                    .write(
                            ("GET "
                                            + origin.url()
                                            + " HTTP/1.1\r\nHost: 127.0.0.1\r\nX-Requested-With: io.frankheat.gingersnap\r\n\r\n")
                                    .getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();
            await(
                    () ->
                            session.engine.pending().size() == 1
                                    && read(
                                            a ->
                                                    ((EditText) a.findViewById(R.id.intercept_raw))
                                                            .getText()
                                                            .toString()
                                                            .startsWith("GET ")));
            String id = session.engine.pending().get(0).exchange().id();
            scenario.onActivity(a -> a.findViewById(R.id.forward).performClick());
            assertNotNull(origin.received.poll(8, TimeUnit.SECONDS));
            await(
                    () ->
                            session.engine.pending().stream()
                                            .anyMatch(ProxyEngine.Pending::responseStage)
                                    && read(
                                            a ->
                                                    ((EditText) a.findViewById(R.id.intercept_raw))
                                                            .getText()
                                                            .toString()
                                                            .contains("received 0")));
            scenario.onActivity(a -> a.findViewById(R.id.forward).performClick());
            Head head = readHead(socket.getInputStream());
            readBody(socket.getInputStream(), head.headers(), false);
            session.flush().get(10, TimeUnit.SECONDS);
            var stored = session.exchange(owner, id).get(10, TimeUnit.SECONDS);
            assertTrue(stored.quietRequest());
            assertNotNull(stored.originalRequest());
            assertEquals(
                    "io.frankheat.gingersnap",
                    header(stored.originalRequest().headers(), "X-Requested-With"));
            assertEquals("", header(stored.request().headers(), "X-Requested-With"));
        }
    }
}

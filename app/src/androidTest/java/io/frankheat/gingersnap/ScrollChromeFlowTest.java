package io.frankheat.gingersnap;

import android.graphics.Rect;
import android.view.*;
import android.widget.EditText;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import org.junit.runner.RunWith;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class ScrollChromeFlowTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;
    private Session session;

    @Before
    public void setup() {
        session = Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
    }

    @After
    public void cleanup() {
        if (scenario != null) scenario.close();
    }

    private <T> T read(Function<MainActivity, T> action) {
        var value = new AtomicReference<T>();
        scenario.onActivity(a -> value.set(action.apply(a)));
        return value.get();
    }

    private void await(BooleanSupplier condition) throws Exception {
        long end = System.currentTimeMillis() + 8000;
        while (System.currentTimeMillis() < end) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(40);
        }
        assertTrue("Scroll chrome did not settle", condition.getAsBoolean());
    }

    private void launch(ToolLayout.Tool tool) {
        scenario = ActivityScenario.launch(MainActivity.class);
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_tools);
                    TabLayout tabs = a.findViewById(R.id.tool_tabs);
                    for (int i = 0; i < tabs.getTabCount(); i++)
                        if (tabs.getTabAt(i).getTag() == tool) tabs.getTabAt(i).select();
                });
    }

    private ScrollChromeBar top(MainActivity a) {
        return a.findViewById(R.id.tools_scroll_chrome);
    }

    private ScrollChromeBar bottom(MainActivity a) {
        return a.findViewById(R.id.navigation_scroll_chrome);
    }

    private void touch(long down, int action, float x, float y) {
        var event =
                MotionEvent.obtain(down, android.os.SystemClock.uptimeMillis(), action, x, y, 0);
        event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        try {
            assertTrue(
                    InstrumentationRegistry.getInstrumentation()
                            .getUiAutomation()
                            .injectInputEvent(event, true));
        } finally {
            event.recycle();
        }
    }

    private Rect bounds(int id) {
        return read(
                a -> {
                    var rect = new Rect();
                    assertTrue(a.findViewById(id).getGlobalVisibleRect(rect));
                    return rect;
                });
    }

    private void screenshot(String file) throws Exception {
        Thread.sleep(200);
        var bitmap =
                InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (var output =
                new java.io.FileOutputStream(
                        new java.io.File(
                                InstrumentationRegistry.getInstrumentation()
                                        .getTargetContext()
                                        .getCacheDir(),
                                file))) {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output);
        } finally {
            bitmap.recycle();
        }
    }

    private void drag(int id, boolean hide, boolean partial) throws Exception {
        Rect area = bounds(id);
        float density = read(a -> a.getResources().getDisplayMetrics().density),
                x = area.left + area.width() * .45f,
                y = area.top + area.height() * (hide ? .7f : .3f),
                sign = hide ? -1 : 1;
        long down = android.os.SystemClock.uptimeMillis();
        touch(down, MotionEvent.ACTION_DOWN, x, y);
        touch(down, MotionEvent.ACTION_MOVE, x, y + sign * 24 * density);
        Thread.sleep(90);
        if (partial) {
            scenario.onActivity(
                    a -> {
                        assertTrue(
                                "Top bar should be partially hidden",
                                top(a).getHeight() > 0 && top(a).getHeight() < top(a).fullHeight());
                        if (bottom(a).fullHeight() > 0)
                            assertTrue(
                                    "Bottom bar should be partially hidden",
                                    bottom(a).getHeight() > 0
                                            && bottom(a).getHeight() < bottom(a).fullHeight());
                    });
            screenshot("scroll-chrome-partial.png");
        }
        for (int i = 1; i <= 8; i++) {
            touch(down, MotionEvent.ACTION_MOVE, x, y + sign * (24 + 14 * i) * density);
            Thread.sleep(25);
        }
        touch(down, MotionEvent.ACTION_UP, x, y + sign * 136 * density);
        await(() -> read(a -> Math.abs(top(a).hidden() - (hide ? 1 : 0)) < .001f));
    }

    private void wheel(int id, float amount) {
        Rect area = bounds(id);
        var properties = new MotionEvent.PointerProperties();
        properties.id = 0;
        properties.toolType = MotionEvent.TOOL_TYPE_MOUSE;
        var coords = new MotionEvent.PointerCoords();
        coords.x = area.exactCenterX();
        coords.y = area.exactCenterY();
        coords.setAxisValue(MotionEvent.AXIS_VSCROLL, amount);
        long now = android.os.SystemClock.uptimeMillis();
        var event =
                MotionEvent.obtain(
                        now,
                        now,
                        MotionEvent.ACTION_SCROLL,
                        1,
                        new MotionEvent.PointerProperties[] {properties},
                        new MotionEvent.PointerCoords[] {coords},
                        0,
                        0,
                        1,
                        1,
                        0,
                        0,
                        InputDevice.SOURCE_MOUSE,
                        0);
        try {
            assertTrue(
                    InstrumentationRegistry.getInstrumentation()
                            .getUiAutomation()
                            .injectInputEvent(event, true));
        } finally {
            event.recycle();
        }
    }

    @Test
    public void historyHidesProgressivelyAndReverseScrollingRestoresBothBars() throws Exception {
        for (int i = 0; i < 140; i++) {
            var request =
                    new Request(
                            "GET",
                            java.net.URI.create("https://api.example.test/items/" + i),
                            List.of(),
                            new byte[0]);
            session.exchange(
                    new ProxyEngine.Exchange(
                            "chrome-" + i,
                            i + 1,
                            "Browser",
                            request,
                            new Response(200, "OK", List.of(), new byte[0]),
                            "Completed",
                            1,
                            ""));
        }
        session.flush().get(15, TimeUnit.SECONDS);
        launch(ToolLayout.Tool.HISTORY);
        await(
                () ->
                        read(
                                a ->
                                        ((RecyclerView) a.findViewById(R.id.history_list))
                                                        .getChildCount()
                                                > 3));
        scenario.onActivity(
                a -> ((RecyclerView) a.findViewById(R.id.history_list)).scrollToPosition(30));
        Thread.sleep(200);
        scenario.onActivity(
                a -> {
                    assertEquals(0, top(a).hidden(), 0);
                    assertEquals(0, bottom(a).hidden(), 0);
                });
        drag(R.id.history_list, true, true);
        scenario.onActivity(a -> ((RecyclerView) a.findViewById(R.id.history_list)).stopScroll());
        scenario.onActivity(
                a -> {
                    assertEquals(0, top(a).getHeight());
                    assertEquals(0, bottom(a).getHeight());
                });
        screenshot("scroll-chrome-history-hidden.png");
        drag(R.id.history_list, false, true);
        scenario.onActivity(
                a -> {
                    assertEquals(top(a).fullHeight(), top(a).getHeight());
                    assertEquals(bottom(a).fullHeight(), bottom(a).getHeight());
                });
        scenario.onActivity(a -> ((RecyclerView) a.findViewById(R.id.history_list)).stopScroll());
        wheel(R.id.history_list, -4);
        await(() -> read(a -> top(a).hidden() == 1));
        wheel(R.id.history_list, 4);
        await(() -> read(a -> top(a).hidden() == 0));
    }

    @Test
    public void nativeEditorKeepsItsDraftAndKeyboardPreservesHiddenChrome() throws Exception {
        String body = "sample line for reading\n".repeat(1200);
        session.repeaterTabs()
                .add(
                        new Request(
                                "POST",
                                java.net.URI.create("https://example.test/"),
                                List.of(new Header("Content-Type", "text/plain")),
                                body.getBytes(StandardCharsets.UTF_8)));
        launch(ToolLayout.Tool.REPEATER);
        await(() -> read(a -> a.findViewById(R.id.repeater_raw).getHeight() > 100));
        scenario.onActivity(
                a -> {
                    EditText raw = a.findViewById(R.id.repeater_raw);
                    raw.setShowSoftInputOnFocus(false);
                    raw.requestFocus();
                    raw.setSelection(0);
                });
        Thread.sleep(200);
        scenario.onActivity(
                a -> {
                    EditText raw = a.findViewById(R.id.repeater_raw);
                    raw.scrollTo(0, raw.getLayout().getLineTop(150));
                });
        Thread.sleep(200);
        scenario.onActivity(
                a -> {
                    EditText raw = a.findViewById(R.id.repeater_raw);
                    assertTrue(
                            "Initial reading position was not established: " + raw.getScrollY(),
                            raw.getScrollY() > raw.getLineHeight() * 100);
                });
        String draft =
                read(a -> ((EditText) a.findViewById(R.id.repeater_raw)).getText().toString());
        drag(R.id.repeater_raw, true, true);
        scenario.onActivity(
                a -> {
                    EditText raw = a.findViewById(R.id.repeater_raw);
                    assertEquals(draft, raw.getText().toString());
                    assertTrue(
                            "Editor jumped back to the caret: " + raw.getScrollY(),
                            raw.getScrollY() > raw.getLineHeight() * 100);
                });
        screenshot("scroll-chrome-editor-hidden.png");
        Rect options = bounds(R.id.repeater_tab_options);
        long tap = android.os.SystemClock.uptimeMillis();
        touch(tap, MotionEvent.ACTION_DOWN, options.exactCenterX(), options.exactCenterY());
        touch(tap, MotionEvent.ACTION_UP, options.exactCenterX(), options.exactCenterY());
        Thread.sleep(300);
        scenario.onActivity(
                a -> {
                    EditText raw = a.findViewById(R.id.repeater_raw);
                    assertTrue(
                            "Opening options moved the reading position",
                            raw.getScrollY() > raw.getLineHeight() * 100);
                });
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        Thread.sleep(250);
        drag(R.id.repeater_raw, false, true);
        drag(R.id.repeater_raw, true, false);
        scenario.onActivity(
                a -> {
                    EditText raw = a.findViewById(R.id.repeater_raw);
                    raw.setShowSoftInputOnFocus(true);
                    ((android.view.inputmethod.InputMethodManager)
                                    a.getSystemService(
                                            android.content.Context.INPUT_METHOD_SERVICE))
                            .showSoftInput(
                                    raw, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
                });
        await(
                () ->
                        read(
                                a -> {
                                    var insets =
                                            androidx.core.view.ViewCompat.getRootWindowInsets(
                                                    a.findViewById(R.id.repeater_raw));
                                    return insets != null
                                            && insets.isVisible(
                                                    androidx.core.view.WindowInsetsCompat.Type
                                                            .ime());
                                }));
        Thread.sleep(300);
        scenario.onActivity(
                a -> {
                    assertEquals(1, top(a).hidden(), 0);
                    assertEquals(1, bottom(a).hidden(), 0);
                });
        Rect editor = bounds(R.id.repeater_raw);
        long tapEditor = android.os.SystemClock.uptimeMillis();
        touch(tapEditor, MotionEvent.ACTION_DOWN, editor.exactCenterX(), editor.exactCenterY());
        touch(tapEditor, MotionEvent.ACTION_UP, editor.exactCenterX(), editor.exactCenterY());
        scenario.onActivity(
                a -> {
                    assertEquals(1, top(a).hidden(), 0);
                    assertEquals(1, bottom(a).hidden(), 0);
                });
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        await(
                () ->
                        read(
                                a -> {
                                    var insets =
                                            androidx.core.view.ViewCompat.getRootWindowInsets(
                                                    a.findViewById(R.id.repeater_raw));
                                    return insets != null
                                            && !insets.isVisible(
                                                    androidx.core.view.WindowInsetsCompat.Type
                                                            .ime());
                                }));
        Thread.sleep(300);
        scenario.onActivity(
                a -> {
                    assertEquals(1, top(a).hidden(), 0);
                    assertEquals(1, bottom(a).hidden(), 0);
                    assertEquals(
                            draft,
                            ((EditText) a.findViewById(R.id.repeater_raw)).getText().toString());
                });
        drag(R.id.repeater_raw, false, true);
    }

    @Test
    public void renderedResponseScrollingUsesTheSameBarsAndChangingToolRestoresThem()
            throws Exception {
        launch(ToolLayout.Tool.REPEATER);
        scenario.onActivity(
                a -> {
                    HttpMessageView reply =
                            (HttpMessageView)
                                    a.findViewById(R.id.repeater_message_list).getParent();
                    reply.response(
                            new Response(
                                    200,
                                    "OK",
                                    List.of(new Header("Content-Type", "text/plain")),
                                    "response line\n"
                                            .repeat(6000)
                                            .getBytes(StandardCharsets.UTF_8)));
                    ((TabLayout) a.findViewById(R.id.repeater_tabs)).getTabAt(1).select();
                });
        await(
                () ->
                        read(
                                a ->
                                        ((RecyclerView) a.findViewById(R.id.repeater_message_list))
                                                        .getChildCount()
                                                > 0));
        drag(R.id.repeater_message_list, true, true);
        scenario.onActivity(
                a -> {
                    var tabs = (TabLayout) a.findViewById(R.id.tool_tabs);
                    tabs.getTabAt(0).select();
                });
        await(() -> read(a -> top(a).hidden() == 0 && bottom(a).hidden() == 0));
    }

    @Test
    public void interceptRestoresNavigationAfterTheLastMessageIsDropped() throws Exception {
        try (var origin = new UploadFixture()) {
            launch(ToolLayout.Tool.INTERCEPT);
            session.engine.setInterceptionPolicy(new InterceptPolicy(true, false, ""));
            session.engine.setIntercept(true);
            try (var socket = new java.net.Socket("127.0.0.1", session.engine.port())) {
                byte[] body = "intercept line\n".repeat(1000).getBytes(StandardCharsets.UTF_8);
                socket.getOutputStream()
                        .write(
                                ("POST "
                                                + origin.url()
                                                + " HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: text/plain\r\nContent-Length: "
                                                + body.length
                                                + "\r\n\r\n")
                                        .getBytes(StandardCharsets.US_ASCII));
                socket.getOutputStream().write(body);
                socket.getOutputStream().flush();
                await(
                        () ->
                                session.engine.pending().size() == 1
                                        && read(a -> a.findViewById(R.id.intercept_raw).isShown()));
                scenario.onActivity(
                        a ->
                                ((EditText) a.findViewById(R.id.intercept_raw))
                                        .setShowSoftInputOnFocus(false));
                drag(R.id.intercept_raw, true, true);
                scenario.onActivity(a -> a.findViewById(R.id.drop).performClick());
                await(() -> read(a -> top(a).hidden() == 0 && bottom(a).hidden() == 0));
                assertTrue(session.engine.pending().isEmpty());
            } finally {
                session.engine.setIntercept(false);
            }
        }
    }

    @Test
    public void repeatedForwardTapsKeepTheActionStationaryAndNeverOpenTheKeyboard()
            throws Exception {
        List<java.net.Socket> sockets = new ArrayList<>();
        try (var origin = new UploadFixture()) {
            launch(ToolLayout.Tool.INTERCEPT);
            session.engine.setInterceptionPolicy(new InterceptPolicy(true, false, ""));
            session.engine.setIntercept(true);
            for (int i = 0; i < 6; i++) {
                var socket = new java.net.Socket("127.0.0.1", session.engine.port());
                sockets.add(socket);
                byte[] body =
                        ("queued request " + i + "\n")
                                .repeat(1000)
                                .getBytes(StandardCharsets.UTF_8);
                socket.getOutputStream()
                        .write(
                                ("POST "
                                                + origin.url()
                                                + " HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: text/plain\r\nContent-Length: "
                                                + body.length
                                                + "\r\n\r\n")
                                        .getBytes(StandardCharsets.US_ASCII));
                socket.getOutputStream().write(body);
                socket.getOutputStream().flush();
            }
            await(
                    () ->
                            session.engine.pending().size() == 6
                                    && read(a -> a.findViewById(R.id.intercept_raw).isShown()));
            drag(R.id.intercept_raw, true, false);
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            Rect action = bounds(R.id.forward);
            for (int remaining = 5; remaining >= 1; remaining--) {
                long tap = android.os.SystemClock.uptimeMillis();
                touch(tap, MotionEvent.ACTION_DOWN, action.exactCenterX(), action.exactCenterY());
                touch(tap, MotionEvent.ACTION_UP, action.exactCenterX(), action.exactCenterY());
                int count = remaining;
                try {
                    await(() -> session.engine.pending().size() == count);
                } catch (AssertionError failure) {
                    screenshot("forward-tap-failed.png");
                    throw new AssertionError(
                            "Expected "
                                    + count
                                    + " pending, got "
                                    + session.engine.pending().size()
                                    + "; original bounds="
                                    + action
                                    + " current="
                                    + bounds(R.id.forward),
                            failure);
                }
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                assertEquals(
                        "Forward moved while advancing the queue", action, bounds(R.id.forward));
                scenario.onActivity(
                        a -> {
                            assertEquals(1, top(a).hidden(), 0);
                            assertEquals(1, bottom(a).hidden(), 0);
                            var insets =
                                    androidx.core.view.ViewCompat.getRootWindowInsets(
                                            a.findViewById(R.id.intercept_raw));
                            assertNotNull(insets);
                            assertFalse(
                                    "Forward tap reached the editor",
                                    insets.isVisible(
                                            androidx.core.view.WindowInsetsCompat.Type.ime()));
                        });
            }
        } finally {
            session.engine.setIntercept(false);
            for (var socket : sockets) socket.close();
        }
    }

    @Test
    public void intruderTemplateUsesTheSameProgressiveReadingGesture() throws Exception {
        session.intruder
                .create(
                        session.projectId(),
                        new Request(
                                "POST",
                                java.net.URI.create("https://example.test/"),
                                List.of(new Header("Content-Type", "text/plain")),
                                "intruder line\n".repeat(1000).getBytes(StandardCharsets.UTF_8)))
                .get(10, TimeUnit.SECONDS);
        launch(ToolLayout.Tool.INTRUDER);
        await(
                () ->
                        read(
                                a ->
                                        a.findViewById(R.id.intruder_raw).isShown()
                                                && ((EditText) a.findViewById(R.id.intruder_raw))
                                                                .length()
                                                        > 1000));
        scenario.onActivity(
                a -> ((EditText) a.findViewById(R.id.intruder_raw)).setShowSoftInputOnFocus(false));
        String draft =
                read(a -> ((EditText) a.findViewById(R.id.intruder_raw)).getText().toString());
        drag(R.id.intruder_raw, true, true);
        drag(R.id.intruder_raw, false, true);
        scenario.onActivity(
                a ->
                        assertEquals(
                                draft,
                                ((EditText) a.findViewById(R.id.intruder_raw))
                                        .getText()
                                        .toString()));
    }

    @Test
    public void binaryRequestHeadersUseTheScrollableMessageContainer() throws Exception {
        byte[] body = new byte[120000];
        new Random(7).nextBytes(body);
        session.repeaterTabs()
                .add(
                        new Request(
                                "POST",
                                java.net.URI.create("https://example.test/binary"),
                                List.of(new Header("Content-Type", "application/octet-stream")),
                                body));
        launch(ToolLayout.Tool.REPEATER);
        await(
                () ->
                        read(
                                a ->
                                        a.findViewById(R.id.repeater_raw).isShown()
                                                && a.findViewById(R.id.repeater_request)
                                                        .isShown()));
        scenario.onActivity(
                a -> ((EditText) a.findViewById(R.id.repeater_raw)).setShowSoftInputOnFocus(false));
        drag(R.id.repeater_raw, true, true);
        scenario.onActivity(
                a -> {
                    assertEquals(1, top(a).hidden(), 0);
                    assertEquals(1, bottom(a).hidden(), 0);
                });
    }
}

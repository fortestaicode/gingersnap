package io.frankheat.gingersnap;

import android.content.pm.ActivityInfo;
import android.graphics.Rect;
import android.view.*;
import android.widget.*;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import org.junit.runner.RunWith;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class RepeaterFloatingFlowTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;

    @Before
    public void open() {
        var session = Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        session.repeaterTabs()
                .add(
                        new Request(
                                "POST",
                                java.net.URI.create("https://api.example.test:8443/path"),
                                List.of(new Header("Content-Type", "text/plain")),
                                ("sample line\n".repeat(100) + "last needle")
                                        .getBytes(StandardCharsets.UTF_8)));
        scenario = ActivityScenario.launch(MainActivity.class);
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_tools);
                    var tabs = (TabLayout) a.findViewById(R.id.tool_tabs);
                    for (int i = 0; i < tabs.getTabCount(); i++)
                        if (tabs.getTabAt(i).getTag() == ToolLayout.Tool.REPEATER)
                            tabs.getTabAt(i).select();
                });
    }

    @After
    public void close() {
        if (scenario != null) {
            scenario.onActivity(
                    a -> a.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED));
            scenario.close();
        }
    }

    private <T> T read(Function<MainActivity, T> fn) {
        var value = new AtomicReference<T>();
        scenario.onActivity(a -> value.set(fn.apply(a)));
        return value.get();
    }

    private void await(BooleanSupplier condition) throws Exception {
        long end = System.currentTimeMillis() + 8000;
        while (System.currentTimeMillis() < end) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(40);
        }
        assertTrue("Floating layout did not settle", condition.getAsBoolean());
    }

    private Rect rect(View view) {
        var value = new Rect();
        assertTrue(view.getGlobalVisibleRect(value));
        return value;
    }

    private void screenshot(String name) throws Exception {
        Thread.sleep(200);
        var bitmap =
                InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (var output =
                new java.io.FileOutputStream(
                        new java.io.File(
                                InstrumentationRegistry.getInstrumentation()
                                        .getTargetContext()
                                        .getCacheDir(),
                                name))) {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output);
        } finally {
            bitmap.recycle();
        }
    }

    private void drag(int id, float dx, float dy, int end) {
        scenario.onActivity(
                a -> {
                    Rect bounds = rect(a.findViewById(id));
                    long down = android.os.SystemClock.uptimeMillis();
                    for (int i = 0; i <= 5; i++) {
                        int action =
                                i == 0
                                        ? MotionEvent.ACTION_DOWN
                                        : i == 5 ? end : MotionEvent.ACTION_MOVE;
                        MotionEvent event =
                                MotionEvent.obtain(
                                        down,
                                        down + i * 10,
                                        action,
                                        bounds.centerX() + i * dx * bounds.width() / 5,
                                        bounds.centerY() + i * dy * bounds.height() / 5,
                                        0);
                        try {
                            event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                            a.dispatchTouchEvent(event);
                        } finally {
                            event.recycle();
                        }
                    }
                });
    }

    @Test
    public void swipeBetweenMessagePanesKeepsDraftAndIgnoresVerticalAndCancelledDrags()
            throws Exception {
        await(() -> read(a -> a.findViewById(R.id.repeater_raw).getHeight() > 0));
        Assume.assumeTrue(read(a -> a.findViewById(R.id.repeater_tabs).isShown()));
        String draft =
                read(a -> ((EditText) a.findViewById(R.id.repeater_raw)).getText().toString());
        drag(R.id.repeater_raw, -.35f, 0, MotionEvent.ACTION_CANCEL);
        drag(R.id.repeater_raw, 0, -.3f, MotionEvent.ACTION_UP);
        assertTrue(read(a -> a.findViewById(R.id.repeater_raw).isShown()));
        drag(R.id.repeater_raw, -.35f, 0, MotionEvent.ACTION_UP);
        await(
                () ->
                        read(
                                a ->
                                        a.findViewById(R.id.tool_response_pane).isShown()
                                                && a.findViewById(R.id.tool_response_pane)
                                                                .getWidth()
                                                        > 0));
        drag(R.id.tool_response_pane, .35f, 0, MotionEvent.ACTION_UP);
        await(() -> read(a -> a.findViewById(R.id.repeater_raw).isShown()));
        assertEquals(
                draft,
                read(a -> ((EditText) a.findViewById(R.id.repeater_raw)).getText().toString()));
    }

    @Test
    public void scrollableEditorReceivesEntireDragAndTabsStillSwipe() throws Exception {
        var lastEvent = new java.util.concurrent.atomic.AtomicInteger(-1);
        await(() -> read(a -> a.findViewById(R.id.repeater_raw).getHeight() > 0));
        Assume.assumeTrue(read(a -> a.findViewById(R.id.repeater_tabs).isShown()));
        scenario.onActivity(
                a -> {
                    EditText field = a.findViewById(R.id.repeater_raw);
                    field.setText(
                            "GET / HTTP/1.1\nHost: example.test\n\n"
                                    + ("x".repeat(300) + "\n").repeat(45));
                    field.requestFocus();
                    field.setHorizontallyScrolling(true);
                    field.setOnTouchListener(
                            (v, event) -> {
                                lastEvent.set(event.getActionMasked());
                                return false;
                            });
                    field.setSelection(0);
                });
        await(() -> read(a -> a.findViewById(R.id.repeater_raw).canScrollHorizontally(1)));
        drag(R.id.repeater_raw, -.35f, 0, MotionEvent.ACTION_UP);
        // Intercepting the drag would send ACTION_CANCEL to the field instead.
        assertEquals(MotionEvent.ACTION_UP, lastEvent.get());
        drag(R.id.repeater_tabs, -.45f, 0, MotionEvent.ACTION_UP);
        await(() -> read(a -> a.findViewById(R.id.tool_response_pane).isShown()));
    }

    @Test
    public void defaultLayoutHasOnlyContextAndSelectorWithFloatingActions() throws Exception {
        await(() -> read(a -> a.findViewById(R.id.replay_send).getHeight() > 0));
        scenario.onActivity(
                a -> {
                    assertTrue(a.findViewById(R.id.navigation).isShown());
                    assertTrue(a.findViewById(R.id.tool_tabs).isShown());
                    assertTrue(a.findViewById(R.id.repeater_session_picker).isShown());
                    assertFalse(a.findViewById(R.id.repeater_request_display_options).isShown());
                    Rect
                            context =
                                    rect(
                                            RepeaterUi.workspace(a)
                                                    .findViewById(R.id.editor_context_bar)),
                            selector =
                                    rect(
                                            RepeaterUi.workspace(a)
                                                    .findViewById(R.id.message_read_controls)),
                            editor = rect(a.findViewById(R.id.repeater_raw)),
                            send = rect(a.findViewById(R.id.replay_send));
                    assertEquals(
                            context.bottom,
                            selector.top,
                            4 * a.getResources().getDisplayMetrics().density);
                    assertTrue(
                            "Selector overlaps editor: " + selector + " / " + editor,
                            selector.bottom
                                    <= editor.top
                                            + Math.ceil(
                                                    a.getResources().getDisplayMetrics().density));
                    assertTrue(
                            "Send is not below editor center: " + send + " / " + editor,
                            send.top > editor.centerY());
                    var raw = (EditText) a.findViewById(R.id.repeater_raw);
                    assertTrue(raw.getPaddingBottom() > 80);
                    raw.requestFocus();
                    raw.setSelection(raw.length());
                    raw.bringPointIntoView(raw.length());
                });
        Thread.sleep(250);
        scenario.onActivity(
                a -> {
                    EditText raw = a.findViewById(R.id.repeater_raw);
                    Rect area = rect(raw),
                            actions = rect(a.findViewById(R.id.repeater_floating_actions));
                    int baseline =
                            area.top
                                    + raw.getTotalPaddingTop()
                                    + raw.getLayout().getLineBottom(raw.getLineCount() - 1)
                                    - raw.getScrollY();
                    assertTrue("Last line is covered by actions", baseline <= actions.top);
                });
        screenshot("repeater-floating-default.png");
        RepeaterUi.mode(scenario, "Raw");
        scenario.onActivity(
                a -> {
                    assertTrue(
                            ((EditText) a.findViewById(R.id.repeater_raw))
                                    .getText()
                                    .toString()
                                    .endsWith("last needle"));
                    assertEquals(2, Session.get(a).repeaterTabs().entries().size());
                });
        RepeaterUi.openSessions(scenario);
        screenshot("repeater-request-picker.png");
        RepeaterUi.options(scenario, R.id.repeater_tab_new);
        scenario.onActivity(
                a -> {
                    var tabs = Session.get(a).repeaterTabs();
                    assertEquals(3, tabs.entries().size());
                    assertSame(tabs.entries().get(2), tabs.selected());
                });
    }

    @Test
    public void findKeyboardAndLandscapeKeepControlsAndDraftReachable() throws Exception {
        RepeaterUi.options(scenario);
        RepeaterUi.click("Find in message");
        await(() -> read(a -> RepeaterUi.workspace(a).requestView.findBar().active()));
        scenario.onActivity(
                a ->
                        ((EditText)
                                        RepeaterUi.workspace(a)
                                                .requestView
                                                .findBar()
                                                .findViewById(R.id.message_find_query))
                                .setText("needle"));
        await(
                () ->
                        read(
                                a ->
                                        "1/1"
                                                .contentEquals(
                                                        ((TextView)
                                                                        RepeaterUi.workspace(a)
                                                                                .requestView
                                                                                .findBar()
                                                                                .findViewById(
                                                                                        R.id
                                                                                                .message_find_count))
                                                                .getText())));
        await(
                () ->
                        read(
                                a ->
                                        androidx.core.view.ViewCompat.getRootWindowInsets(
                                                        a.findViewById(R.id.repeater_raw))
                                                .isVisible(
                                                        androidx.core.view.WindowInsetsCompat.Type
                                                                .ime())));
        Thread.sleep(500);
        scenario.onActivity(
                a -> {
                    Rect find = rect(RepeaterUi.workspace(a).requestView.findBar()),
                            actions = rect(a.findViewById(R.id.repeater_floating_actions));
                    assertTrue("Actions overlap Find", actions.bottom <= find.top);
                    assertTrue(a.findViewById(R.id.repeater_raw).getHeight() > 0);
                });
        screenshot("repeater-floating-find-keyboard.png");
        scenario.onActivity(
                a -> a.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE));
        await(
                () ->
                        read(
                                a ->
                                        a.getResources().getConfiguration().orientation
                                                == android.content.res.Configuration
                                                        .ORIENTATION_LANDSCAPE));
        Thread.sleep(600);
        screenshot("repeater-floating-find-landscape.png");
        scenario.onActivity(
                a -> {
                    assertTrue(
                            "Options hidden", a.findViewById(R.id.repeater_tab_options).isShown());
                    assertTrue("Send hidden", a.findViewById(R.id.replay_send).isShown());
                    assertTrue(
                            "Editor has zero height",
                            a.findViewById(R.id.repeater_raw).getHeight() > 0);
                    assertTrue(
                            ((EditText) a.findViewById(R.id.repeater_raw))
                                    .getText()
                                    .toString()
                                    .endsWith("last needle"));
                });
        screenshot("repeater-floating-find-landscape.png");
        scenario.onActivity(
                a ->
                        androidx.core.view.WindowCompat.getInsetsController(
                                        a.getWindow(), a.findViewById(R.id.repeater_raw))
                                .hide(androidx.core.view.WindowInsetsCompat.Type.ime()));
        await(
                () ->
                        read(
                                a ->
                                        a.findViewById(R.id.tool_tabs).isShown()
                                                && RepeaterUi.workspace(a)
                                                        .findViewById(R.id.editor_context_bar)
                                                        .isShown()));
    }
}

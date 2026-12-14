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
        RepeaterUi.closeSessions(scenario);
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

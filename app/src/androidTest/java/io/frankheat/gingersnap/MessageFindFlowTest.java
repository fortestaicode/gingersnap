package io.frankheat.gingersnap;

import android.view.*;
import android.widget.*;
import androidx.recyclerview.widget.*;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import org.junit.runner.RunWith;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class MessageFindFlowTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;
    private ExchangeDetailsDialog details;

    @Before
    public void open() {
        scenario = ActivityScenario.launch(MainActivity.class);
    }

    @After
    public void close() {
        if (details != null) scenario.onActivity(a -> details.dismiss());
        scenario.close();
    }

    private <T> T read(Function<MainActivity, T> value) {
        AtomicReference<T> result = new AtomicReference<>();
        scenario.onActivity(a -> result.set(value.apply(a)));
        return result.get();
    }

    private void await(BooleanSupplier condition) throws Exception {
        long end = System.currentTimeMillis() + 10000;
        while (System.currentTimeMillis() < end) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(40);
        }
        fail("Message search did not settle");
    }

    private ToolMessageWorkspace workspace(MainActivity activity) {
        View parent = activity.findViewById(R.id.repeater_raw);
        while (!(parent instanceof ToolMessageWorkspace)) parent = (View) parent.getParent();
        return (ToolMessageWorkspace) parent;
    }

    private void repeater() {
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_tools);
                    TabLayout tabs = a.findViewById(R.id.tool_tabs);
                    for (int i = 0; i < tabs.getTabCount(); i++)
                        if (tabs.getTabAt(i).getTag() == ToolLayout.Tool.REPEATER)
                            tabs.getTabAt(i).select();
                });
    }

    private String counter(MessageFindBar bar) {
        return ((TextView) bar.findViewById(R.id.message_find_count)).getText().toString();
    }

    private void screenshot(String name) throws Exception {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(150);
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
    public void lastMatchDoesNotScrollPastTheEndOfAnEditableMessage() throws Exception {
        repeater();
        scenario.onActivity(
                a -> {
                    EditText editor = a.findViewById(R.id.repeater_raw);
                    editor.setText(
                            "GET / HTTP/1.1\nHost: example.test\n\n"
                                    + "line\n".repeat(150)
                                    + "last match");
                });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        scenario.onActivity(
                a -> {
                    EditText editor = a.findViewById(R.id.repeater_raw);
                    MessageFindBar.scroll(editor, editor.length());
                });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        scenario.onActivity(
                a -> {
                    EditText editor = a.findViewById(R.id.repeater_raw);
                    int viewport =
                            editor.getHeight()
                                    - editor.getTotalPaddingTop()
                                    - editor.getTotalPaddingBottom();
                    assertTrue(
                            "Find must not leave blank space below the document",
                            editor.getScrollY()
                                    <= Math.max(0, editor.getLayout().getHeight() - viewport));
                });
    }

    @Test
    public void capturedResponseSearchIncludesHeadersAndAllChunksAndWraps() throws Exception {
        byte[] body =
                ("x".repeat(5000) + "Secret" + "x".repeat(9000) + "SECRET")
                        .getBytes(StandardCharsets.UTF_8);
        var response =
                new Response(
                        200,
                        "OK",
                        List.of(
                                new Header("X-Token", "secret"),
                                new Header("Content-Type", "text/plain")),
                        body);
        var request =
                new Request("GET", URI.create("https://example.test/"), List.of(), new byte[0]);
        scenario.onActivity(
                a -> {
                    details =
                            new ExchangeDetailsDialog(
                                    a,
                                    new ProxyEngine.Exchange(
                                            "find",
                                            1,
                                            "Browser",
                                            request,
                                            response,
                                            "Completed",
                                            1,
                                            ""),
                                    Map.of());
                    details.show();
                    ((TabLayout) details.findViewById(R.id.exchange_tabs)).getTabAt(1).select();
                    ((HttpMessageView)
                                    details.findViewById(R.id.exchange_response_message_list)
                                            .getParent())
                            .findBar()
                            .open();
                    ((EditText)
                                    details.findViewById(R.id.exchange_response_pane)
                                            .findViewById(R.id.message_find_query))
                            .setText("SeCrEt");
                });
        await(
                () ->
                        read(
                                a ->
                                        "1/3"
                                                .equals(
                                                        ((TextView)
                                                                        details.findViewById(
                                                                                        R.id
                                                                                                .exchange_response_pane)
                                                                                .findViewById(
                                                                                        R.id
                                                                                                .message_find_count))
                                                                .getText()
                                                                .toString())));
        scenario.onActivity(
                a ->
                        details.findViewById(R.id.exchange_response_pane)
                                .findViewById(R.id.message_find_previous)
                                .performClick());
        await(
                () ->
                        read(
                                a ->
                                        "3/3"
                                                .equals(
                                                        ((TextView)
                                                                        details.findViewById(
                                                                                        R.id
                                                                                                .exchange_response_pane)
                                                                                .findViewById(
                                                                                        R.id
                                                                                                .message_find_count))
                                                                .getText()
                                                                .toString())));
        await(
                () ->
                        read(
                                a ->
                                        ((LinearLayoutManager)
                                                                ((RecyclerView)
                                                                                details
                                                                                        .findViewById(
                                                                                                R.id
                                                                                                        .exchange_response_message_list))
                                                                        .getLayoutManager())
                                                        .findFirstVisibleItemPosition()
                                                > 1));
        screenshot("message-find-response.png");
        scenario.onActivity(
                a -> {
                    details.findViewById(R.id.exchange_response_pane)
                            .findViewById(R.id.message_find_next)
                            .performClick();
                    assertEquals(
                            "1/3",
                            ((TextView)
                                            details.findViewById(R.id.exchange_response_pane)
                                                    .findViewById(R.id.message_find_count))
                                    .getText()
                                    .toString());
                    details.findViewById(R.id.exchange_response_pane)
                            .findViewById(R.id.message_find_close)
                            .performClick();
                    assertEquals(
                            View.GONE,
                            details.findViewById(R.id.exchange_response_pane)
                                    .findViewById(R.id.message_find_bar)
                                    .getVisibility());
                    assertArrayEquals(body, response.body());
                });
    }

    @Test
    public void editableDraftSearchTracksEditsWithoutChangingTextOrCaret() throws Exception {
        repeater();
        String draft =
                "POST / HTTP/1.1\nHost: example.test\nX-Test: needle\nContent-Type: application/json\n\n{\"token\":\"Needle\"}";
        scenario.onActivity(
                a -> {
                    EditText raw = a.findViewById(R.id.repeater_raw);
                    raw.setText(draft);
                    raw.setSelection(8);
                    workspace(a).findCurrent();
                    ((EditText)
                                    workspace(a)
                                            .requestView
                                            .findBar()
                                            .findViewById(R.id.message_find_query))
                            .setText("needle");
                });
        await(() -> read(a -> counter(workspace(a).requestView.findBar()).equals("1/2")));
        scenario.onActivity(
                a -> {
                    EditText raw = a.findViewById(R.id.repeater_raw);
                    assertEquals(draft, raw.getText().toString());
                    assertEquals(8, raw.getSelectionStart());
                    workspace(a)
                            .requestView
                            .findBar()
                            .findViewById(R.id.message_find_next)
                            .performClick();
                    assertEquals("2/2", counter(workspace(a).requestView.findBar()));
                    raw.getText().append(" needle");
                });
        await(() -> read(a -> counter(workspace(a).requestView.findBar()).equals("1/3")));
        screenshot("message-find-draft.png");
        scenario.onActivity(
                a -> {
                    var bar = workspace(a).requestView.findBar();
                    ((EditText) bar.findViewById(R.id.message_find_query)).setText("needle");
                    ((EditText) bar.findViewById(R.id.message_find_query)).setText("absent");
                });
        await(() -> read(a -> counter(workspace(a).requestView.findBar()).equals("0/0")));
        scenario.onActivity(
                a -> {
                    workspace(a)
                            .requestView
                            .findBar()
                            .findViewById(R.id.message_find_close)
                            .performClick();
                    assertEquals(
                            draft + " needle",
                            ((EditText) a.findViewById(R.id.repeater_raw)).getText().toString());
                });
    }

    @Test
    public void binaryRequestSearchIncludesEditableHeadersAndBodyAndHexOffsets() throws Exception {
        byte[] body = {0, 110, 101, 101, 100, 108, 101, (byte) 255};
        var request =
                new Request(
                        "POST",
                        URI.create("https://example.test/"),
                        List.of(
                                new Header("X-Test", "needle"),
                                new Header("Content-Type", "application/octet-stream")),
                        body);
        scenario.onActivity(a -> Session.get(a).repeaterTabs().add(request));
        scenario.recreate();
        repeater();
        scenario.onActivity(
                a -> {
                    workspace(a).findCurrent();
                    ((EditText)
                                    workspace(a)
                                            .requestView
                                            .findBar()
                                            .findViewById(R.id.message_find_query))
                            .setText("needle");
                });
        await(() -> read(a -> counter(workspace(a).requestView.findBar()).equals("1/2")));
        scenario.onActivity(
                a -> {
                    workspace(a)
                            .requestView
                            .findBar()
                            .findViewById(R.id.message_find_next)
                            .performClick();
                    assertEquals("2/2", counter(workspace(a).requestView.findBar()));
                    workspace(a).requestView.findBar().close();
                });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(250);
        RepeaterUi.options(scenario);
        RepeaterUi.click("View mode: Pretty");
        click("Hex");
        await(() -> read(a -> workspace(a).requestView.mode() == HttpMessageDocument.Mode.HEX));
        scenario.onActivity(
                a -> {
                    workspace(a).findCurrent();
                    ((EditText)
                                    workspace(a)
                                            .requestView
                                            .findBar()
                                            .findViewById(R.id.message_find_query))
                            .setText("00000000");
                });
        await(() -> read(a -> counter(workspace(a).requestView.findBar()).equals("1/1")));
        scenario.onActivity(
                a -> {
                    assertArrayEquals(
                            body, Session.get(a).repeaterTabs().selected().original.body());
                    workspace(a).requestView.findBar().close();
                });
    }

    private void click(String label) throws Exception {
        long until = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < until) {
            var ui = InstrumentationRegistry.getInstrumentation().getUiAutomation();
            var root = ui.getRootInActiveWindow();
            if (root != null)
                for (var item : root.findAccessibilityNodeInfosByText(label))
                    if (label.contentEquals(item.getText())) {
                        android.graphics.Rect bounds = new android.graphics.Rect();
                        item.getBoundsInScreen(bounds);
                        if (bounds.isEmpty()) continue;
                        long now = android.os.SystemClock.uptimeMillis();
                        var down =
                                MotionEvent.obtain(
                                        now,
                                        now,
                                        MotionEvent.ACTION_DOWN,
                                        bounds.centerX(),
                                        bounds.centerY(),
                                        0);
                        var up =
                                MotionEvent.obtain(
                                        now,
                                        now + 60,
                                        MotionEvent.ACTION_UP,
                                        bounds.centerX(),
                                        bounds.centerY(),
                                        0);
                        down.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                        up.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                        try {
                            ui.injectInputEvent(down, true);
                            ui.injectInputEvent(up, true);
                        } finally {
                            down.recycle();
                            up.recycle();
                        }
                        return;
                    }
            Thread.sleep(40);
        }
        fail("Missing " + label);
    }

    @Test
    public void virtualizedDraftSearchScrollsToTheEndWithoutEditingIt() throws Exception {
        repeater();
        String draft =
                "POST / HTTP/1.1\nHost: example.test\nContent-Type: text/plain\n\n"
                        + "line without match\n".repeat(12000)
                        + "end needle";
        scenario.onActivity(a -> ((EditText) a.findViewById(R.id.repeater_raw)).setText(draft));
        await(() -> read(a -> a.findViewById(R.id.repeater_editable_list).isShown()));
        scenario.onActivity(
                a -> {
                    workspace(a).findCurrent();
                    ((EditText)
                                    workspace(a)
                                            .requestView
                                            .findBar()
                                            .findViewById(R.id.message_find_query))
                            .setText("needle");
                });
        await(() -> read(a -> counter(workspace(a).requestView.findBar()).equals("1/1")));
        await(
                () ->
                        read(
                                a ->
                                        ((LinearLayoutManager)
                                                                ((RecyclerView)
                                                                                a.findViewById(
                                                                                        R.id
                                                                                                .repeater_editable_list))
                                                                        .getLayoutManager())
                                                        .findFirstVisibleItemPosition()
                                                > 20));
        scenario.onActivity(
                a -> {
                    assertEquals(
                            draft,
                            ((EditText) a.findViewById(R.id.repeater_raw)).getText().toString());
                    workspace(a).requestView.findBar().close();
                });
    }
}

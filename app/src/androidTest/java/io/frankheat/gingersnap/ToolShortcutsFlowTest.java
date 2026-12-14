package io.frankheat.gingersnap;

import android.content.Context;
import android.graphics.Rect;
import android.view.*;
import android.widget.*;
import androidx.recyclerview.widget.*;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static org.junit.Assert.*;

@android.annotation.TargetApi(29)
@androidx.test.filters.SdkSuppress(minSdkVersion = 29)
public class ToolShortcutsFlowTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;
    private Session session;
    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();

    @Before
    public void setup() throws Exception {
        session = Session.get(context);
        Response response =
                new Response(
                        200,
                        "OK",
                        List.of(new Header("Content-Type", "text/plain")),
                        ("response line\n".repeat(12000)).getBytes(StandardCharsets.UTF_8));
        Response small = new Response(200, "OK", List.of(), new byte[0]);
        for (int i = 0; i < 160; i++)
            session.exchange(
                    new ProxyEngine.Exchange(
                            "shortcut-" + i,
                            i,
                            "Browser",
                            new Request(
                                    "POST",
                                    java.net.URI.create("https://api.example.test/items/" + i),
                                    List.of(new Header("Content-Type", "application/octet-stream")),
                                    new byte[] {0, 1, (byte) 255, 42}),
                            i == 159 ? response : small,
                            "Completed",
                            12,
                            ""));
        session.flush().get(15, TimeUnit.SECONDS);
        scenario = ActivityScenario.launch(MainActivity.class);
        tool(ToolLayout.Tool.HISTORY);
        await(
                () ->
                        read(
                                a ->
                                        ((RecyclerView) a.findViewById(R.id.history_list))
                                                        .getChildCount()
                                                > 0));
        Thread.sleep(300);
    }

    @After
    public void cleanup() {
        if (scenario != null) scenario.close();
    }

    private <T> T read(Function<MainActivity, T> function) {
        AtomicReference<T> result = new AtomicReference<>();
        scenario.onActivity(a -> result.set(function.apply(a)));
        return result.get();
    }

    private void await(BooleanSupplier condition) throws Exception {
        long end = System.currentTimeMillis() + 10000;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < end) Thread.sleep(30);
        assertTrue(condition.getAsBoolean());
    }

    private void tool(ToolLayout.Tool tool) {
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_tools);
                    TabLayout tabs = a.findViewById(R.id.tool_tabs);
                    for (int i = 0; i < tabs.getTabCount(); i++)
                        if (tabs.getTabAt(i).getTag() == tool && tabs.getSelectedTabPosition() != i)
                            tabs.getTabAt(i).select();
                });
    }

    private Rect bounds(View view) {
        Rect r = new Rect();
        assertTrue(view.getGlobalVisibleRect(r));
        int[] point = new int[2];
        view.getLocationOnScreen(point);
        return new Rect(
                point[0], point[1], point[0] + view.getWidth(), point[1] + view.getHeight());
    }

    private Rect first() {
        return read(a -> bounds(((RecyclerView) a.findViewById(R.id.history_list)).getChildAt(0)));
    }

    private void input(long down, int action, float x, float y) {
        MotionEvent event =
                MotionEvent.obtain(down, android.os.SystemClock.uptimeMillis(), action, x, y, 0);
        event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        InstrumentationRegistry.getInstrumentation()
                .getUiAutomation()
                .injectInputEvent(event, true);
        event.recycle();
    }

    private void swipe(float x, float y, float endX, float endY) throws Exception {
        long down = android.os.SystemClock.uptimeMillis();
        input(down, MotionEvent.ACTION_DOWN, x, y);
        for (int i = 1; i <= 12; i++) {
            input(down, MotionEvent.ACTION_MOVE, x + (endX - x) * i / 12, y + (endY - y) * i / 12);
            Thread.sleep(20);
        }
        input(down, MotionEvent.ACTION_UP, endX, endY);
        Thread.sleep(500);
    }

    private void tap(float x, float y) {
        long down = android.os.SystemClock.uptimeMillis();
        input(down, MotionEvent.ACTION_DOWN, x, y);
        input(down, MotionEvent.ACTION_UP, x, y);
    }

    private android.app.Dialog details(MainActivity a) {
        try {
            return (android.app.Dialog) a.exchangeDetails();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private void undo() {
        scenario.onActivity(
                a -> {
                    View action = a.findViewById(com.google.android.material.R.id.snackbar_action);
                    assertNotNull("Undo remains available", action);
                    action.performClick();
                });
    }

    private void screenshot(String name) throws Exception {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        var bitmap =
                InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (var out =
                new java.io.FileOutputStream(new java.io.File(context.getCacheDir(), name))) {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
        } finally {
            bitmap.recycle();
        }
    }

    @Test
    public void shortRevealSendsBinaryRequestOnceAndUndoPreservesHistoryAndPreviousDraft()
            throws Exception {
        scenario.onActivity(
                a ->
                        ((EditText) a.findViewById(R.id.repeater_raw))
                                .setText("GET /kept HTTP/1.1\nHost: example.test\n\n"));
        String previous = session.repeaterTabs().selected().id;
        int count = session.repeaterTabs().entries().size();
        Rect r = first();
        float density = context.getResources().getDisplayMetrics().density;
        swipe(r.left + 16 * density, r.exactCenterY(), r.left + 126 * density, r.exactCenterY());
        assertEquals(count, session.repeaterTabs().entries().size());
        assertTrue(
                read(
                        a ->
                                ((ViewGroup)
                                                        ((RecyclerView)
                                                                        a.findViewById(
                                                                                R.id.history_list))
                                                                .getChildAt(0))
                                                .getChildAt(1)
                                                .getTranslationX()
                                        > 100 * density));
        screenshot("history-swipe-reveal.png");
        tap(r.left + 60 * density, r.exactCenterY());
        await(() -> session.repeaterTabs().entries().size() == count + 1);
        assertArrayEquals(
                new byte[] {0, 1, (byte) 255, 42},
                session.repeaterTabs().selected().original.body());
        assertEquals(160, session.historySnapshot().total());
        assertEquals(
                "GET /kept HTTP/1.1\nHost: example.test\n\n",
                session.repeaterTabs().find(previous).raw);
        scenario.onActivity(
                a ->
                        assertEquals(
                                ToolLayout.Tool.HISTORY,
                                ((TabLayout) a.findViewById(R.id.tool_tabs))
                                        .getTabAt(
                                                ((TabLayout) a.findViewById(R.id.tool_tabs))
                                                        .getSelectedTabPosition())
                                        .getTag()));
        undo();
        assertEquals(count, session.repeaterTabs().entries().size());
        assertEquals(previous, session.repeaterTabs().selected().id);
        assertEquals(160, session.historySnapshot().total());
    }

    @Test
    public void longSwipeImportsWithoutNavigationAndUndoDoesNotDeleteAnEditedTab()
            throws Exception {
        int count = session.repeaterTabs().entries().size();
        Rect r = first();
        float density = context.getResources().getDisplayMetrics().density;
        swipe(r.left + 16 * density, r.exactCenterY(), r.right - 12 * density, r.exactCenterY());
        await(() -> session.repeaterTabs().entries().size() == count + 1);
        String imported = session.repeaterTabs().selected().id;
        tool(ToolLayout.Tool.REPEATER);
        await(() -> read(a -> a.findViewById(R.id.repeater_raw) != null));
        scenario.onActivity(
                a ->
                        ((EditText) a.findViewById(R.id.repeater_raw))
                                .setText("GET /edited HTTP/1.1\nHost: example.test\n\n"));
        undo();
        assertNotNull(session.repeaterTabs().find(imported));
        assertTrue(session.repeaterTabs().find(imported).raw.contains("/edited"));
        assertEquals(160, session.historySnapshot().total());
    }

    @Test
    public void verticalScrollDoesNotImportAndReselectingHistoryReturnsToTop() throws Exception {
        Rect r = first();
        int count = session.repeaterTabs().entries().size();
        swipe(r.exactCenterX(), r.bottom - 8, r.exactCenterX(), r.top + 8);
        assertEquals(count, session.repeaterTabs().entries().size());
        scenario.onActivity(
                a -> ((RecyclerView) a.findViewById(R.id.history_list)).scrollToPosition(70));
        await(
                () ->
                        read(
                                a ->
                                        ((LinearLayoutManager)
                                                                ((RecyclerView)
                                                                                a.findViewById(
                                                                                        R.id
                                                                                                .history_list))
                                                                        .getLayoutManager())
                                                        .findFirstVisibleItemPosition()
                                                > 0));
        scenario.onActivity(
                a -> {
                    TabLayout tabs = a.findViewById(R.id.tool_tabs);
                    tabs.getTabAt(tabs.getSelectedTabPosition()).view.performClick();
                });
        await(
                () ->
                        read(
                                a ->
                                        ((LinearLayoutManager)
                                                                ((RecyclerView)
                                                                                a.findViewById(
                                                                                        R.id
                                                                                                .history_list))
                                                                        .getLayoutManager())
                                                        .findFirstVisibleItemPosition()
                                                == 0));
        assertEquals(count, session.repeaterTabs().entries().size());
        scenario.onActivity(
                a -> ((RecyclerView) a.findViewById(R.id.history_list)).scrollToPosition(70));
        await(
                () ->
                        read(
                                a ->
                                        ((LinearLayoutManager)
                                                                ((RecyclerView)
                                                                                a.findViewById(
                                                                                        R.id
                                                                                                .history_list))
                                                                        .getLayoutManager())
                                                        .findFirstVisibleItemPosition()
                                                > 0));
        scenario.onActivity(
                a -> {
                    View rail = a.findViewById(R.id.navigation_rail);
                    a.findViewById(rail.isShown() ? R.id.rail_tools : R.id.nav_tools)
                            .performClick();
                });
        await(
                () ->
                        read(
                                a ->
                                        ((LinearLayoutManager)
                                                                ((RecyclerView)
                                                                                a.findViewById(
                                                                                        R.id
                                                                                                .history_list))
                                                                        .getLayoutManager())
                                                        .findFirstVisibleItemPosition()
                                                == 0));
    }

    @Test
    public void messageSelectorSwipesAndReselectScrollsWithoutChangingDraftOrCaret()
            throws Exception {
        tool(ToolLayout.Tool.REPEATER);
        String raw = "POST /kept HTTP/1.1\nHost: example.test\n\n" + "request line\n".repeat(1000);
        scenario.onActivity(a -> ((EditText) a.findViewById(R.id.repeater_raw)).setText(raw));
        if (read(a -> a.findViewById(R.id.repeater_tabs).isShown())) {
            Rect r = read(a -> bounds(a.findViewById(R.id.repeater_tabs)));
            swipe(
                    r.right - r.width() * .2f,
                    r.exactCenterY(),
                    r.left + r.width() * .2f,
                    r.exactCenterY());
            await(
                    () ->
                            read(
                                    a ->
                                            ((TabLayout) a.findViewById(R.id.repeater_tabs))
                                                            .getSelectedTabPosition()
                                                    == 1));
            swipe(
                    r.left + r.width() * .2f,
                    r.exactCenterY(),
                    r.right - r.width() * .2f,
                    r.exactCenterY());
            await(
                    () ->
                            read(
                                    a ->
                                            ((TabLayout) a.findViewById(R.id.repeater_tabs))
                                                            .getSelectedTabPosition()
                                                    == 0));
        }
        scenario.onActivity(
                a -> {
                    EditText editor = a.findViewById(R.id.repeater_raw);
                    editor.setSelection(12);
                });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(200);
        scenario.onActivity(a -> a.findViewById(R.id.repeater_raw).scrollTo(0, 400));
        assertTrue(read(a -> a.findViewById(R.id.repeater_raw).getScrollY() > 0));
        scenario.onActivity(
                a -> {
                    TabLayout tabs = a.findViewById(R.id.tool_tabs);
                    tabs.getTabAt(tabs.getSelectedTabPosition()).view.performClick();
                });
        await(() -> read(a -> a.findViewById(R.id.repeater_raw).getScrollY() == 0));
        scenario.onActivity(
                a -> {
                    EditText editor = a.findViewById(R.id.repeater_raw);
                    assertEquals(raw, editor.getText().toString());
                    assertEquals(12, editor.getSelectionStart());
                });
    }

    private TextView text(View view, String label) {
        if (!view.isShown()) return null;
        if (view instanceof TextView t && label.contentEquals(t.getText())) return t;
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) {
                var found = text(group.getChildAt(i), label);
                if (found != null) return found;
            }
        return null;
    }

    @Test
    public void toolsLongPressChoosesDirectlyFromBrowserAndHonorsVisibility() throws Exception {
        scenario.onActivity(
                a ->
                        ((BottomNavigationView) a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_browser));
        Thread.sleep(200);
        scenario.onActivity(
                a -> {
                    View navigation =
                            a.findViewById(R.id.navigation_rail).isShown()
                                    ? a.findViewById(R.id.rail_tools)
                                    : a.findViewById(R.id.nav_tools);
                    assertTrue(navigation.performLongClick());
                    assertEquals(
                            R.id.nav_browser,
                            ((BottomNavigationView) a.findViewById(R.id.navigation))
                                    .getSelectedItemId());
                });
        Thread.sleep(300);
        screenshot("tools-quick-menu.png");
        Rect r =
                read(
                        a -> {
                            for (View root :
                                    android.view.inspector.WindowInspector.getGlobalWindowViews()) {
                                var item = text(root, "Repeater");
                                if (item != null) return bounds(item);
                            }
                            throw new AssertionError("Quick menu has Repeater");
                        });
        tap(r.exactCenterX(), r.exactCenterY());
        await(() -> read(a -> a.findViewById(R.id.repeater_raw).isShown()));
        new AppSettings(context)
                .setToolLayout(
                        new ToolLayout(
                                List.of(
                                        ToolLayout.Tool.INTRUDER,
                                        ToolLayout.Tool.HISTORY,
                                        ToolLayout.Tool.INTERCEPT,
                                        ToolLayout.Tool.REPEATER),
                                Set.of(
                                        ToolLayout.Tool.HISTORY,
                                        ToolLayout.Tool.INTERCEPT,
                                        ToolLayout.Tool.INTRUDER)));
        scenario.recreate();
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_browser);
                    View item =
                            a.findViewById(R.id.navigation_rail).isShown()
                                    ? a.findViewById(R.id.rail_tools)
                                    : a.findViewById(R.id.nav_tools);
                    item.performLongClick();
                });
        Thread.sleep(250);
        scenario.onActivity(
                a -> {
                    for (View root : android.view.inspector.WindowInspector.getGlobalWindowViews())
                        assertNull("Hidden tools stay hidden", text(root, "Repeater"));
                });
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
    }

    @Test
    public void historyDetailUsesSameSelectorAndReselectScrollsResponseOnly() throws Exception {
        scenario.onActivity(
                a ->
                        ((RecyclerView) a.findViewById(R.id.history_list))
                                .getChildAt(0)
                                .performClick());
        await(() -> read(a -> details(a) != null && details(a).isShowing()));
        if (read(a -> details(a).findViewById(R.id.exchange_tabs).isShown())) {
            Rect r = read(a -> bounds(details(a).findViewById(R.id.exchange_tabs)));
            swipe(
                    r.right - r.width() * .2f,
                    r.exactCenterY(),
                    r.left + r.width() * .2f,
                    r.exactCenterY());
            await(
                    () ->
                            read(
                                    a ->
                                            ((TabLayout)
                                                                    details(a)
                                                                            .findViewById(
                                                                                    R.id
                                                                                            .exchange_tabs))
                                                            .getSelectedTabPosition()
                                                    == 1));
        }
        await(
                () ->
                        read(
                                a ->
                                        ((RecyclerView)
                                                                details(a)
                                                                        .findViewById(
                                                                                R.id
                                                                                        .exchange_response_message_list))
                                                        .getAdapter()
                                                        .getItemCount()
                                                > 4));
        scenario.onActivity(
                a -> {
                    RecyclerView list =
                            details(a).findViewById(R.id.exchange_response_message_list);
                    list.scrollToPosition(3);
                });
        await(
                () ->
                        read(
                                a ->
                                        ((LinearLayoutManager)
                                                                ((RecyclerView)
                                                                                details(a)
                                                                                        .findViewById(
                                                                                                R.id
                                                                                                        .exchange_response_message_list))
                                                                        .getLayoutManager())
                                                        .findFirstVisibleItemPosition()
                                                == 3));
        scenario.onActivity(
                a -> {
                    var d = details(a);
                    TabLayout tabs = d.findViewById(R.id.exchange_tabs);
                    if (tabs.isShown()) tabs.getTabAt(1).view.performClick();
                    else
                        ((ViewGroup) d.findViewById(R.id.exchange_response_pane))
                                .getChildAt(0)
                                .performClick();
                });
        await(
                () ->
                        read(
                                a ->
                                        ((LinearLayoutManager)
                                                                ((RecyclerView)
                                                                                details(a)
                                                                                        .findViewById(
                                                                                                R.id
                                                                                                        .exchange_response_message_list))
                                                                        .getLayoutManager())
                                                        .findFirstVisibleItemPosition()
                                                == 0));
    }
}

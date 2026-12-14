package io.frankheat.gingersnap;

import android.graphics.*;
import android.view.*;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import org.junit.runner.RunWith;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.*;
import static io.frankheat.gingersnap.ToolLayout.Tool;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class QuickToolsListFlowTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> activity;
    private long down;
    private PointF origin;
    private Integer originalOrientation;

    @Before
    public void setup() throws Exception {
        activity = ActivityScenario.launch(MainActivity.class);
        activity.onActivity(
                a ->
                        ((BottomNavigationView) a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_browser));
        // ActivityScenario's outgoing EmptyActivity can still obscure the first touch.
        await(() -> read(a -> a.hasWindowFocus() && a.getWindow().getDecorView().isLaidOut()));
        InstrumentationRegistry.getInstrumentation().getUiAutomation().waitForIdle(400, 6000);
    }

    @After
    public void cleanup() {
        if (activity != null) {
            if (originalOrientation != null)
                activity.onActivity(a -> a.setRequestedOrientation(originalOrientation));
            activity.close();
        }
    }

    private <T> T read(Function<MainActivity, T> action) {
        var result = new AtomicReference<T>();
        activity.onActivity(a -> result.set(action.apply(a)));
        return result.get();
    }

    private QuickToolsListView list(MainActivity a) {
        return a.getWindow().getDecorView().findViewById(R.id.tools_quick_list);
    }

    private Tool selected(MainActivity a) {
        TabLayout tabs = a.findViewById(R.id.tool_tabs);
        return (Tool) tabs.getTabAt(tabs.getSelectedTabPosition()).getTag();
    }

    private void await(BooleanSupplier ready) throws Exception {
        long until = System.currentTimeMillis() + 6000;
        while (System.currentTimeMillis() < until) {
            if (ready.getAsBoolean()) return;
            Thread.sleep(30);
        }
        assertTrue("Tool list did not settle", ready.getAsBoolean());
    }

    private void event(int action, PointF point) {
        var event =
                MotionEvent.obtain(
                        down, android.os.SystemClock.uptimeMillis(), action, point.x, point.y, 0);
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

    private void hold() throws Exception {
        origin =
                read(
                        a -> {
                            View anchor =
                                    a.findViewById(
                                            a.findViewById(R.id.navigation_rail).isShown()
                                                    ? R.id.rail_tools
                                                    : R.id.nav_tools);
                            Rect bounds = new Rect();
                            assertTrue(anchor.getLocalVisibleRect(bounds));
                            int[] screen = new int[2];
                            anchor.getLocationOnScreen(screen);
                            return new PointF(
                                    bounds.exactCenterX() + screen[0],
                                    bounds.exactCenterY() + screen[1]);
                        });
        down = android.os.SystemClock.uptimeMillis();
        event(MotionEvent.ACTION_DOWN, origin);
        try {
            await(() -> read(a -> list(a) != null && list(a).getWidth() > 0));
        } catch (AssertionError error) {
            screenshot("tools-list-failed.png");
            throw new AssertionError(
                    read(
                            a -> {
                                View item =
                                        a.findViewById(
                                                a.findViewById(R.id.navigation_rail).isShown()
                                                        ? R.id.rail_tools
                                                        : R.id.nav_tools);
                                return "Long clickable="
                                        + item.isLongClickable()
                                        + " origin="
                                        + origin
                                        + " size="
                                        + a.getWindow().getDecorView().getWidth()
                                        + "x"
                                        + a.getWindow().getDecorView().getHeight();
                            }),
                    error);
        }
        Thread.sleep(300);
    }

    private PointF target(Tool tool) {
        return read(
                a -> {
                    var view = list(a);
                    PointF point = view.target(tool);
                    assertNotNull(point);
                    int[] location = new int[2];
                    view.getLocationOnScreen(location);
                    return new PointF(point.x + location[0], point.y + location[1]);
                });
    }

    private void move(PointF end) throws Exception {
        for (int i = 1; i <= 8; i++) {
            event(
                    MotionEvent.ACTION_MOVE,
                    new PointF(
                            origin.x + (end.x - origin.x) * i / 8,
                            origin.y + (end.y - origin.y) * i / 8));
            Thread.sleep(18);
        }
    }

    private void screenshot(String name) throws Exception {
        var image = InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (var out =
                new java.io.FileOutputStream(
                        new java.io.File(
                                InstrumentationRegistry.getInstrumentation()
                                        .getTargetContext()
                                        .getCacheDir(),
                                name))) {
            image.compress(Bitmap.CompressFormat.PNG, 100, out);
        } finally {
            image.recycle();
        }
    }

    @Test
    public void continuousDragHighlightsWithoutNavigatingAndReleaseOpensOnlyTheChosenTool()
            throws Exception {
        hold();
        PointF repeater = target(Tool.REPEATER);
        move(repeater);
        activity.onActivity(
                a -> {
                    assertEquals(
                            R.id.nav_browser,
                            ((BottomNavigationView) a.findViewById(R.id.navigation))
                                    .getSelectedItemId());
                    assertEquals(list(a).tools().indexOf(Tool.REPEATER), list(a).selectedIndex());
                });
        PointF intruder = target(Tool.INTRUDER);
        move(intruder);
        activity.onActivity(
                a ->
                        assertEquals(
                                R.id.nav_browser,
                                ((BottomNavigationView) a.findViewById(R.id.navigation))
                                        .getSelectedItemId()));
        screenshot("tools-list-selected.png");
        event(MotionEvent.ACTION_UP, intruder);
        await(() -> read(a -> list(a) == null && selected(a) == Tool.INTRUDER));
        activity.onActivity(
                a ->
                        assertEquals(
                                R.id.nav_tools,
                                ((BottomNavigationView) a.findViewById(R.id.navigation))
                                        .getSelectedItemId()));
    }

    @Test
    public void returningToToolsAndCancellingTheGestureKeepTheCurrentScreen() throws Exception {
        hold();
        move(target(Tool.REPEATER));
        move(origin);
        event(MotionEvent.ACTION_UP, origin);
        await(() -> read(a -> list(a) == null));
        activity.onActivity(
                a ->
                        assertEquals(
                                R.id.nav_browser,
                                ((BottomNavigationView) a.findViewById(R.id.navigation))
                                        .getSelectedItemId()));
        hold();
        move(target(Tool.HISTORY));
        event(MotionEvent.ACTION_CANCEL, origin);
        await(() -> read(a -> list(a) == null));
        activity.onActivity(
                a ->
                        assertEquals(
                                R.id.nav_browser,
                                ((BottomNavigationView) a.findViewById(R.id.navigation))
                                        .getSelectedItemId()));
        hold();
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        event(MotionEvent.ACTION_UP, origin);
        await(() -> read(a -> list(a) == null));
        activity.onActivity(
                a ->
                        assertEquals(
                                R.id.nav_browser,
                                ((BottomNavigationView) a.findViewById(R.id.navigation))
                                        .getSelectedItemId()));
    }

    @Test
    public void listUsesOnlyVisibleToolsInTheirConfiguredOrder() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        new AppSettings(context)
                .setToolLayout(
                        new ToolLayout(
                                List.of(
                                        Tool.INTRUDER,
                                        Tool.INTERCEPT,
                                        Tool.HISTORY,
                                        Tool.REPEATER,
                                        Tool.SITEMAP),
                                Set.of(Tool.HISTORY, Tool.INTERCEPT, Tool.INTRUDER)));
        activity.recreate();
        hold();
        activity.onActivity(
                a ->
                        assertEquals(
                                List.of(Tool.INTRUDER, Tool.INTERCEPT, Tool.HISTORY),
                                list(a).tools()));
        event(MotionEvent.ACTION_UP, origin);
    }

    @Test
    public void landscapeRailOpensTheListBesideNavigation() throws Exception {
        originalOrientation = read(a -> a.getRequestedOrientation());
        activity.onActivity(
                a ->
                        a.setRequestedOrientation(
                                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE));
        await(
                () ->
                        read(
                                a ->
                                        a.getResources().getConfiguration().orientation
                                                        == android.content.res.Configuration
                                                                .ORIENTATION_LANDSCAPE
                                                && a.findViewById(R.id.navigation_rail).isShown()));
        Thread.sleep(250);
        hold();
        activity.onActivity(a -> assertTrue(list(a).rail()));
        PointF target = target(Tool.REPEATER);
        move(target);
        screenshot("tools-list-rail.png");
        event(MotionEvent.ACTION_UP, target);
        await(() -> read(a -> list(a) == null && selected(a) == Tool.REPEATER));
    }

    @Test
    public void shortLandscapeAutoScrollsToTheLastToolWithoutReleasing() throws Exception {
        new AppSettings(InstrumentationRegistry.getInstrumentation().getTargetContext())
                .setToolLayout(ToolLayout.defaults());
        activity.recreate();
        originalOrientation = read(a -> a.getRequestedOrientation());
        activity.onActivity(
                a ->
                        a.setRequestedOrientation(
                                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE));
        await(
                () ->
                        read(
                                a ->
                                        a.getResources().getConfiguration().orientation
                                                        == android.content.res.Configuration
                                                                .ORIENTATION_LANDSCAPE
                                                && a.findViewById(R.id.navigation_rail).isShown()));
        Thread.sleep(250);
        hold();
        PointF edge =
                read(
                        a -> {
                            try {
                                var view = list(a);
                                var field = QuickToolsListView.class.getDeclaredField("geometry");
                                field.setAccessible(true);
                                var g = (QuickToolsListGeometry) field.get(view);
                                assertTrue(g.maxScroll() > 0);
                                int[] location = new int[2];
                                view.getLocationOnScreen(location);
                                return new PointF(
                                        location[0] + g.centerX(),
                                        location[1]
                                                + g.top
                                                + g.height
                                                - g.padding
                                                - 3
                                                        * view.getResources()
                                                                .getDisplayMetrics()
                                                                .density);
                            } catch (ReflectiveOperationException e) {
                                throw new AssertionError(e);
                            }
                        });
        move(edge);
        await(
                () ->
                        read(
                                a ->
                                        list(a) != null
                                                && list(a).selectedIndex()
                                                        == list(a).tools().indexOf(Tool.NOTES)));
        Thread.sleep(350);
        screenshot("tools-list-scrolled.png");
        event(MotionEvent.ACTION_UP, edge);
        await(() -> read(a -> list(a) == null && selected(a) == Tool.NOTES));
    }

    @Test
    public void aSecondFingerCancelsWithoutOpeningAnyTool() throws Exception {
        hold();
        move(target(Tool.REPEATER));
        var first = new MotionEvent.PointerProperties();
        first.id = 0;
        first.toolType = MotionEvent.TOOL_TYPE_FINGER;
        var second = new MotionEvent.PointerProperties();
        second.id = 1;
        second.toolType = MotionEvent.TOOL_TYPE_FINGER;
        var a = new MotionEvent.PointerCoords();
        a.x = origin.x;
        a.y = origin.y;
        var b = new MotionEvent.PointerCoords();
        b.x = origin.x + 20;
        b.y = origin.y - 20;
        var pointer =
                MotionEvent.obtain(
                        down,
                        android.os.SystemClock.uptimeMillis(),
                        MotionEvent.ACTION_POINTER_DOWN
                                | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
                        2,
                        new MotionEvent.PointerProperties[] {first, second},
                        new MotionEvent.PointerCoords[] {a, b},
                        0,
                        0,
                        1,
                        1,
                        0,
                        0,
                        InputDevice.SOURCE_TOUCHSCREEN,
                        0);
        try {
            assertTrue(
                    InstrumentationRegistry.getInstrumentation()
                            .getUiAutomation()
                            .injectInputEvent(pointer, true));
        } finally {
            pointer.recycle();
        }
        event(MotionEvent.ACTION_CANCEL, origin);
        await(() -> read(activity -> list(activity) == null));
        activity.onActivity(
                activity ->
                        assertEquals(
                                R.id.nav_browser,
                                ((BottomNavigationView) activity.findViewById(R.id.navigation))
                                        .getSelectedItemId()));
    }

    @Test
    public void ordinaryTapKeepsItsNavigationBehavior() throws Exception {
        origin =
                read(
                        a -> {
                            View anchor =
                                    a.findViewById(
                                            a.findViewById(R.id.navigation_rail).isShown()
                                                    ? R.id.rail_tools
                                                    : R.id.nav_tools);
                            Rect bounds = new Rect();
                            assertTrue(anchor.getLocalVisibleRect(bounds));
                            int[] screen = new int[2];
                            anchor.getLocationOnScreen(screen);
                            return new PointF(
                                    bounds.exactCenterX() + screen[0],
                                    bounds.exactCenterY() + screen[1]);
                        });
        down = android.os.SystemClock.uptimeMillis();
        event(MotionEvent.ACTION_DOWN, origin);
        event(MotionEvent.ACTION_UP, origin);
        await(
                () ->
                        read(
                                a ->
                                        ((BottomNavigationView) a.findViewById(R.id.navigation))
                                                        .getSelectedItemId()
                                                == R.id.nav_tools));
        activity.onActivity(a -> assertNull(list(a)));
    }
}

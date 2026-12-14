package io.frankheat.gingersnap;

import android.content.Context;
import android.view.*;
import android.widget.EditText;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import org.junit.runner.RunWith;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static io.frankheat.gingersnap.ToolLayout.Tool.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class ToolTabsSettingsFlowTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;
    private AppSettings prefs;

    @Before
    public void setup() {
        prefs = new AppSettings(context());
        scenario = ActivityScenario.launch(MainActivity.class);
    }

    @After
    public void cleanup() {
        if (scenario != null) scenario.close();
    }

    private Context context() {
        return InstrumentationRegistry.getInstrumentation().getTargetContext();
    }

    private TabLayout tabs(MainActivity a) {
        return a.findViewById(R.id.tool_tabs);
    }

    private List<ToolLayout.Tool> order(MainActivity a) {
        List<ToolLayout.Tool> out = new ArrayList<>();
        for (int i = 0; i < tabs(a).getTabCount(); i++)
            out.add((ToolLayout.Tool) tabs(a).getTabAt(i).getTag());
        return out;
    }

    private ToolLayout.Tool selected(MainActivity a) {
        return (ToolLayout.Tool) tabs(a).getTabAt(tabs(a).getSelectedTabPosition()).getTag();
    }

    private void select(MainActivity a, ToolLayout.Tool tool) {
        ((BottomNavigationView) a.findViewById(R.id.navigation)).setSelectedItemId(R.id.nav_tools);
        for (int i = 0; i < tabs(a).getTabCount(); i++)
            if (tabs(a).getTabAt(i).getTag() == tool) {
                tabs(a).getTabAt(i).select();
                return;
            }
        throw new AssertionError("Missing tool " + tool);
    }

    private void settings() {
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_settings);
                    SettingsView view = a.findViewById(R.id.settings_screen);
                    if (!view.toolTabsOpen()) {
                        if (view.appearanceOpen() || view.projectInfoOpen())
                            a.getOnBackPressedDispatcher().onBackPressed();
                        SettingsTestNavigation.click(a, R.id.settings_tool_tabs);
                    }
                });
    }

    private MaterialCheckBox check(MainActivity a, ToolLayout.Tool tool) {
        return a.findViewById(R.id.tool_tabs_settings)
                .findViewWithTag("tool-visible:" + tool.name());
    }

    private void touch(long start, int action, float x, float y) {
        MotionEvent event =
                MotionEvent.obtain(start, android.os.SystemClock.uptimeMillis(), action, x, y, 0);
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

    @Test
    public void nativeDragPersistsOrderWithoutChangingTheSelectedToolOrItsPage() throws Exception {
        settings();
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(250);
        float[] point = new float[3];
        scenario.onActivity(
                a -> {
                    android.graphics.Rect source = new android.graphics.Rect(),
                            target = new android.graphics.Rect();
                    assertTrue(
                            a.findViewById(R.id.tool_tabs_settings)
                                    .findViewWithTag("tool-drag:HISTORY")
                                    .getGlobalVisibleRect(source));
                    assertTrue(
                            a.findViewById(R.id.tool_tabs_settings)
                                    .findViewWithTag("tool-drag:REPEATER")
                                    .getGlobalVisibleRect(target));
                    point[0] = source.exactCenterX();
                    point[1] = source.exactCenterY();
                    point[2] = target.exactCenterY() + 10;
                });
        long down = android.os.SystemClock.uptimeMillis();
        touch(down, MotionEvent.ACTION_DOWN, point[0], point[1]);
        Thread.sleep(120);
        for (int i = 1; i <= 16; i++) {
            touch(
                    down,
                    MotionEvent.ACTION_MOVE,
                    point[0],
                    point[1] + (point[2] - point[1]) * i / 16);
            Thread.sleep(40);
        }
        touch(down, MotionEvent.ACTION_UP, point[0], point[2]);
        Thread.sleep(500);
        assertEquals(
                List.of(INTERCEPT, REPEATER, HISTORY, INTRUDER, SITEMAP, RULES, NOTES),
                prefs.toolLayout().order());
        scenario.onActivity(
                a -> {
                    assertEquals(prefs.toolLayout().shown(), order(a));
                    assertEquals(HISTORY, selected(a));
                    select(a, INTERCEPT);
                    assertTrue(a.findViewById(R.id.intercept_switch).isShown());
                });
        scenario.recreate();
        scenario.onActivity(
                a -> {
                    assertEquals(
                            List.of(INTERCEPT, REPEATER, HISTORY, INTRUDER, SITEMAP, RULES, NOTES),
                            order(a));
                    assertEquals(INTERCEPT, selected(a));
                });
        settings();
        scenario.onActivity(
                a -> {
                    assertTrue(
                            ((SettingsView) a.findViewById(R.id.settings_screen)).toolTabsOpen());
                    a.findViewById(R.id.tool_tabs_reset).performClick();
                    assertEquals(ToolLayout.defaults(), prefs.toolLayout());
                    assertEquals(INTERCEPT, selected(a));
                });
    }

    @Test
    public void labelTogglesVisibilityAndHoldingARowStillReorders() throws Exception {
        settings();
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(250);
        scenario.onActivity(
                a -> {
                    ViewGroup row =
                            a.findViewById(R.id.tool_tabs_settings)
                                    .findViewWithTag("tool-row:REPEATER");
                    View label = ((ViewGroup) row.getChildAt(0)).getChildAt(1);
                    label.performClick();
                    assertFalse(prefs.toolLayout().visible().contains(REPEATER));
                    label.performClick();
                    assertTrue(prefs.toolLayout().visible().contains(REPEATER));
                });
        float[] point = new float[3];
        scenario.onActivity(
                a -> {
                    ViewGroup first =
                            a.findViewById(R.id.tool_tabs_settings)
                                    .findViewWithTag("tool-row:HISTORY");
                    View title = ((ViewGroup) first.getChildAt(0)).getChildAt(1);
                    android.graphics.Rect from = new android.graphics.Rect(),
                            to = new android.graphics.Rect();
                    assertTrue(title.getGlobalVisibleRect(from));
                    assertTrue(
                            a.findViewById(R.id.tool_tabs_settings)
                                    .findViewWithTag("tool-row:REPEATER")
                                    .getGlobalVisibleRect(to));
                    point[0] = from.exactCenterX();
                    point[1] = from.exactCenterY();
                    point[2] = to.exactCenterY() + 10;
                });
        long down = android.os.SystemClock.uptimeMillis();
        touch(down, MotionEvent.ACTION_DOWN, point[0], point[1]);
        Thread.sleep(ViewConfiguration.getLongPressTimeout() + 200);
        for (int i = 1; i <= 16; i++) {
            touch(
                    down,
                    MotionEvent.ACTION_MOVE,
                    point[0],
                    point[1] + (point[2] - point[1]) * i / 16);
            Thread.sleep(35);
        }
        touch(down, MotionEvent.ACTION_UP, point[0], point[2]);
        Thread.sleep(500);
        assertEquals(
                List.of(INTERCEPT, REPEATER, HISTORY, INTRUDER, SITEMAP, RULES, NOTES),
                prefs.toolLayout().order());
    }

    @android.annotation.TargetApi(29)
    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test
    public void hidingRepeaterKeepsDraftsAndSendRevealsItWithoutChangingThePreference()
            throws Exception {
        String draft = "POST /kept-tool-draft HTTP/1.1\nHost: example.test\n\nkeep-me";
        scenario.onActivity(
                a -> {
                    select(a, REPEATER);
                    ((EditText) a.findViewById(R.id.repeater_raw)).setText(draft);
                });
        settings();
        scenario.onActivity(
                a -> {
                    assertFalse(check(a, HISTORY).isEnabled());
                    assertFalse(check(a, INTERCEPT).isEnabled());
                    assertTrue(check(a, HISTORY).isChecked());
                    assertTrue(check(a, INTERCEPT).isChecked());
                    check(a, REPEATER).performClick();
                    assertEquals(
                            List.of(HISTORY, INTERCEPT, INTRUDER, SITEMAP, RULES, NOTES), order(a));
                    assertEquals(HISTORY, selected(a));
                    assertEquals(
                            draft,
                            ((EditText) a.findViewById(R.id.repeater_raw)).getText().toString());
                });
        scenario.recreate();
        scenario.onActivity(
                a ->
                        assertEquals(
                                List.of(HISTORY, INTERCEPT, INTRUDER, SITEMAP, RULES, NOTES),
                                order(a)));
        Session session = Session.get(context());
        var request =
                new Request(
                        "GET",
                        java.net.URI.create("https://tools.example/from-history"),
                        List.of(),
                        new byte[0]);
        session.exchange(
                new ProxyEngine.Exchange(
                        "tools-send",
                        1,
                        "Browser",
                        request,
                        new Response(200, "OK", List.of(), new byte[0]),
                        "Completed",
                        1,
                        ""));
        session.flush().get(10, TimeUnit.SECONDS);
        scenario.onActivity(a -> select(a, HISTORY));
        Thread.sleep(350);
        scenario.onActivity(
                a ->
                        ((RecyclerView) a.findViewById(R.id.history_list))
                                .getChildAt(0)
                                .performClick());
        Thread.sleep(300);
        scenario.onActivity(
                a -> {
                    View dialog =
                            android.view.inspector.WindowInspector.getGlobalWindowViews().stream()
                                    .filter(
                                            v ->
                                                    v.findViewById(R.id.exchange_send_repeater)
                                                            != null)
                                    .findFirst()
                                    .orElseThrow();
                    dialog.findViewById(R.id.exchange_send_repeater).performClick();
                    assertEquals(REPEATER, selected(a));
                    assertTrue(order(a).contains(REPEATER));
                    assertFalse(prefs.toolLayout().visible().contains(REPEATER));
                    assertEquals(2, session.repeaterTabs().entries().size());
                    assertTrue(
                            session.repeaterTabs().entries().stream()
                                    .anyMatch(t -> t.raw.equals(draft)));
                });
        scenario.recreate();
        scenario.onActivity(
                a -> {
                    assertEquals(REPEATER, selected(a));
                    assertFalse(prefs.toolLayout().visible().contains(REPEATER));
                    assertTrue(
                            ((EditText) a.findViewById(R.id.repeater_raw))
                                    .getText()
                                    .toString()
                                    .contains("/from-history"));
                });
    }

    @Test
    public void preferencesRepairUnknownDuplicateOrMissingToolsAndKeepRequiredToolsVisible() {
        String name = "tool-preferences-" + UUID.randomUUID();
        try {
            var settings = new AppSettings(context(), name);
            assertEquals(ToolLayout.defaults(), settings.toolLayout());
            var chosen = ToolLayout.defaults().move(REPEATER, 0).visibility(REPEATER, false);
            settings.setToolLayout(chosen);
            assertEquals(chosen, new AppSettings(context(), name).toolLayout());
            context()
                    .getSharedPreferences(name, 0)
                    .edit()
                    .putString("tools_order", "REPEATER,HISTORY,REPEATER,REMOVED")
                    .putStringSet("tools_visible", Set.of("REMOVED"))
                    .commit();
            assertEquals(
                    List.of(REPEATER, HISTORY, INTERCEPT, INTRUDER, SITEMAP, RULES, NOTES),
                    settings.toolLayout().order());
            assertEquals(
                    Set.of(HISTORY, INTERCEPT, INTRUDER, SITEMAP, RULES, NOTES),
                    settings.toolLayout().visible());
        } finally {
            context().deleteSharedPreferences(name);
        }
    }
}

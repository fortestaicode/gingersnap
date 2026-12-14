package io.frankheat.gingersnap;

import android.graphics.Rect;
import android.view.*;
import android.widget.*;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.filters.SdkSuppress;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.tabs.TabLayout;
import com.google.android.material.chip.Chip;
import org.junit.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;

@SdkSuppress(minSdkVersion = 29)
@android.annotation.TargetApi(29)
public class HistoryControlsFlowTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;
    private Session session;

    @Before
    public void setup() throws Exception {
        session = Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        for (int i = 0; i < 3; i++)
            session.exchange(
                    new ProxyEngine.Exchange(
                            "filter-ui-" + i,
                            i,
                            "Browser",
                            new Request(
                                    "GET",
                                    java.net.URI.create("https://example.test/item-" + i + ".json"),
                                    List.of(),
                                    new byte[0]),
                            new Response(
                                    i == 0 ? 404 : 200,
                                    "OK",
                                    List.of(),
                                    ("Body-Needle-" + i)
                                            .getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                            "Completed",
                            1,
                            ""));
        session.flush().get(10, TimeUnit.SECONDS);
        scenario = ActivityScenario.launch(MainActivity.class);
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_tools);
                    ((TabLayout) a.findViewById(R.id.tool_tabs)).getTabAt(0).select();
                });
        settled();
    }

    @After
    public void cleanup() {
        if (scenario != null) scenario.close();
    }

    private void settled() throws Exception {
        long end = System.currentTimeMillis() + 10000;
        do {
            Thread.sleep(50);
            if (!session.historySnapshot().loading()) return;
        } while (System.currentTimeMillis() < end);
        fail("History did not settle");
    }

    private View dialog(int button) {
        return android.view.inspector.WindowInspector.getGlobalWindowViews().stream()
                .filter(v -> v.findViewById(button) != null)
                .findFirst()
                .orElseThrow();
    }

    private android.widget.TextView findText(View view, String text) {
        if (view instanceof TextView t && t.getText().toString().equals(text)) return t;
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) {
                var found = findText(group.getChildAt(i), text);
                if (found != null) return found;
            }
        return null;
    }

    private void menu(String label) throws Exception {
        scenario.onActivity(a -> a.findViewById(R.id.history_options).performClick());
        tapText(label);
    }

    private void tapText(String label) throws Exception {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(350);
        Rect rect = new Rect();
        scenario.onActivity(
                a -> {
                    for (View root :
                            android.view.inspector.WindowInspector.getGlobalWindowViews()) {
                        var item = findText(root, label);
                        if (item != null && item.isShown()) {
                            int[] point = new int[2];
                            item.getLocationOnScreen(point);
                            rect.set(
                                    point[0],
                                    point[1],
                                    point[0] + item.getWidth(),
                                    point[1] + item.getHeight());
                            return;
                        }
                    }
                    throw new AssertionError("Missing option " + label);
                });
        var automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        long now = android.os.SystemClock.uptimeMillis();
        for (int action : new int[] {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event =
                    MotionEvent.obtain(
                            now,
                            android.os.SystemClock.uptimeMillis(),
                            action,
                            rect.exactCenterX(),
                            rect.exactCenterY(),
                            0);
            event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            automation.injectInputEvent(event, true);
            event.recycle();
        }
        Thread.sleep(300);
    }

    @Test
    public void sortMenuAppliesNumericIdAscendingAndSurvivesRecreation() throws Exception {
        menu("Sort by: Date");
        tapText("ID");
        settled();
        assertEquals(HistoryQuery.Sort.ID, session.historySnapshot().query().sort);
        assertFalse(session.historySnapshot().query().ascending);
        assertEquals("filter-ui-2", session.historySnapshot().items().get(0).id());
        scenario.onActivity(
                a -> {
                    var bar =
                            (ViewGroup)
                                    ((ViewGroup) a.findViewById(R.id.history_query_bar))
                                            .getChildAt(0);
                    assertTrue(bar.getChildAt(0).performClick());
                });
        tapText("Order: Descending");
        settled();
        assertEquals(HistoryQuery.Sort.ID, session.historySnapshot().query().sort);
        assertTrue(session.historySnapshot().query().ascending);
        assertEquals("filter-ui-0", session.historySnapshot().items().get(0).id());
        scenario.recreate();
        settled();
        assertEquals(HistoryQuery.Sort.ID, session.historySnapshot().query().sort);
        assertTrue(session.historySnapshot().query().ascending);
    }

    @Test
    public void filtersAndBodySearchComposeAndPersist() throws Exception {
        scenario.onActivity(a -> a.findViewById(R.id.history_filters).performClick());
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        scenario.onActivity(
                a -> {
                    View root = dialog(R.id.history_filter_apply);
                    ((Chip) root.findViewWithTag("status:2")).setChecked(true);
                    ((Chip) root.findViewWithTag("location:request")).setChecked(false);
                    ((Chip) root.findViewWithTag("location:headers")).setChecked(false);
                    ((Chip) root.findViewWithTag("filter:case")).setChecked(true);
                    root.findViewById(R.id.history_filter_apply).performClick();
                    ((EditText) a.findViewById(R.id.history_filter)).setText("Body*?");
                });
        settled();
        assertEquals(2, session.historySnapshot().total());
        assertEquals(Set.of(3), session.historySnapshot().query().parts);
        assertTrue(session.historySnapshot().query().caseSensitive);
        scenario.recreate();
        settled();
        assertEquals(Set.of(2), session.historySnapshot().query().statusClasses);
        assertTrue(session.historySnapshot().query().caseSensitive);
    }

    @Test
    public void clearingFiltersKeepsTheScreenOpenAndDoesNotRestoreOldCriteriaOnApply()
            throws Exception {
        HistoryQuery initial =
                new HistoryQuery.Builder()
                        .host("absent.test")
                        .statusClasses(Set.of(2))
                        .sources(Set.of("Repeater"))
                        .extensions(Set.of("js"), Set.of("css"))
                        .inScope(true)
                        .searchOptions(true, true, Set.of(3))
                        .order(HistoryQuery.Sort.ID, true)
                        .build();
        session.queryHistory(initial);
        settled();
        assertEquals("absent.test", session.historySnapshot().query().host);
        scenario.onActivity(
                a -> new HistoryControls(a, initial, session::queryHistory, () -> {}).show());
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        scenario.onActivity(
                a -> {
                    View root = dialog(R.id.history_filter_apply);
                    findText(root, a.getString(R.string.ux_clear_filters)).performClick();
                    assertTrue("Clear filters closed the filter screen", root.isShown());
                    assertFalse(((Chip) root.findViewWithTag("status:2")).isChecked());
                    assertFalse(((Chip) root.findViewWithTag("source:Repeater")).isChecked());
                    assertFalse(((Chip) root.findViewWithTag("filter:case")).isChecked());
                    assertFalse(((Chip) root.findViewWithTag("filter:negative")).isChecked());
                    assertFalse(
                            ((com.google.android.material.materialswitch.MaterialSwitch)
                                            root.findViewWithTag("filter:scope"))
                                    .isChecked());
                    assertEquals(
                            "",
                            ((EditText) root.findViewWithTag("filter:show")).getText().toString());
                    assertEquals(
                            "",
                            ((EditText) root.findViewWithTag("filter:hide")).getText().toString());
                    for (String part : List.of("request", "response", "headers", "body"))
                        assertTrue(((Chip) root.findViewWithTag("location:" + part)).isChecked());
                });
        settled();
        assertEquals(3, session.historySnapshot().total());
        assertEquals(HistoryQuery.Sort.ID, session.historySnapshot().query().sort);
        assertTrue(session.historySnapshot().query().ascending);
        scenario.onActivity(
                a -> {
                    View root = dialog(R.id.history_filter_apply);
                    assertTrue(root.isShown());
                    ((Chip) root.findViewWithTag("status:4")).setChecked(true);
                    root.findViewById(R.id.history_filter_apply).performClick();
                });
        settled();
        assertEquals(1, session.historySnapshot().total());
        assertEquals("", session.historySnapshot().query().host);
        assertEquals(Set.of(4), session.historySnapshot().query().statusClasses);
    }
}

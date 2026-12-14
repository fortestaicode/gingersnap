package io.frankheat.gingersnap;

import android.view.View;
import android.widget.ScrollView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import org.junit.*;
import static org.junit.Assert.*;

public class SettingsScrollFlowTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;

    @Before
    public void setup() {
        scenario = ActivityScenario.launch(MainActivity.class);
        scenario.onActivity(
                a ->
                        ((BottomNavigationView) a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_settings));
    }

    @After
    public void cleanup() {
        if (scenario != null) scenario.close();
    }

    private void enter(int id) throws Exception {
        scenario.onActivity(
                a -> {
                    SettingsView settings = a.findViewById(R.id.settings_screen);
                    while (settings.goBack()) {}
                    settings.scrollTo(0, 100000);
                });
        Thread.sleep(200);
        scenario.onActivity(a -> a.findViewById(id).performClick());
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(400);
    }

    private void atTop(String page) {
        scenario.onActivity(
                a -> {
                    ScrollView settings = a.findViewById(R.id.settings_screen);
                    View focus = settings.findFocus();
                    assertEquals(
                            page
                                    + " scrolled to "
                                    + settings.getScrollY()
                                    + "; focus="
                                    + (focus == null
                                            ? "none"
                                            : focus.getClass().getSimpleName()
                                                    + " #"
                                                    + focus.getId()),
                            0,
                            settings.getScrollY());
                });
    }

    @Test
    public void enteringEditorFromScrolledOverviewStartsAtTheTop() throws Exception {
        enter(R.id.settings_editor);
        atTop("Editor");
    }

    @Test
    public void otherSettingsPagesAlsoOpenAtTheTop() throws Exception {
        for (int id :
                new int[] {
                    R.id.settings_capture,
                    R.id.settings_network,
                    R.id.settings_appearance_entry,
                    R.id.settings_tool_tabs,
                    R.id.settings_app_lock_entry,
                    R.id.settings_category_proxy,
                    R.id.settings_project_info
                }) {
            enter(id);
            atTop(Integer.toString(id));
        }
    }

    @Test
    public void returningFromEditorToOverviewStartsAtTheTop() throws Exception {
        enter(R.id.settings_editor);
        scenario.onActivity(
                a -> {
                    ScrollView settings = a.findViewById(R.id.settings_screen);
                    settings.scrollTo(0, 100000);
                });
        Thread.sleep(150);
        scenario.onActivity(a -> a.getOnBackPressedDispatcher().onBackPressed());
        Thread.sleep(350);
        atTop("Settings overview");
    }

    @Test
    public void switchingWhileOverviewIsStillScrollingDoesNotMoveTheNewPage() throws Exception {
        scenario.onActivity(
                a -> {
                    SettingsView settings = a.findViewById(R.id.settings_screen);
                    settings.smoothScrollTo(0, 100000);
                });
        Thread.sleep(60);
        scenario.onActivity(a -> a.findViewById(R.id.settings_editor).performClick());
        Thread.sleep(500);
        atTop("Editor after smooth scroll");
    }

    @Test
    public void overviewDoesNotRepeatTheProjectName() {
        scenario.onActivity(
                a -> {
                    String name = Session.get(a).project().name();
                    assertFalse(contains(a.findViewById(R.id.settings_screen), name));
                });
    }

    private boolean contains(View view, String text) {
        if (view instanceof android.widget.TextView label && text.contentEquals(label.getText()))
            return true;
        if (view instanceof android.view.ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++)
                if (contains(group.getChildAt(i), text)) return true;
        return false;
    }

    @Test
    public void recreationPreservesTheCurrentEditorScrollPosition() throws Exception {
        enter(R.id.settings_editor);
        scenario.onActivity(
                a -> ((ScrollView) a.findViewById(R.id.settings_screen)).scrollTo(0, 500));
        Thread.sleep(200);
        var saved = new java.util.concurrent.atomic.AtomicInteger();
        scenario.onActivity(
                a -> saved.set(((ScrollView) a.findViewById(R.id.settings_screen)).getScrollY()));
        assertTrue(saved.get() > 0);
        scenario.recreate();
        Thread.sleep(500);
        scenario.onActivity(
                a ->
                        assertEquals(
                                "Recreation lost the current position",
                                saved.get(),
                                ((ScrollView) a.findViewById(R.id.settings_screen)).getScrollY()));
    }
}

package io.frankheat.gingersnap;

import android.widget.EditText;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import org.junit.runner.RunWith;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class EditorStateReliabilityTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();

    private void repeater(MainActivity a) {
        ((BottomNavigationView) a.findViewById(R.id.navigation)).setSelectedItemId(R.id.nav_tools);
        TabLayout tabs = a.findViewById(R.id.tool_tabs);
        for (int i = 0; i < tabs.getTabCount(); i++)
            if (tabs.getTabAt(i).getTag() == ToolLayout.Tool.REPEATER) tabs.getTabAt(i).select();
    }

    @Test
    public void restoringDraftRetainsBothSelectionEndpoints() {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a -> {
                        repeater(a);
                        var workspace = RepeaterUi.workspace(a);
                        EditText raw = a.findViewById(R.id.repeater_raw);
                        workspace.setDraft("GET / HTTP/1.1\nHost: example.test\n\n");
                        raw.setSelection(4, 9);
                        var saved = workspace.state();
                        workspace.setDraft("GET /other HTTP/1.1\nHost: example.test\n\n");
                        workspace.restoreState(saved);
                        assertEquals(4, raw.getSelectionStart());
                        assertEquals(
                                "Selection must not collapse on restoring a request",
                                9,
                                raw.getSelectionEnd());
                    });
        }
    }

    @Test
    public void switchingRepeaterTabsRetainsTheSelectedText() throws Exception {
        var context =
                androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
                        .getTargetContext();
        var model = Session.get(context).repeaterTabs();
        String first = model.add(null).id, second = model.add(null).id;
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a -> {
                        repeater(a);
                        ((EditText) a.findViewById(R.id.repeater_raw)).setSelection(0, 3);
                    });
            RepeaterUi.select(scenario, first);
            RepeaterUi.select(scenario, second);
            scenario.onActivity(
                    a -> {
                        EditText raw = a.findViewById(R.id.repeater_raw);
                        assertEquals(0, raw.getSelectionStart());
                        assertEquals(3, raw.getSelectionEnd());
                    });
        }
    }

    @Test
    public void queuedScrollRestoreCannotMoveTheNextDraft() throws Exception {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            AtomicReference<EditText> field = new AtomicReference<>();
            scenario.onActivity(
                    a -> {
                        repeater(a);
                        var workspace = RepeaterUi.workspace(a);
                        EditText raw = a.findViewById(R.id.repeater_raw);
                        field.set(raw);
                        workspace.setDraft(
                                "GET / HTTP/1.1\nHost: example.test\n\n" + "line\n".repeat(500));
                        raw.scrollTo(0, 700);
                        var saved = workspace.state();
                        raw.scrollTo(0, 0);
                        workspace.restoreState(saved);
                        workspace.setDraft(
                                "GET /next HTTP/1.1\nHost: example.test\n\n"
                                        + "other\n".repeat(500));
                        raw.scrollTo(0, 0);
                    });
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
                    .waitForIdleSync();
            scenario.onActivity(
                    a ->
                            assertEquals(
                                    "Old asynchronous scroll must not affect a newly loaded draft",
                                    0,
                                    field.get().getScrollY()));
        }
    }
}

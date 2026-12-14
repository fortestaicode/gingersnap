package io.frankheat.gingersnap;

import android.view.*;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import org.junit.runner.RunWith;
import java.util.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class EditorNavigationFlowTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();

    private void noExpansion() throws Exception {
        long end = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < end) {
            var root =
                    InstrumentationRegistry.getInstrumentation()
                            .getUiAutomation()
                            .getRootInActiveWindow();
            if (root != null && !root.findAccessibilityNodeInfosByText("View mode:").isEmpty()) {
                assertTrue(root.findAccessibilityNodeInfosByText("Expand editor").isEmpty());
                assertTrue(root.findAccessibilityNodeInfosByText("Collapse editor").isEmpty());
                return;
            }
            Thread.sleep(40);
        }
        fail("The editor menu did not appear");
    }

    private void back() throws Exception {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(250);
    }

    @Test
    public void toolMenusKeepNavigationAndOnlyExposeReadingActions() throws Exception {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            for (var tool :
                    new ToolLayout.Tool[] {ToolLayout.Tool.INTERCEPT, ToolLayout.Tool.REPEATER}) {
                scenario.onActivity(
                        a -> {
                            ((BottomNavigationView) a.findViewById(R.id.navigation))
                                    .setSelectedItemId(R.id.nav_tools);
                            TabLayout tabs = a.findViewById(R.id.tool_tabs);
                            for (int i = 0; i < tabs.getTabCount(); i++)
                                if (tabs.getTabAt(i).getTag() == tool) tabs.getTabAt(i).select();
                        });
                RepeaterUi.options(
                        scenario,
                        tool == ToolLayout.Tool.INTERCEPT
                                ? R.id.intercept_editor_options
                                : R.id.repeater_tab_options);
                noExpansion();
                back();
                scenario.onActivity(
                        a -> {
                            assertTrue(a.findViewById(R.id.tool_tabs).isShown());
                            assertTrue(a.findViewById(R.id.navigation).isShown());
                        });
            }
            RepeaterUi.mode(scenario, "Raw");
            scenario.recreate();
            scenario.onActivity(
                    a -> {
                        assertTrue(a.findViewById(R.id.tool_tabs).isShown());
                        assertTrue(a.findViewById(R.id.navigation).isShown());
                        assertEquals(
                                HttpMessageDocument.Mode.RAW,
                                RepeaterUi.workspace(a).currentMode());
                    });
        }
    }

    @Test
    public void historyBackClosesTheDetailWithoutAnIntermediateEditorMode() throws Exception {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            var dialog = new java.util.concurrent.atomic.AtomicReference<ExchangeDetailsDialog>();
            scenario.onActivity(
                    a -> {
                        var request =
                                new HttpCodec.Request(
                                        "GET",
                                        java.net.URI.create("https://example.test/"),
                                        List.of(),
                                        new byte[0]);
                        var response = new HttpCodec.Response(200, "OK", List.of(), new byte[0]);
                        var details =
                                new ExchangeDetailsDialog(
                                        a,
                                        new ProxyEngine.Exchange(
                                                "navigation",
                                                1,
                                                "Browser",
                                                request,
                                                response,
                                                "Completed",
                                                1,
                                                ""),
                                        Map.of());
                        dialog.set(details);
                        details.show();
                    });
            RepeaterUi.options(scenario, R.id.exchange_send_to);
            noExpansion();
            back();
            scenario.onActivity(a -> assertTrue(dialog.get().isShowing()));
            back();
            scenario.onActivity(a -> assertFalse(dialog.get().isShowing()));
        }
    }
}

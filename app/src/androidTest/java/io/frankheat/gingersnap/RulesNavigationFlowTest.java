package io.frankheat.gingersnap;

import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import java.util.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.ToolLayout.Tool.*;

public class RulesNavigationFlowTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> activity;

    @After
    public void cleanup() {
        if (activity != null) activity.close();
    }

    @Test
    public void rulesIsARealToolAndProjectSettingsContainOnlyProjectInformation() throws Exception {
        activity = ActivityScenario.launch(MainActivity.class);
        activity.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_tools);
                    TabLayout tabs = a.findViewById(R.id.tool_tabs);
                    for (int i = 0; i < tabs.getTabCount(); i++)
                        if (tabs.getTabAt(i).getTag() == RULES) tabs.getTabAt(i).select();
                    assertTrue(a.findViewById(R.id.rules_screen).isShown());
                    assertTrue(a.findViewById(R.id.rules_scope).isShown());
                    assertTrue(a.findViewById(R.id.rules_match_replace).isShown());
                });
        activity.recreate();
        activity.onActivity(
                a -> {
                    TabLayout tabs = a.findViewById(R.id.tool_tabs);
                    assertEquals(RULES, tabs.getTabAt(tabs.getSelectedTabPosition()).getTag());
                    assertTrue(a.findViewById(R.id.rules_screen).isShown());
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_settings);
                    SettingsTestNavigation.click(a, R.id.settings_project_info);
                    assertTrue(a.findViewById(R.id.project_info_screen).isShown());
                });
    }

    @Test
    public void rulesCanBeHiddenFromTheToolSettingsAndEnabledAgain() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var settings = new AppSettings(context);
        activity = ActivityScenario.launch(MainActivity.class);
        activity.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_tools);
                    TabLayout tabs = a.findViewById(R.id.tool_tabs);
                    for (int i = 0; i < tabs.getTabCount(); i++)
                        if (tabs.getTabAt(i).getTag() == RULES) tabs.getTabAt(i).select();
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_settings);
                    SettingsTestNavigation.click(a, R.id.settings_tool_tabs);
                });
        long until = System.currentTimeMillis() + 4000;
        java.util.concurrent.atomic.AtomicBoolean ready =
                new java.util.concurrent.atomic.AtomicBoolean();
        while (!ready.get() && System.currentTimeMillis() < until) {
            activity.onActivity(
                    a ->
                            ready.set(
                                    a.findViewById(R.id.tool_tabs_settings)
                                                    .findViewWithTag("tool-visible:RULES")
                                            != null));
            if (!ready.get()) Thread.sleep(20);
        }
        assertTrue(ready.get());
        activity.onActivity(
                a -> {
                    TabLayout tabs = a.findViewById(R.id.tool_tabs);
                    a.findViewById(R.id.tool_tabs_settings)
                            .findViewWithTag("tool-visible:RULES")
                            .performClick();
                    assertFalse(settings.toolLayout().visible().contains(RULES));
                    assertEquals(HISTORY, tabs.getTabAt(tabs.getSelectedTabPosition()).getTag());
                    for (int i = 0; i < tabs.getTabCount(); i++)
                        assertNotEquals(RULES, tabs.getTabAt(i).getTag());
                    a.findViewById(R.id.tool_tabs_settings)
                            .findViewWithTag("tool-visible:RULES")
                            .performClick();
                    assertTrue(settings.toolLayout().visible().contains(RULES));
                });
        activity.recreate();
        activity.onActivity(
                a -> {
                    TabLayout tabs = a.findViewById(R.id.tool_tabs);
                    boolean found = false;
                    for (int i = 0; i < tabs.getTabCount(); i++)
                        found |= tabs.getTabAt(i).getTag() == RULES;
                    assertTrue(found);
                });
    }

    @Test
    public void existingLayoutsGainNewToolsAndAnExplicitHideAndOrderArePreserved() {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String name = "rules-layout-" + UUID.randomUUID();
        try {
            var preferences = context.getSharedPreferences(name, 0);
            preferences
                    .edit()
                    .putString("tools_order", "REPEATER,HISTORY,INTERCEPT,INTRUDER,SITEMAP")
                    .putStringSet("tools_visible", Set.of("HISTORY", "INTERCEPT", "REPEATER"))
                    .commit();
            var settings = new AppSettings(context, name);
            assertEquals(
                    List.of(REPEATER, HISTORY, INTERCEPT, INTRUDER, SITEMAP, RULES, NOTES),
                    settings.toolLayout().order());
            assertEquals(
                    Set.of(HISTORY, INTERCEPT, REPEATER, RULES, NOTES),
                    settings.toolLayout().visible());
            settings.setToolLayout(settings.toolLayout().move(RULES, 0).visibility(RULES, false));
            assertEquals(RULES, new AppSettings(context, name).toolLayout().order().get(0));
            assertFalse(new AppSettings(context, name).toolLayout().visible().contains(RULES));
        } finally {
            context.deleteSharedPreferences(name);
        }
    }
}

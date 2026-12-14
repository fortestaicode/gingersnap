package io.frankheat.gingersnap;

import android.view.View;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class MenuAppearanceFlowTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();

    private void capture(String file) throws Exception {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(500);
        var image = InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (var output =
                new FileOutputStream(
                        new File(
                                InstrumentationRegistry.getInstrumentation()
                                        .getTargetContext()
                                        .getCacheDir(),
                                file))) {
            image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output);
        } finally {
            image.recycle();
        }
    }

    @Test
    public void roundedMenusAndSubmenusRemainUsableInBothThemes() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var settings = new AppSettings(context);
        int original = settings.themeMode();
        try {
            for (int mode :
                    new int[] {AppCompatDelegate.MODE_NIGHT_NO, AppCompatDelegate.MODE_NIGHT_YES}) {
                settings.setThemeMode(mode);
                InstrumentationRegistry.getInstrumentation()
                        .runOnMainSync(() -> AppCompatDelegate.setDefaultNightMode(mode));
                try (var scenario = ActivityScenario.launch(MainActivity.class)) {
                    scenario.onActivity(
                            a -> {
                                ((BottomNavigationView) a.findViewById(R.id.navigation))
                                        .setSelectedItemId(R.id.nav_tools);
                                var tabs = (TabLayout) a.findViewById(R.id.tool_tabs);
                                for (int i = 0; i < tabs.getTabCount(); i++)
                                    if (tabs.getTabAt(i).getTag() == ToolLayout.Tool.REPEATER)
                                        tabs.getTabAt(i).select();
                            });
                    Thread.sleep(350);
                    RepeaterUi.options(scenario);
                    capture(
                            "menu-rounded-"
                                    + (mode == AppCompatDelegate.MODE_NIGHT_YES ? "dark" : "light")
                                    + ".png");
                    RepeaterUi.clickPrefix("View mode: ");
                    capture(
                            "menu-rounded-submenu-"
                                    + (mode == AppCompatDelegate.MODE_NIGHT_YES ? "dark" : "light")
                                    + ".png");
                    RepeaterUi.click("Hex");
                    scenario.onActivity(
                            a -> {
                                assertEquals(
                                        HttpMessageDocument.Mode.HEX,
                                        RepeaterUi.workspace(a).currentMode());
                                assertTrue(a.findViewById(R.id.repeater_tab_options).isShown());
                            });
                    RepeaterUi.mode(scenario, "Pretty");
                }
            }
        } finally {
            settings.setThemeMode(original);
            InstrumentationRegistry.getInstrumentation()
                    .runOnMainSync(() -> AppCompatDelegate.setDefaultNightMode(original));
        }
    }
}

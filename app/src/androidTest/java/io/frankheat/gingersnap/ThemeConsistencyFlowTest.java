package io.frankheat.gingersnap;

import android.app.UiModeManager;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.view.*;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.graphics.ColorUtils;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.color.MaterialColors;
import org.junit.*;
import org.junit.runner.RunWith;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;

/** Tests actual vector pixels and themed surfaces, including real System night-mode changes. */
@android.annotation.TargetApi(29)
@androidx.test.filters.SdkSuppress(minSdkVersion = 29)
@RunWith(AndroidJUnit4.class)
public class ThemeConsistencyFlowTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();

    private int color(Context c, int attr) {
        return MaterialColors.getColor(c, attr, "test theme");
    }

    private MaterialToolbar toolbar(View view) {
        if (view instanceof MaterialToolbar t) return t;
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) {
                var found = toolbar(group.getChildAt(i));
                if (found != null) return found;
            }
        return null;
    }

    private void icon(Drawable icon, int background) {
        assertNotNull(icon);
        Bitmap bitmap = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888);
        android.graphics.Rect bounds = new android.graphics.Rect(icon.getBounds());
        icon.setBounds(0, 0, 48, 48);
        icon.draw(new Canvas(bitmap));
        double contrast = 0;
        boolean opaque = false;
        for (int y = 0; y < 48; y++)
            for (int x = 0; x < 48; x++) {
                int pixel = bitmap.getPixel(x, y);
                if (Color.alpha(pixel) >= 240) {
                    opaque = true;
                    contrast =
                            Math.max(
                                    contrast,
                                    ColorUtils.calculateContrast(
                                            ColorUtils.compositeColors(pixel, background),
                                            background));
                }
            }
        icon.setBounds(bounds);
        bitmap.recycle();
        assertTrue("Icon must have visible pixels", opaque);
        assertTrue("Icon contrast " + contrast, contrast >= 3);
    }

    private com.google.android.material.button.MaterialButton backButton(
            View view, String description) {
        if (view instanceof com.google.android.material.button.MaterialButton button
                && description.contentEquals(Objects.toString(button.getContentDescription(), "")))
            return button;
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) {
                var found = backButton(group.getChildAt(i), description);
                if (found != null) return found;
            }
        return null;
    }

    private void pairs(Context context) {
        int[][] pairs = {
            {
                com.google.android.material.R.attr.colorOnTertiaryContainer,
                com.google.android.material.R.attr.colorTertiaryContainer
            },
            {
                com.google.android.material.R.attr.colorOnSecondaryContainer,
                com.google.android.material.R.attr.colorSecondaryContainer
            },
            {
                com.google.android.material.R.attr.colorOnSurface,
                com.google.android.material.R.attr.colorSurface
            },
            {
                com.google.android.material.R.attr.colorOnSurfaceVariant,
                com.google.android.material.R.attr.colorSurfaceContainerLow
            },
            {
                com.google.android.material.R.attr.colorOnPrimary,
                androidx.appcompat.R.attr.colorPrimary
            },
            {
                com.google.android.material.R.attr.colorOnPrimaryContainer,
                com.google.android.material.R.attr.colorPrimaryContainer
            },
            {
                com.google.android.material.R.attr.colorOnSecondary,
                com.google.android.material.R.attr.colorSecondary
            },
            {com.google.android.material.R.attr.colorOnError, androidx.appcompat.R.attr.colorError},
            {
                com.google.android.material.R.attr.colorOnErrorContainer,
                com.google.android.material.R.attr.colorErrorContainer
            }
        };
        for (int[] pair : pairs) {
            double contrast =
                    ColorUtils.calculateContrast(color(context, pair[0]), color(context, pair[1]));
            assertTrue("Material color pair contrast " + contrast, contrast >= 4.5);
        }
    }

    private BrowserHub hub(MainActivity activity) throws Exception {
        var field = MainActivity.class.getDeclaredField("browserHub");
        field.setAccessible(true);
        return (BrowserHub) field.get(activity);
    }

    private android.app.Dialog dialog(BrowserHub hub) throws Exception {
        var field = BrowserHub.class.getDeclaredField("dialog");
        field.setAccessible(true);
        return (android.app.Dialog) field.get(hub);
    }

    private void inspect(MainActivity a) throws Exception {
        boolean dark =
                (a.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                        == Configuration.UI_MODE_NIGHT_YES;
        int surface = color(a, com.google.android.material.R.attr.colorSurface);
        pairs(a);
        var navigation = (BottomNavigationView) a.findViewById(R.id.navigation);
        int[] checked = {android.R.attr.state_enabled, android.R.attr.state_checked};
        int iconColor = navigation.getItemIconTintList().getColorForState(checked, 0),
                indicator = navigation.getItemActiveIndicatorColor().getDefaultColor();
        assertTrue(
                "Selected navigation icon contrast",
                ColorUtils.calculateContrast(iconColor, indicator) >= 3);
        int label = navigation.getItemTextColor().getColorForState(checked, 0);
        assertTrue(
                "Selected navigation label contrast",
                ColorUtils.calculateContrast(
                                label,
                                color(a, com.google.android.material.R.attr.colorSurfaceContainer))
                        >= 4.5);
        var workItem = new com.google.android.material.button.MaterialButton(a);
        ExpressiveUi.workItem(workItem, true);
        assertTrue(
                "Active work item text contrast",
                ColorUtils.calculateContrast(
                                workItem.getCurrentTextColor(),
                                workItem.getBackgroundTintList().getDefaultColor())
                        >= 4.5);
        assertEquals(
                !dark,
                androidx.core.view.WindowCompat.getInsetsController(
                                a.getWindow(), a.getWindow().getDecorView())
                        .isAppearanceLightStatusBars());
        assertEquals(
                !dark,
                androidx.core.view.WindowCompat.getInsetsController(
                                a.getWindow(), a.getWindow().getDecorView())
                        .isAppearanceLightNavigationBars());
        icon(toolbar(a.findViewById(R.id.settings_screen)).getNavigationIcon(), surface);
        MaterialToolbar fallback = new MaterialToolbar(a);
        fallback.setNavigationIcon(R.drawable.ic_back);
        icon(fallback.getNavigationIcon(), surface);
        var find =
                (com.google.android.material.button.MaterialButton)
                        a.findViewById(R.id.browser_find_next);
        var tint = find.getIconTint();
        assertNotNull(tint);
        assertTrue(
                Color.alpha(tint.getColorForState(new int[] {}, 0))
                        < Color.alpha(
                                tint.getColorForState(
                                        new int[] {android.R.attr.state_enabled}, 0)));
        var browser = hub(a);
        for (var screen :
                List.of(
                        BrowserHub.Screen.HISTORY,
                        BrowserHub.Screen.BOOKMARKS,
                        BrowserHub.Screen.DOWNLOADS,
                        BrowserHub.Screen.SETTINGS)) {
            browser.show(screen);
            MaterialToolbar heading = toolbar(dialog(browser).getWindow().getDecorView());
            assertNotNull(heading);
            icon(heading.getNavigationIcon(), surface);
            browser.dismiss();
        }
        var request = new Request("GET", uri("https://example.com/"), List.of(), new byte[0]);
        var exchange =
                new ProxyEngine.Exchange(
                        "theme-fixture",
                        1,
                        "Browser",
                        request,
                        new Response(200, "OK", List.of(), new byte[0]),
                        "Completed",
                        1,
                        "");
        var details = new ExchangeDetailsDialog(a, exchange, Map.of());
        try {
            details.show();
            var back =
                    backButton(
                            details.findViewById(R.id.exchange_toolbar),
                            a.getString(R.string.ui_back));
            assertNotNull(back);
            icon(back.getIcon(), surface);
        } finally {
            details.dismiss();
        }
    }

    private void waitMode(ActivityScenario<MainActivity> scenario, boolean dark) throws Exception {
        AtomicBoolean ready = new AtomicBoolean();
        long end = System.currentTimeMillis() + 6000;
        while (!ready.get() && System.currentTimeMillis() < end) {
            scenario.onActivity(
                    a ->
                            ready.set(
                                    ((a.getResources().getConfiguration().uiMode
                                                            & Configuration.UI_MODE_NIGHT_MASK)
                                                    == Configuration.UI_MODE_NIGHT_YES)
                                            == dark));
            Thread.sleep(50);
        }
        assertTrue("Theme applied", ready.get());
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    private void system(UiModeManager manager, int mode) {
        var automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        automation.adoptShellPermissionIdentity("android.permission.MODIFY_DAY_NIGHT_MODE");
        try {
            manager.setNightMode(mode);
        } finally {
            automation.dropShellPermissionIdentity();
        }
    }

    private void renderedWhite(ActivityScenario<MainActivity> scenario) throws Exception {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(250);
        int[] point = new int[2];
        scenario.onActivity(
                a -> {
                    View settings = a.findViewById(R.id.settings_screen);
                    settings.getLocationOnScreen(point);
                    point[0] += Math.round(4 * a.getResources().getDisplayMetrics().density);
                    point[1] += Math.round(4 * a.getResources().getDisplayMetrics().density);
                });
        Bitmap bitmap =
                InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try {
            assertEquals(
                    "White must remain white in the rendered frame, not just theme attributes",
                    Color.WHITE,
                    bitmap.getPixel(point[0], point[1]));
        } finally {
            bitmap.recycle();
        }
    }

    @Test
    public void whitePaletteOverridesADarkSystemIncludingScaledFontsAndRecreation()
            throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var settings = new AppSettings(context);
        int original = settings.themeMode(),
                percent = settings.uiFontPercent(),
                editor = settings.editorFontSize();
        UiModeManager manager = (UiModeManager) context.getSystemService(Context.UI_MODE_SERVICE);
        int originalSystem = manager.getNightMode();
        try {
            system(manager, UiModeManager.MODE_NIGHT_YES);
            for (int size : new int[] {100, 115}) {
                settings.setFontSizes(size, editor);
                settings.setThemeMode(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM);
                InstrumentationRegistry.getInstrumentation()
                        .runOnMainSync(
                                () ->
                                        AppCompatDelegate.setDefaultNightMode(
                                                AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM));
                try (var scenario = ActivityScenario.launch(MainActivity.class)) {
                    waitMode(scenario, true);
                    scenario.onActivity(
                            a -> {
                                ((BottomNavigationView) a.findViewById(R.id.navigation))
                                        .setSelectedItemId(R.id.nav_settings);
                                SettingsTestNavigation.click(a, R.id.settings_appearance_entry);
                                a.findViewById(R.id.theme_mode_light).performClick();
                            });
                    waitMode(scenario, false);
                    for (int i = 0; i < 2; i++) {
                        if (i > 0) {
                            scenario.recreate();
                            waitMode(scenario, false);
                        }
                        scenario.onActivity(
                                a -> {
                                    assertEquals(
                                            "White uses the light surface even when Android is dark",
                                            Color.WHITE,
                                            color(
                                                    a,
                                                    com.google.android.material.R.attr
                                                            .colorSurface));
                                    assertTrue(
                                            "White surface text stays dark",
                                            ColorUtils.calculateLuminance(
                                                            color(
                                                                    a,
                                                                    com.google.android.material.R
                                                                            .attr
                                                                            .colorOnSurface))
                                                    < .2);
                                    try {
                                        inspect(a);
                                    } catch (Exception e) {
                                        throw new RuntimeException(e);
                                    }
                                });
                        renderedWhite(scenario);
                    }
                }
            }
        } finally {
            system(manager, originalSystem);
            settings.setThemeMode(original);
            settings.setFontSizes(percent, editor);
            InstrumentationRegistry.getInstrumentation()
                    .runOnMainSync(() -> AppCompatDelegate.setDefaultNightMode(original));
        }
    }

    @Test
    public void navigationIconsAndControlsFollowWhiteDarkAndRealSystemChanges() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var settings = new AppSettings(context);
        int original = settings.themeMode();
        UiModeManager manager = (UiModeManager) context.getSystemService(Context.UI_MODE_SERVICE);
        int originalSystem = manager.getNightMode();
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a -> {
                        ((BottomNavigationView) a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_settings);
                        SettingsTestNavigation.click(a, R.id.settings_appearance_entry);
                        a.findViewById(R.id.theme_mode_dark).performClick();
                    });
            waitMode(scenario, true);
            scenario.onActivity(
                    a -> {
                        try {
                            inspect(a);
                        } catch (Exception e) {
                            throw new RuntimeException(e);
                        }
                    });
            scenario.onActivity(a -> a.findViewById(R.id.theme_mode_light).performClick());
            waitMode(scenario, false);
            scenario.onActivity(
                    a -> {
                        try {
                            inspect(a);
                        } catch (Exception e) {
                            throw new RuntimeException(e);
                        }
                    });
            scenario.onActivity(a -> a.findViewById(R.id.theme_mode_system).performClick());
            system(manager, UiModeManager.MODE_NIGHT_YES);
            waitMode(scenario, true);
            scenario.onActivity(
                    a -> {
                        try {
                            inspect(a);
                        } catch (Exception e) {
                            throw new RuntimeException(e);
                        }
                    });
            system(manager, UiModeManager.MODE_NIGHT_NO);
            waitMode(scenario, false);
            scenario.onActivity(
                    a -> {
                        try {
                            inspect(a);
                        } catch (Exception e) {
                            throw new RuntimeException(e);
                        }
                    });
        } finally {
            system(manager, originalSystem);
            settings.setThemeMode(original);
            InstrumentationRegistry.getInstrumentation()
                    .runOnMainSync(() -> AppCompatDelegate.setDefaultNightMode(original));
        }
    }
}

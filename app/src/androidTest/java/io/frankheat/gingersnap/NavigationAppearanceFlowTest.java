package io.frankheat.gingersnap;

import android.graphics.*;
import android.view.*;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.color.MaterialColors;
import org.junit.*;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
@androidx.test.filters.SdkSuppress(minSdkVersion = 29)
public class NavigationAppearanceFlowTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();

    @Test
    public void itemsAreCenteredAndSystemInsetSharesTheirSurfaceInBothThemes() throws Exception {
        var settings =
                new AppSettings(InstrumentationRegistry.getInstrumentation().getTargetContext());
        int original = settings.themeMode();
        try {
            for (int theme :
                    new int[] {AppCompatDelegate.MODE_NIGHT_NO, AppCompatDelegate.MODE_NIGHT_YES}) {
                settings.setThemeMode(theme);
                InstrumentationRegistry.getInstrumentation()
                        .runOnMainSync(() -> AppCompatDelegate.setDefaultNightMode(theme));
                try (var scenario = ActivityScenario.launch(MainActivity.class)) {
                    scenario.onActivity(
                            a ->
                                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                                            .setSelectedItemId(R.id.nav_tools));
                    Thread.sleep(600);
                    scenario.onActivity(
                            a -> {
                                View navigation = a.findViewById(R.id.navigation);
                                if (AdaptiveLayout.useRail(a)) {
                                    assertFalse(navigation.isShown());
                                    View rail = a.findViewById(R.id.navigation_rail);
                                    View tools = rail.findViewById(R.id.rail_tools);
                                    assertTrue(rail.isShown());
                                    assertTrue(tools.isSelected());
                                    Rect item = new Rect(), bounds = new Rect();
                                    assertTrue(rail.getGlobalVisibleRect(bounds));
                                    assertTrue(tools.getGlobalVisibleRect(item));
                                    assertEquals(
                                            bounds.exactCenterX(),
                                            item.exactCenterX(),
                                            2 * a.getResources().getDisplayMetrics().density);
                                    return;
                                }
                                assertEquals(
                                        "System insets were applied twice",
                                        0,
                                        navigation.getPaddingBottom());
                                View content =
                                        navigation
                                                .findViewById(R.id.nav_tools)
                                                .findViewById(
                                                        com.google.android.material.R.id
                                                                .navigation_bar_item_active_indicator_view);
                                assertTrue(content.isShown());
                                Rect bar = new Rect(), indicator = new Rect();
                                navigation.getGlobalVisibleRect(bar);
                                content.getGlobalVisibleRect(indicator);
                                assertEquals(
                                        "Selected item is not centered in its bar",
                                        bar.exactCenterY(),
                                        indicator.exactCenterY(),
                                        2 * a.getResources().getDisplayMetrics().density);
                                View root =
                                        ((android.view.ViewGroup)
                                                        a.findViewById(android.R.id.content))
                                                .getChildAt(0);
                                assertInset(
                                        root,
                                        MaterialColors.getColor(
                                                root,
                                                com.google.android.material.R.attr
                                                        .colorSurfaceContainer));
                                assertFalse(a.getWindow().isNavigationBarContrastEnforced());
                            });
                    capture("navigation-centered-" + theme + ".png");
                    if (AdaptiveLayout.useRail(
                            InstrumentationRegistry.getInstrumentation().getTargetContext()))
                        continue;
                    scenario.onActivity(
                            a ->
                                    ((ScrollChromeBar)
                                                    a.findViewById(R.id.navigation_scroll_chrome))
                                            .hidden(1));
                    Thread.sleep(300);
                    scenario.onActivity(
                            a -> {
                                View root =
                                        ((android.view.ViewGroup)
                                                        a.findViewById(android.R.id.content))
                                                .getChildAt(0);
                                assertInset(
                                        root,
                                        MaterialColors.getColor(
                                                root,
                                                com.google.android.material.R.attr.colorSurface));
                            });
                }
            }
        } finally {
            settings.setThemeMode(original);
            InstrumentationRegistry.getInstrumentation()
                    .runOnMainSync(() -> AppCompatDelegate.setDefaultNightMode(original));
        }
    }

    private void assertInset(View root, int color) {
        assertTrue(root.getPaddingBottom() > 0);
        Bitmap bitmap =
                Bitmap.createBitmap(root.getWidth(), root.getHeight(), Bitmap.Config.ARGB_8888);
        try {
            root.getBackground().draw(new Canvas(bitmap));
            assertEquals(
                    "System navigation inset has a different surface",
                    color,
                    bitmap.getPixel(4, bitmap.getHeight() - 4));
        } finally {
            bitmap.recycle();
        }
    }

    private void capture(String name) throws Exception {
        var image = InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (var output =
                new java.io.FileOutputStream(
                        new java.io.File(
                                InstrumentationRegistry.getInstrumentation()
                                        .getTargetContext()
                                        .getCacheDir(),
                                name))) {
            image.compress(Bitmap.CompressFormat.PNG, 100, output);
        } finally {
            image.recycle();
        }
    }
}

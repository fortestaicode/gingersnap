package io.frankheat.gingersnap;

import android.view.View;
import android.widget.*;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.appcompat.app.AppCompatDelegate;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import org.junit.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.*;
import static org.junit.Assert.*;

public class SettingsOrganizationFlowTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;
    private AppSettings settings;
    private int mode, uiSize, editorSize;

    @Before
    public void setup() {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        settings = new AppSettings(context);
        mode = settings.themeMode();
        uiSize = settings.uiFontPercent();
        editorSize = settings.editorFontSize();
        scenario = ActivityScenario.launch(MainActivity.class);
        scenario.onActivity(
                a ->
                        ((BottomNavigationView) a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_settings));
    }

    @After
    public void cleanup() {
        if (scenario != null) scenario.close();
        settings.setFontSizes(uiSize, editorSize);
        settings.setThemeMode(mode);
        InstrumentationRegistry.getInstrumentation()
                .runOnMainSync(() -> AppCompatDelegate.setDefaultNightMode(mode));
    }

    private <T> T read(Function<MainActivity, T> fn) {
        var value = new AtomicReference<T>();
        scenario.onActivity(a -> value.set(fn.apply(a)));
        return value.get();
    }

    private void await(BooleanSupplier condition) throws Exception {
        long end = System.currentTimeMillis() + 10000;
        while (System.currentTimeMillis() < end) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(40);
        }
        assertTrue("Settings did not settle", condition.getAsBoolean());
    }

    private void home() {
        scenario.onActivity(
                a -> {
                    SettingsView view = a.findViewById(R.id.settings_screen);
                    while (view.goBack()) {}
                    ;
                });
    }

    private void screenshot(String name) throws Exception {
        Thread.sleep(250);
        var image = InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        assertNotNull(image);
        try (var output =
                new java.io.FileOutputStream(
                        new java.io.File(
                                InstrumentationRegistry.getInstrumentation()
                                        .getTargetContext()
                                        .getCacheDir(),
                                name))) {
            image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output);
        } finally {
            image.recycle();
        }
    }

    private boolean dialogContains(int label) {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var root = instrumentation.getUiAutomation().getRootInActiveWindow();
        return root != null
                && !root.findAccessibilityNodeInfosByText(
                                instrumentation.getTargetContext().getString(label))
                        .isEmpty();
    }

    @Test
    public void certificateSetupRechecksTrustAfterActivityRecreation() throws Exception {
        for (int attempt = 0; attempt < 2; attempt++) {
            scenario.onActivity(
                    a -> {
                        ((BottomNavigationView) a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_settings);
                        assertTrue(a.findViewById(R.id.settings_https_setup).performClick());
                    });
            await(
                    () ->
                            dialogContains(R.string.ui_https_on_your_device)
                                    && (dialogContains(R.string.ca_installed)
                                            || dialogContains(R.string.ca_missing)));
            if (attempt == 0) scenario.recreate();
        }
    }

    @Test
    public void groupsHaveDirectDestinationsAndAllBackActionsReturnHome() throws Exception {
        await(
                () ->
                        read(
                                a ->
                                        a.findViewById(R.id.settings_screen)
                                                        .findViewWithTag("settings_group:Security")
                                                        .getTop()
                                                > 0));
        scenario.onActivity(
                a -> {
                    int previous = -1;
                    for (String name :
                            new String[] {
                                "Current project", "Connections", "Application", "Security"
                            }) {
                        View heading =
                                a.findViewById(R.id.settings_screen)
                                        .findViewWithTag("settings_group:" + name);
                        assertNotNull(name, heading);
                        assertTrue(heading.getTop() > previous);
                        previous = heading.getTop();
                    }
                    for (int id :
                            new int[] {
                                R.id.settings_project_info,
                                R.id.settings_capture,
                                R.id.settings_category_proxy,
                                R.id.settings_https_setup,
                                R.id.settings_network,
                                R.id.settings_appearance_entry,
                                R.id.settings_editor,
                                R.id.settings_tool_tabs,
                                R.id.settings_app_lock_entry
                            }) assertNotNull(a.findViewById(id));
                });
        for (int id :
                new int[] {
                    R.id.settings_project_info,
                    R.id.settings_capture,
                    R.id.settings_category_proxy,
                    R.id.settings_network,
                    R.id.settings_appearance_entry,
                    R.id.settings_editor,
                    R.id.settings_tool_tabs,
                    R.id.settings_app_lock_entry
                }) {
            scenario.onActivity(a -> a.findViewById(id).performClick());
            scenario.recreate();
            scenario.onActivity(
                    a -> {
                        a.getOnBackPressedDispatcher().onBackPressed();
                        assertNotNull(a.findViewById(R.id.settings_appearance_entry));
                        assertNotNull(a.findViewById(R.id.settings_https_setup));
                    });
        }
    }

    @Test
    public void fontChangesKeepEditorPageAndUnsavedBehaviorChoices() throws Exception {
        boolean wrap =
                new EditorPreferences(
                                InstrumentationRegistry.getInstrumentation().getTargetContext())
                        .wrap();
        int next = editorSize == 20 ? 18 : 20;
        scenario.onActivity(
                a -> {
                    a.findViewById(R.id.settings_editor).performClick();
                    assertNull(a.findViewById(R.id.settings_ui_font));
                    assertNotNull(a.findViewById(R.id.syntax_preview));
                    ((CompoundButton)
                                    a.findViewById(R.id.settings_screen)
                                            .findViewWithTag("editor_wrap"))
                            .setChecked(!wrap);
                    a.findViewById(R.id.settings_editor_font_size).performClick();
                    try {
                        var field = SettingsView.class.getDeclaredField("fontDialog");
                        field.setAccessible(true);
                        var dialog =
                                (androidx.appcompat.app.AlertDialog)
                                        field.get(a.findViewById(R.id.settings_screen));
                        ((com.google.android.material.slider.Slider)
                                        dialog.findViewById(R.id.settings_font_slider))
                                .setValue(next);
                        dialog.getButton(-1).performClick();
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });
        await(
                () ->
                        read(
                                a ->
                                        a.findViewById(R.id.settings_editor_font) != null
                                                && a.findViewById(R.id.settings_screen)
                                                                .findViewWithTag("editor_wrap")
                                                        != null
                                                && Math.abs(
                                                                ((TextView)
                                                                                        a
                                                                                                .findViewById(
                                                                                                        R
                                                                                                                .id
                                                                                                                .syntax_preview))
                                                                                .getTextSize()
                                                                        - FontSizing.editorPixels(
                                                                                a, next))
                                                        < .1f));
        assertEquals(next, settings.editorFontSize());
        assertEquals(
                wrap,
                new EditorPreferences(
                                InstrumentationRegistry.getInstrumentation().getTargetContext())
                        .wrap());
        scenario.onActivity(
                a -> {
                    assertEquals(
                            !wrap,
                            ((CompoundButton)
                                            a.findViewById(R.id.settings_screen)
                                                    .findViewWithTag("editor_wrap"))
                                    .isChecked());
                    assertNull(a.findViewById(R.id.settings_theme_mode));
                });
        home();
        scenario.onActivity(
                a -> {
                    a.findViewById(R.id.settings_appearance_entry).performClick();
                    assertNotNull(a.findViewById(R.id.settings_ui_font));
                    assertNull(a.findViewById(R.id.settings_editor_font));
                    assertNull(a.findViewById(R.id.syntax_preview));
                });
    }

    @Test
    public void homeEditorAndSecurityHaveReadableLightAndDarkLayouts() throws Exception {
        for (int theme :
                new int[] {AppCompatDelegate.MODE_NIGHT_NO, AppCompatDelegate.MODE_NIGHT_YES}) {
            settings.setThemeMode(theme);
            scenario.onActivity(a -> AppCompatDelegate.setDefaultNightMode(theme));
            await(
                    () ->
                            read(
                                    a ->
                                            (a.getResources().getConfiguration().uiMode & 48)
                                                    == (theme == AppCompatDelegate.MODE_NIGHT_YES
                                                            ? 32
                                                            : 16)));
            home();
            String suffix = theme == AppCompatDelegate.MODE_NIGHT_YES ? "dark" : "light";
            screenshot("settings-organized-home-" + suffix + ".png");
            scenario.onActivity(a -> a.findViewById(R.id.settings_editor).performClick());
            scenario.onActivity(
                    a -> {
                        var chip =
                                (com.google.android.material.chip.Chip)
                                        a.findViewById(R.id.syntax_github);
                        if (chip.isChecked())
                            assertTrue(
                                    androidx.core.graphics.ColorUtils.calculateContrast(
                                                    chip.getCurrentTextColor(),
                                                    chip.getChipBackgroundColor()
                                                            .getColorForState(
                                                                    chip.getDrawableState(), 0))
                                            >= 4.5);
                    });
            screenshot("settings-organized-editor-" + suffix + ".png");
            home();
            scenario.onActivity(a -> a.findViewById(R.id.settings_app_lock_entry).performClick());
            assertNotNull(read(a -> a.findViewById(R.id.settings_app_lock_enabled)));
            assertNotNull(read(a -> a.findViewById(R.id.settings_app_lock_timeout)));
            screenshot("settings-organized-security-" + suffix + ".png");
        }
    }
}

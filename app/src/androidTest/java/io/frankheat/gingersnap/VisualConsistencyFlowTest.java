package io.frankheat.gingersnap;

import android.app.Dialog;
import android.app.UiAutomation;
import android.content.Context;
import android.graphics.Rect;
import android.view.*;
import android.widget.*;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static io.frankheat.gingersnap.HttpCodec.*;
import static org.junit.Assert.*;

/** Repeatable visual review matrix using disposable project data, never external websites. */
@android.annotation.TargetApi(29)
@androidx.test.filters.SdkSuppress(minSdkVersion = 29)
public class VisualConsistencyFlowTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private final Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    private ActivityScenario<MainActivity> scenario;
    private AppSettings settings;
    private int originalMode, originalUi, originalEditor;
    private String prefix;
    private final StringBuilder report = new StringBuilder();
    private File directory;

    private Object field(Object instance, String name) {
        try {
            var f = instance.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return f.get(instance);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private void destination(int id) {
        scenario.onActivity(
                a ->
                        ((BottomNavigationView) a.findViewById(R.id.navigation))
                                .setSelectedItemId(id));
    }

    private void tool(ToolLayout.Tool tool) {
        destination(R.id.nav_tools);
        scenario.onActivity(
                a -> {
                    TabLayout tabs = a.findViewById(R.id.tool_tabs);
                    for (int i = 0; i < tabs.getTabCount(); i++)
                        if (tabs.getTabAt(i).getTag() == tool) tabs.getTabAt(i).select();
                });
    }

    private void capture(String name) throws Exception {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(400);
        scenario.onActivity(
                a -> {
                    for (View root : android.view.inspector.WindowInspector.getGlobalWindowViews())
                        inspect(root, name, a.getResources().getDisplayMetrics().density);
                    if (name.equals("history") || name.equals("repeater"))
                        singleLineTabLabels(a.findViewById(R.id.tool_tabs));
                });
        var bitmap =
                InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (var out = new FileOutputStream(new File(directory, prefix + "-" + name + ".png"))) {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
        } finally {
            bitmap.recycle();
        }
    }

    private void singleLineTabLabels(View view) {
        if (!view.isShown()) return;
        if (view instanceof TextView text && text.length() > 0 && text.getLayout() != null)
            assertEquals(
                    "Tab labels must not split words: " + text.getText(),
                    1,
                    text.getLayout().getLineCount());
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++)
                singleLineTabLabels(group.getChildAt(i));
    }

    private void inspect(View view, String page, float density) {
        if (!view.isShown()) return;
        if (view instanceof MaterialButton button) {
            Rect visible = new Rect();
            if (view.getGlobalVisibleRect(visible) && visible.height() > 0) {
                String label = button.getText().toString();
                boolean ellipsized = false;
                if (button.getLayout() != null)
                    for (int i = 0; i < button.getLayout().getLineCount(); i++)
                        ellipsized |= button.getLayout().getEllipsisCount(i) > 0;
                if (ellipsized || visible.height() < 47 * density || visible.width() < 47 * density)
                    report.append(prefix)
                            .append('/')
                            .append(page)
                            .append(" button ")
                            .append(label.isEmpty() ? button.getContentDescription() : label)
                            .append(' ')
                            .append(visible.width() / density)
                            .append('x')
                            .append(visible.height() / density)
                            .append(" ellipsized=")
                            .append(ellipsized)
                            .append('\n');
            }
        }
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++)
                inspect(group.getChildAt(i), page, density);
    }

    @Test
    public void reviewThemesOrientationsAndLargeInterfaceFonts() throws Exception {
        Assume.assumeTrue(
                "Explicit visual review only",
                Boolean.parseBoolean(
                        InstrumentationRegistry.getArguments().getString("visual_audit", "false")));
        settings = new AppSettings(context);
        originalMode = settings.themeMode();
        originalUi = settings.uiFontPercent();
        originalEditor = settings.editorFontSize();
        directory = new File(context.getCacheDir(), "visual-audit");
        assertTrue(directory.isDirectory() || directory.mkdirs());
        Session session = Session.get(context);
        Request request =
                new Request(
                        "POST",
                        URI.create("https://api.example.test/v1/items?limit=25"),
                        List.of(
                                new Header("Host", "api.example.test"),
                                new Header("Content-Type", "application/json")),
                        "{\"name\":\"Visual review\",\"enabled\":true}"
                                .getBytes(StandardCharsets.UTF_8));
        Response response =
                new Response(
                        200,
                        "OK",
                        List.of(new Header("Content-Type", "application/json")),
                        "{\"id\":42,\"items\":[\"first\",\"second\"],\"status\":\"ready\"}"
                                .getBytes(StandardCharsets.UTF_8));
        var exchange =
                new ProxyEngine.Exchange(
                        "visual-audit-message",
                        System.currentTimeMillis(),
                        "Browser",
                        request,
                        response,
                        "Completed",
                        42,
                        "");
        session.exchange(exchange);
        var model = session.repeaterTabs();
        var tab = model.selected();
        tab.url = request.uri().toString();
        tab.original = request;
        tab.raw = RequestDraft.display(request, HttpMessageDocument.Mode.PRETTY);
        tab.responseId = exchange.id();
        tab.response = response.preview();
        session.saveRepeaterResult(session.projectId(), model, tab, response);
        session.flush().get(10, TimeUnit.SECONDS);
        var automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        try {
            for (int size : new int[] {100, 150})
                for (int mode :
                        new int[] {
                            AppCompatDelegate.MODE_NIGHT_NO, AppCompatDelegate.MODE_NIGHT_YES
                        }) {
                    if (size == 150 && mode == AppCompatDelegate.MODE_NIGHT_YES) continue;
                    settings.setFontSizes(size, 13);
                    settings.setThemeMode(mode);
                    InstrumentationRegistry.getInstrumentation()
                            .runOnMainSync(() -> AppCompatDelegate.setDefaultNightMode(mode));
                    scenario = ActivityScenario.launch(MainActivity.class);
                    for (int rotation :
                            new int[] {
                                UiAutomation.ROTATION_FREEZE_0, UiAutomation.ROTATION_FREEZE_90
                            }) {
                        assertTrue(automation.setRotation(rotation));
                        Thread.sleep(350);
                        prefix =
                                (mode == AppCompatDelegate.MODE_NIGHT_YES ? "dark" : "light")
                                        + "-"
                                        + size
                                        + "-r"
                                        + rotation;
                        destination(R.id.nav_browser);
                        capture("browser");
                        for (var tool : ToolLayout.Tool.values()) {
                            tool(tool);
                            capture(tool.name().toLowerCase(Locale.ROOT));
                        }
                        Dialog[] detail = {null};
                        scenario.onActivity(
                                a -> {
                                    detail[0] = new ExchangeDetailsDialog(a, exchange, Map.of());
                                    detail[0].show();
                                });
                        capture("message");
                        scenario.onActivity(a -> detail[0].dismiss());
                        destination(R.id.nav_settings);
                        scenario.onActivity(
                                a ->
                                        ((SettingsView) a.findViewById(R.id.settings_screen))
                                                .goBack());
                        capture("settings");
                        if (size == 100) {
                            scenario.onActivity(
                                    a ->
                                            SettingsTestNavigation.click(
                                                    a, R.id.settings_project_info));
                            capture("project-info");
                            scenario.onActivity(
                                    a ->
                                            ((SettingsView) a.findViewById(R.id.settings_screen))
                                                    .goBack());
                            scenario.onActivity(
                                    a -> SettingsTestNavigation.click(a, R.id.settings_tool_tabs));
                            capture("tool-settings");
                            scenario.onActivity(
                                    a ->
                                            ((SettingsView) a.findViewById(R.id.settings_screen))
                                                    .goBack());
                            scenario.onActivity(
                                    a ->
                                            SettingsTestNavigation.click(
                                                    a, R.id.settings_https_setup));
                            capture("certificates");
                            InstrumentationRegistry.getInstrumentation()
                                    .sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
                        }
                        scenario.onActivity(
                                a ->
                                        SettingsTestNavigation.click(
                                                a, R.id.settings_appearance_entry));
                        capture("appearance");
                        scenario.onActivity(
                                a -> a.findViewById(R.id.settings_ui_font_size).performClick());
                        capture("font-size");
                        scenario.onActivity(
                                a ->
                                        ((Dialog)
                                                        field(
                                                                a.findViewById(
                                                                        R.id.settings_screen),
                                                                "fontDialog"))
                                                .dismiss());
                        if (size == 100) {
                            destination(R.id.nav_browser);
                            for (var screen : BrowserHub.Screen.values()) {
                                scenario.onActivity(
                                        a -> ((BrowserHub) field(a, "browserHub")).show(screen));
                                capture("browser-" + screen.name().toLowerCase(Locale.ROOT));
                                scenario.onActivity(
                                        a -> ((BrowserHub) field(a, "browserHub")).dismiss());
                            }
                            destination(R.id.nav_tools);
                            tool(ToolLayout.Tool.HISTORY);
                            scenario.onActivity(
                                    a -> a.findViewById(R.id.history_filters).performClick());
                            capture("history-filters");
                            InstrumentationRegistry.getInstrumentation()
                                    .sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
                            scenario.onActivity(
                                    a -> {
                                        ProjectsView projects =
                                                new ProjectsView(
                                                        a,
                                                        new ProjectsView.Actions() {
                                                            public void create() {}

                                                            public void open(
                                                                    HistoryStore.Project p) {}

                                                            public void delete(
                                                                    HistoryStore.Project p) {}

                                                            public void rename(
                                                                    HistoryStore.Project p) {}
                                                        });
                                        projects.render(
                                                session.projects(), session.projectId(), false);
                                        detail[0] =
                                                new androidx.appcompat.app.AppCompatDialog(
                                                        a, R.style.Theme_Gingersnap_Fullscreen);
                                        LinearLayout home = new LinearLayout(a);
                                        home.setOrientation(LinearLayout.VERTICAL);
                                        home.setBackgroundColor(
                                                com.google.android.material.color.MaterialColors
                                                        .getColor(
                                                                home,
                                                                com.google.android.material.R.attr
                                                                        .colorSurface));
                                        home.addView(
                                                projects, new LinearLayout.LayoutParams(-1, -1));
                                        AdaptiveLayout.readable(home, projects);
                                        detail[0].setContentView(home);
                                        WindowInsetsLayout.install(detail[0].getWindow(), home);
                                        detail[0].show();
                                        detail[0].getWindow().setLayout(-1, -1);
                                    });
                            capture("projects");
                            scenario.onActivity(a -> detail[0].dismiss());
                        }
                    }
                    scenario.close();
                    scenario = null;
                }
        } finally {
            if (scenario != null) scenario.close();
            settings.setThemeMode(originalMode);
            settings.setFontSizes(originalUi, originalEditor);
            InstrumentationRegistry.getInstrumentation()
                    .runOnMainSync(() -> AppCompatDelegate.setDefaultNightMode(originalMode));
            automation.setRotation(UiAutomation.ROTATION_UNFREEZE);
            try (var out = new FileOutputStream(new File(directory, "geometry.txt"))) {
                out.write(report.toString().getBytes(StandardCharsets.UTF_8));
            }
        }
    }
}

package io.frankheat.gingersnap;

import android.content.Context;
import android.content.res.Configuration;
import android.widget.EditText;
import android.webkit.WebView;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import org.junit.runner.RunWith;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

/** Exercises navigation and real Activity recreation from persisted appearance settings. */
@RunWith(AndroidJUnit4.class)
public class SettingsFlowTest {
    @Rule public final IsolatedProjectRule isolatedProject = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;
    private AppSettings preferences;
    private int originalMode;
    private Session session;

    @Before
    public void setup() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("introduced", true)
                .commit();
        preferences = new AppSettings(context);
        originalMode = preferences.themeMode();
        preferences.setThemeMode(AppCompatDelegate.MODE_NIGHT_NO);
        InstrumentationRegistry.getInstrumentation()
                .runOnMainSync(
                        () ->
                                AppCompatDelegate.setDefaultNightMode(
                                        AppCompatDelegate.MODE_NIGHT_NO));
        session = Session.get(context);
        session.ready.get(20, TimeUnit.SECONDS);
        if (!session.engine.running()) session.engine.start(session.proxyPort());
        scenario = ActivityScenario.launch(MainActivity.class);
        Thread.sleep(500);
    }

    @After
    public void cleanup() {
        if (scenario != null) scenario.close();
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)
                .edit()
                .putInt("theme_mode", originalMode)
                .commit();
        InstrumentationRegistry.getInstrumentation()
                .runOnMainSync(() -> AppCompatDelegate.setDefaultNightMode(originalMode));
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    private void openSettings() {
        scenario.onActivity(
                activity ->
                        ((BottomNavigationView) activity.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_settings));
    }

    @Test
    public void settingsNavigationKeepsBrowserAndRepeaterDraft() {
        AtomicReference<WebView> browser = new AtomicReference<>();
        scenario.onActivity(
                activity -> {
                    browser.set(activity.findViewById(R.id.webview));
                    ((BottomNavigationView) activity.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_tools);
                    ((TabLayout) activity.findViewById(R.id.tool_tabs)).getTabAt(2).select();
                    ((EditText) activity.findViewById(R.id.repeater_raw))
                            .setText("POST /settings HTTP/1.1\nHost: example.com\n\ndraft");
                });
        openSettings();
        scenario.onActivity(
                activity -> {
                    assertTrue(activity.findViewById(R.id.settings_screen).isShown());
                    assertTrue(activity.findViewById(R.id.settings_category_proxy).isEnabled());
                    assertNotNull(activity.findViewById(R.id.settings_https_setup));
                    activity.getOnBackPressedDispatcher().onBackPressed();
                });
        scenario.onActivity(
                activity -> {
                    assertEquals(
                            R.id.nav_tools,
                            ((BottomNavigationView) activity.findViewById(R.id.navigation))
                                    .getSelectedItemId());
                    assertSame(browser.get(), activity.findViewById(R.id.webview));
                    assertTrue(
                            ((EditText) activity.findViewById(R.id.repeater_raw))
                                    .getText()
                                    .toString()
                                    .endsWith("draft"));
                });
    }

    @Test
    public void appearanceModesPersistWithoutChangingCaProxyOrDraft() throws Exception {
        byte[] ca = session.ca.encoded();
        ProxyEngine engine = session.engine;
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_tools);
                    ((TabLayout) a.findViewById(R.id.tool_tabs)).getTabAt(2).select();
                    ((EditText) a.findViewById(R.id.repeater_raw))
                            .setText("POST /theme HTTP/1.1\nHost: example.com\n\nkeep-me");
                });
        openSettings();
        scenario.onActivity(
                a -> {
                    assertNull(a.findViewById(R.id.settings_theme_mode));
                    assertNull(a.findViewById(R.id.syntax_preview));
                    var settingsScroll =
                            (android.widget.ScrollView) a.findViewById(R.id.settings_screen);
                    settingsScroll.scrollTo(0, settingsScroll.getChildAt(0).getHeight());
                    android.graphics.Rect cert = new android.graphics.Rect(),
                            close = new android.graphics.Rect();
                    a.findViewById(R.id.settings_app_lock_entry).getGlobalVisibleRect(cert);
                    a.findViewById(R.id.project_close).getGlobalVisibleRect(close);
                    assertTrue(
                            close.top - cert.bottom
                                    >= 32 * a.getResources().getDisplayMetrics().density);
                    SettingsTestNavigation.click(a, R.id.settings_appearance_entry);
                    assertEquals(
                            3,
                            ((android.view.ViewGroup) a.findViewById(R.id.settings_theme_mode))
                                    .getChildCount());
                    assertNull(a.findViewById(R.id.syntax_preview));
                    a.findViewById(R.id.theme_mode_dark).performClick();
                });
        Thread.sleep(700);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        scenario.onActivity(
                a -> {
                    assertEquals(
                            Configuration.UI_MODE_NIGHT_YES,
                            a.getResources().getConfiguration().uiMode
                                    & Configuration.UI_MODE_NIGHT_MASK);
                    assertNotNull(a.findViewById(R.id.settings_theme_mode));
                    assertTrue(
                            ((EditText) a.findViewById(R.id.repeater_raw))
                                    .getText()
                                    .toString()
                                    .endsWith("keep-me"));
                    a.findViewById(R.id.theme_mode_light).performClick();
                });
        Thread.sleep(700);
        scenario.onActivity(
                a -> {
                    assertEquals(
                            Configuration.UI_MODE_NIGHT_NO,
                            a.getResources().getConfiguration().uiMode
                                    & Configuration.UI_MODE_NIGHT_MASK);
                    assertEquals(
                            "White",
                            ((android.widget.TextView) a.findViewById(R.id.theme_mode_light))
                                    .getText()
                                    .toString());
                    a.findViewById(R.id.theme_mode_system).performClick();
                });
        Thread.sleep(700);
        assertEquals(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM, preferences.themeMode());
        scenario.onActivity(
                a -> {
                    assertNotNull(a.findViewById(R.id.settings_theme_mode));
                    a.getOnBackPressedDispatcher().onBackPressed();
                    assertNotNull(a.findViewById(R.id.settings_appearance_entry));
                    assertNotNull(a.findViewById(R.id.settings_https_setup));
                });
        scenario.recreate();
        scenario.onActivity(
                a -> {
                    assertNotNull(a.findViewById(R.id.settings_appearance_entry));
                    assertNotNull(a.findViewById(R.id.settings_project_info));
                    assertNotNull(a.findViewById(R.id.settings_editor));
                    assertNotNull(a.findViewById(R.id.settings_app_lock_entry));
                    assertNotNull(a.findViewById(R.id.settings_category_proxy));
                });
        assertArrayEquals(ca, session.ca.encoded());
        assertSame(engine, session.engine);
        assertTrue(engine.running());
    }
}

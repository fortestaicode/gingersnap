package io.frankheat.gingersnap;

import android.content.Context;
import android.graphics.Rect;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import org.junit.runner.RunWith;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class KeyboardInsetsTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();

    @Test
    public void keyboardKeepsBrowserHistoryAndRepeaterFieldsVisible() throws Exception {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            for (int field : new int[] {R.id.address, R.id.history_filter, R.id.repeater_raw}) {
                scenario.onActivity(
                        a -> {
                            ((BottomNavigationView) a.findViewById(R.id.navigation))
                                    .setSelectedItemId(
                                            field == R.id.address
                                                    ? R.id.nav_browser
                                                    : R.id.nav_tools);
                            if (field != R.id.address)
                                ((TabLayout) a.findViewById(R.id.tool_tabs))
                                        .selectTab(
                                                ((TabLayout) a.findViewById(R.id.tool_tabs))
                                                        .getTabAt(
                                                                field == R.id.history_filter
                                                                        ? 0
                                                                        : 2));
                        });
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                scenario.onActivity(
                        a -> {
                            View input = a.findViewById(field);
                            input.requestFocus();
                            input.post(
                                    () ->
                                            ((InputMethodManager)
                                                            a.getSystemService(
                                                                    Context.INPUT_METHOD_SERVICE))
                                                    .showSoftInput(
                                                            input,
                                                            InputMethodManager.SHOW_IMPLICIT));
                        });
                AtomicBoolean shown = new AtomicBoolean();
                long end = System.currentTimeMillis() + 8000;
                while (!shown.get() && System.currentTimeMillis() < end) {
                    scenario.onActivity(
                            a -> {
                                var insets =
                                        ViewCompat.getRootWindowInsets(
                                                a.findViewById(R.id.navigation));
                                shown.set(
                                        insets != null
                                                && insets.isVisible(WindowInsetsCompat.Type.ime()));
                            });
                    Thread.sleep(50);
                }
                assertTrue("IME should open", shown.get());
                Thread.sleep(350);
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                scenario.onActivity(
                        a -> {
                            View nav = a.findViewById(R.id.navigation),
                                    input = a.findViewById(field);
                            float density = a.getResources().getDisplayMetrics().density;
                            assertTrue(
                                    "Bottom bar must not grow by keyboard height",
                                    nav.getHeight() < density * 120);
                            Rect visible = new Rect();
                            assertTrue(
                                    "Input remains visible", input.getGlobalVisibleRect(visible));
                            assertTrue("Input is not clipped", visible.height() >= density * 32);
                            if (field == R.id.repeater_raw) {
                                assertTrue(
                                        "Raw editor fills available height",
                                        input.getHeight() > density * 100);
                                var bitmap =
                                        InstrumentationRegistry.getInstrumentation()
                                                .getUiAutomation()
                                                .takeScreenshot();
                                try (var out =
                                        new java.io.FileOutputStream(
                                                new java.io.File(
                                                        a.getCacheDir(),
                                                        "tool-repeater-keyboard.png"))) {
                                    bitmap.compress(
                                            android.graphics.Bitmap.CompressFormat.PNG, 100, out);
                                } catch (Exception e) {
                                    throw new RuntimeException(e);
                                } finally {
                                    bitmap.recycle();
                                }
                            }
                            ViewCompat.getWindowInsetsController(nav)
                                    .hide(WindowInsetsCompat.Type.ime());
                        });
                Thread.sleep(350);
            }
        }
    }
}

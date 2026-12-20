package io.frankheat.gingersnap;

import android.view.*;
import android.widget.*;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import org.junit.runner.RunWith;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class InterceptAppearanceFlowTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();

    private Session session() {
        return Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
    }

    private ActivityScenario<MainActivity> launch() {
        var scenario = ActivityScenario.launch(MainActivity.class);
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_tools);
                    TabLayout tabs = a.findViewById(R.id.tool_tabs);
                    for (int i = 0; i < tabs.getTabCount(); i++)
                        if (tabs.getTabAt(i).getTag() == ToolLayout.Tool.INTERCEPT)
                            tabs.getTabAt(i).select();
                });
        return scenario;
    }

    private <T> T read(ActivityScenario<MainActivity> scenario, Function<MainActivity, T> action) {
        var result = new AtomicReference<T>();
        scenario.onActivity(a -> result.set(action.apply(a)));
        return result.get();
    }

    private void await(BooleanSupplier condition) throws Exception {
        long end = System.currentTimeMillis() + 8000;
        while (System.currentTimeMillis() < end) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(40);
        }
        assertTrue(condition.getAsBoolean());
    }

    private void screenshot(String file) throws Exception {
        Thread.sleep(500);
        var image = InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (var output =
                new java.io.FileOutputStream(
                        new java.io.File(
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
    public void idleHasOneControlRowAndNoQueueOrUnavailableActionsInBothThemes() throws Exception {
        var settings =
                new AppSettings(InstrumentationRegistry.getInstrumentation().getTargetContext());
        int original = settings.themeMode();
        try {
            for (int theme :
                    new int[] {AppCompatDelegate.MODE_NIGHT_NO, AppCompatDelegate.MODE_NIGHT_YES}) {
                settings.setThemeMode(theme);
                InstrumentationRegistry.getInstrumentation()
                        .runOnMainSync(() -> AppCompatDelegate.setDefaultNightMode(theme));
                try (var scenario = launch()) {
                    scenario.onActivity(
                            a -> {
                                assertTrue(a.findViewById(R.id.intercept_switch).isShown());
                                assertTrue(a.findViewById(R.id.intercept_settings).isShown());
                                assertFalse(a.findViewById(R.id.intercept_queue_picker).isShown());
                                assertFalse(a.findViewById(R.id.forward).isShown());
                                assertFalse(a.findViewById(R.id.drop).isShown());
                                assertTrue(a.findViewById(R.id.intercept_editor_options).isShown());
                            });
                    screenshot(
                            "intercept-idle-fixed-"
                                    + (theme == AppCompatDelegate.MODE_NIGHT_YES ? "dark" : "light")
                                    + ".png");
                }
            }
        } finally {
            settings.setThemeMode(original);
            InstrumentationRegistry.getInstrumentation()
                    .runOnMainSync(() -> AppCompatDelegate.setDefaultNightMode(original));
        }
    }

    private Socket pending(String url) throws Exception {
        var socket = new Socket("127.0.0.1", session().engine.port());
        socket.getOutputStream()
                .write(
                        ("GET " + url + " HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
                                .getBytes(StandardCharsets.US_ASCII));
        return socket;
    }

    private boolean visible(String text) {
        var root =
                InstrumentationRegistry.getInstrumentation()
                        .getUiAutomation()
                        .getRootInActiveWindow();
        return root != null && !root.findAccessibilityNodeInfosByText(text).isEmpty();
    }

    @Test
    public void openQueueTracksArrivalsAndClosesWhenEmpty() throws Exception {
        try (var origin = new UploadFixture();
                var scenario = launch()) {
            var engine = session().engine;
            engine.setInterceptionPolicy(new InterceptPolicy(true, false, ""));
            engine.setIntercept(true);
            try (var first = pending(origin.url() + "/first?private=hidden")) {
                await(
                        () ->
                                read(
                                        scenario,
                                        a ->
                                                a.findViewById(R.id.intercept_queue_picker)
                                                        .isShown()));
                RepeaterUi.options(scenario, R.id.intercept_queue_picker);
                await(() -> visible("Intercept queue") && visible("GET /upload/first"));
                assertFalse(visible("private=hidden"));
                String key = engine.pending().get(0).key();
                try (var second = pending(origin.url() + "/second")) {
                    await(() -> visible("GET /upload/second"));
                    String secondKey = engine.pending().get(1).key();
                    assertTrue(engine.decide(key, null));
                    await(() -> !visible("GET /upload/first") && visible("GET /upload/second"));
                    assertTrue(engine.decide(secondKey, null));
                    await(() -> !visible("Intercept queue") && visible("No pending messages"));
                }
            } finally {
                engine.setIntercept(false);
            }
        }
    }

    @Test
    public void queueOnlySelectsMessagesAndForwardHasConsistentForeground() throws Exception {
        try (var origin = new UploadFixture();
                var scenario = launch()) {
            session().engine.setInterceptionPolicy(new InterceptPolicy(true, false, ""));
            session().engine.setIntercept(true);
            try (var first = pending(origin.url() + "/first");
                    var second = pending(origin.url() + "/second")) {
                await(
                        () ->
                                session().engine.pending().size() == 2
                                        && read(
                                                scenario,
                                                a ->
                                                        ((MaterialButton)
                                                                        a.findViewById(
                                                                                R.id
                                                                                        .intercept_queue_picker))
                                                                .getText()
                                                                .toString()
                                                                .startsWith("Request ")));
                scenario.onActivity(
                        a -> {
                            MaterialButton forward = a.findViewById(R.id.forward);
                            assertTrue(forward.isShown());
                            assertTrue(forward.isEnabled());
                            int[] selector = new int[2], destination = new int[2];
                            a.findViewById(R.id.tool_tabs).getLocationOnScreen(selector);
                            a.findViewById(R.id.intercept_url).getLocationOnScreen(destination);
                            assertEquals(
                                    "Intercept destination and tools must align",
                                    selector[0],
                                    destination[0]);
                            View heading = a.findViewById(R.id.intercept_heading);
                            int[] headingLocation = new int[2];
                            heading.getLocationOnScreen(headingLocation);
                            assertEquals(
                                    "Interception heading and tools must align",
                                    selector[0],
                                    headingLocation[0] + heading.getPaddingLeft());
                            assertTrue(a.findViewById(R.id.drop).isShown());
                            assertEquals(
                                    forward.getCurrentTextColor(),
                                    forward.getIconTint()
                                            .getColorForState(forward.getDrawableState(), 0));
                        });
                Thread.sleep(300);
                scenario.onActivity(
                        a -> {
                            View forward = a.findViewById(R.id.forward),
                                    drop = a.findViewById(R.id.drop);
                            assertTrue(
                                    drop
                                            instanceof
                                            com.google.android.material.floatingactionbutton
                                                    .ExtendedFloatingActionButton);
                            assertTrue("Drop has no floating elevation", drop.getElevation() > 0);
                            assertEquals(
                                    "Drop and Forward must use the same resting elevation",
                                    forward.getElevation(),
                                    drop.getElevation(),
                                    .01f);
                            assertTrue(
                                    "Options have no floating elevation",
                                    a.findViewById(R.id.intercept_editor_options).getElevation()
                                            > 0);
                        });
                screenshot("intercept-pending-fixed.png");
                RepeaterUi.options(scenario, R.id.intercept_queue_picker);
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                Thread.sleep(200);
                var root =
                        InstrumentationRegistry.getInstrumentation()
                                .getUiAutomation()
                                .getRootInActiveWindow();
                assertNotNull(root);
                assertTrue(root.findAccessibilityNodeInfosByText("Interception on").isEmpty());
                assertTrue(
                        root.findAccessibilityNodeInfosByText("Interception settings").isEmpty());
                screenshot("intercept-queue-fixed.png");
                RepeaterUi.clickPrefix("2 · ");
                scenario.onActivity(
                        a -> {
                            assertTrue(
                                    ((MaterialButton) a.findViewById(R.id.intercept_queue_picker))
                                            .getText()
                                            .toString()
                                            .equals("Request 2"));
                            a.findViewById(R.id.drop).performClick();
                        });
                await(
                        () ->
                                session().engine.pending().size() == 1
                                        && read(
                                                scenario,
                                                a ->
                                                        ((MaterialButton)
                                                                        a.findViewById(
                                                                                R.id
                                                                                        .intercept_queue_picker))
                                                                .getText()
                                                                .toString()
                                                                .equals("Request 1")));
                scenario.onActivity(a -> a.findViewById(R.id.drop).performClick());
                await(
                        () ->
                                session().engine.pending().isEmpty()
                                        && read(
                                                scenario,
                                                a -> !a.findViewById(R.id.forward).isShown()));
            } finally {
                session().engine.setIntercept(false);
            }
        }
    }
}

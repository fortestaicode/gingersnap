package io.frankheat.gingersnap;

import android.app.Activity;
import android.content.*;
import android.view.View;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.*;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import org.junit.*;
import org.junit.runner.RunWith;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class AppLockFlowTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;
    private Context context;
    private AppLock lock;
    private SharedPreferences preferences;
    private Map<String, ?> saved;
    private MainActivity original;

    @Before
    public void open() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        lock = AppLock.get(context);
        preferences = context.getSharedPreferences("app_lock", 0);
        saved = preferences.getAll();
        preferences.edit().putBoolean("enabled", false).putLong("timeout", 60000).commit();
        scenario = ActivityScenario.launch(MainActivity.class);
        scenario.onActivity(a -> original = a);
    }

    @After
    public void close() {
        AppLockTestUi.cancelNativePrompt();
        preferences.edit().putBoolean("enabled", false).commit();
        main(
                () -> {
                    for (Stage stage :
                            List.of(
                                    Stage.RESUMED,
                                    Stage.STARTED,
                                    Stage.PAUSED,
                                    Stage.STOPPED,
                                    Stage.CREATED))
                        for (Activity a :
                                List.copyOf(
                                        ActivityLifecycleMonitorRegistry.getInstance()
                                                .getActivitiesInStage(stage)))
                            if (a instanceof UnlockActivity) a.finish();
                });
        if (scenario != null) scenario.close();
        var edit = preferences.edit().clear();
        for (var entry : saved.entrySet()) {
            if (entry.getValue() instanceof Boolean b) edit.putBoolean(entry.getKey(), b);
            if (entry.getValue() instanceof Long l) edit.putLong(entry.getKey(), l);
        }
        edit.commit();
        lock.lock();
        AppLockTestUi.assertNoOrphanPrompt();
    }

    private void main(Runnable task) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(task);
    }

    private boolean mainResumed() {
        var value = new AtomicReference<Boolean>(false);
        main(
                () ->
                        value.set(
                                ActivityLifecycleMonitorRegistry.getInstance()
                                                .getLifecycleStageOf(original)
                                        == Stage.RESUMED));
        return value.get();
    }

    private boolean gateVisible() {
        var value = new AtomicReference<Boolean>(false);
        main(
                () -> {
                    for (Activity a :
                            ActivityLifecycleMonitorRegistry.getInstance()
                                    .getActivitiesInStage(Stage.RESUMED))
                        if (a instanceof UnlockActivity) value.set(true);
                });
        return value.get();
    }

    private void await(BooleanSupplier condition) throws Exception {
        long end =
                System.currentTimeMillis()
                        + Long.parseLong(
                                Objects.toString(
                                        InstrumentationRegistry.getArguments()
                                                .getString("lock_auth_wait"),
                                        "15000"));
        while (!condition.getAsBoolean() && System.currentTimeMillis() < end) Thread.sleep(40);
        assertTrue("App lock transition did not complete", condition.getAsBoolean());
    }

    private void security() {
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_settings);
                    SettingsView settings = a.findViewById(R.id.settings_screen);
                    while (settings.goBack()) {}
                    a.findViewById(R.id.settings_app_lock_entry).performClick();
                });
    }

    @Test
    public void canceledAuthenticationAndNotificationEntryDoNotExposeTheWorkspaceOrStopTheProxy()
            throws Exception {
        Session session = Session.get(context);
        await(() -> session.engine.running());
        ProxyEngine engine = session.engine;
        var browser = original.browserTabs.active().view;
        preferences.edit().putBoolean("enabled", true).commit();
        main(lock::lock);
        await(this::gateVisible);
        AppLockTestUi.waitForNativePrompt();
        AppLockTestUi.cancelNativePrompt();
        main(
                () -> {
                    assertEquals(
                            View.INVISIBLE, original.getWindow().getDecorView().getVisibility());
                    for (Activity a :
                            ActivityLifecycleMonitorRegistry.getInstance()
                                    .getActivitiesInStage(Stage.RESUMED))
                        if (a instanceof UnlockActivity gate)
                            gate.getOnBackPressedDispatcher().onBackPressed();
                });
        Thread.sleep(200);
        assertTrue(lock.locked());
        assertFalse(mainResumed());
        assertSame(engine, session.engine);
        assertTrue(engine.running());
        context.startActivity(AppNavigation.open(context).putExtra("open_downloads", true));
        await(this::gateVisible);
        Thread.sleep(500);
        main(
                () -> {
                    int gates = 0;
                    for (var stage :
                            List.of(
                                    Stage.RESUMED,
                                    Stage.STARTED,
                                    Stage.PAUSED,
                                    Stage.STOPPED,
                                    Stage.CREATED))
                        for (Activity a :
                                ActivityLifecycleMonitorRegistry.getInstance()
                                        .getActivitiesInStage(stage))
                            if (a instanceof UnlockActivity && !a.isFinishing()) gates++;
                    assertEquals("Notification reentry stacked authentication screens", 1, gates);
                });
        main(
                () -> {
                    assertEquals(
                            View.INVISIBLE, original.getWindow().getDecorView().getVisibility());
                    assertTrue(original.getIntent().getBooleanExtra("open_downloads", false));
                    assertSame(browser, original.browserTabs.active().view);
                });
        assertTrue(lock.locked());
        assertSame(engine, session.engine);
        assertTrue(engine.running());
    }

    @Test
    public void cancelingEnableDoesNotEnableThePreference() throws Exception {
        security();
        scenario.onActivity(a -> a.findViewById(R.id.settings_app_lock_enabled).performClick());
        await(this::gateVisible);
        AppLockTestUi.waitForNativePrompt();
        AppLockTestUi.cancelNativePrompt();
        main(
                () -> {
                    for (Activity a :
                            ActivityLifecycleMonitorRegistry.getInstance()
                                    .getActivitiesInStage(Stage.RESUMED))
                        if (a instanceof UnlockActivity gate)
                            gate.getOnBackPressedDispatcher().onBackPressed();
                });
        await(this::mainResumed);
        assertFalse(lock.enabled());
        scenario.onActivity(
                a ->
                        assertFalse(
                                ((android.widget.CompoundButton)
                                                a.findViewById(R.id.settings_app_lock_enabled))
                                        .isChecked()));
    }

    @Test
    public void completedAuthenticationReturnsToTheSameWorkspaceWithoutAnotherGate()
            throws Exception {
        Assume.assumeTrue(
                "Requires the real emulator fingerprint",
                "true".equals(InstrumentationRegistry.getArguments().getString("lock_auth")));
        Assume.assumeTrue(lock.deviceSecure());
        Session session = Session.get(context);
        await(() -> session.engine.running());
        ProxyEngine engine = session.engine;
        var browser = original.browserTabs.active().view;
        preferences.edit().putBoolean("enabled", true).commit();
        for (long timeout : new long[] {60000, 0}) {
            main(
                    () -> {
                        lock.setTimeout(timeout);
                        lock.lock();
                    });
            await(this::gateVisible);
            phase("completed_" + timeout);
            await(this::mainResumed);
            AppLockTestUi.assertNoOrphanPrompt();
            Thread.sleep(300);
            assertFalse(gateVisible());
            assertFalse(lock.locked());
            scenario.onActivity(
                    a -> {
                        assertSame(browser, a.browserTabs.active().view);
                        assertEquals(View.VISIBLE, a.getWindow().getDecorView().getVisibility());
                    });
            assertSame(engine, session.engine);
            assertTrue(engine.running());
        }
    }

    private void phase(String phase) {
        android.os.Bundle status = new android.os.Bundle();
        status.putString("lock_auth_phase", phase);
        InstrumentationRegistry.getInstrumentation().sendStatus(2, status);
    }

    @Test
    public void systemAuthenticationEnablesUnlocksAndDisablesWithoutReplacingTheBrowser()
            throws Exception {
        Assume.assumeTrue(
                "Requires emulator fingerprint injection",
                "true".equals(InstrumentationRegistry.getArguments().getString("lock_auth")));
        Assume.assumeTrue(lock.deviceSecure());
        Session session = Session.get(context);
        await(() -> session.engine.running());
        ProxyEngine engine = session.engine;
        var browser = original.browserTabs.active().view;
        security();
        scenario.onActivity(a -> a.findViewById(R.id.settings_app_lock_enabled).performClick());
        await(this::gateVisible);
        phase("enable");
        await(() -> lock.enabled() && mainResumed());
        AppLockTestUi.assertNoOrphanPrompt();
        assertFalse(lock.locked());
        main(lock::lock);
        await(this::gateVisible);
        phase("unlock");
        await(() -> !lock.locked() && mainResumed());
        AppLockTestUi.assertNoOrphanPrompt();
        scenario.onActivity(a -> assertSame(browser, a.browserTabs.active().view));
        assertSame(engine, session.engine);
        assertTrue(engine.running());
        security();
        scenario.onActivity(a -> a.findViewById(R.id.settings_app_lock_enabled).performClick());
        await(this::gateVisible);
        phase("disable");
        await(() -> !lock.enabled() && mainResumed());
        AppLockTestUi.assertNoOrphanPrompt();
        scenario.onActivity(
                a ->
                        assertFalse(
                                ((android.widget.CompoundButton)
                                                a.findViewById(R.id.settings_app_lock_enabled))
                                        .isChecked()));
    }

    private void tapProtectionSwitch() {
        float[] point = new float[2];
        scenario.onActivity(
                a -> {
                    View toggle = a.findViewById(R.id.settings_app_lock_enabled);
                    assertTrue(toggle.isShown());
                    assertTrue(toggle.isEnabled());
                    int[] location = new int[2];
                    toggle.getLocationOnScreen(location);
                    point[0] = location[0] + toggle.getWidth() / 2f;
                    point[1] = location[1] + toggle.getHeight() / 2f;
                });
        long now = android.os.SystemClock.uptimeMillis();
        for (int action :
                new int[] {
                    android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP
                }) {
            var event =
                    android.view.MotionEvent.obtain(
                            now,
                            android.os.SystemClock.uptimeMillis(),
                            action,
                            point[0],
                            point[1],
                            0);
            event.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
            try {
                assertTrue(
                        InstrumentationRegistry.getInstrumentation()
                                .getUiAutomation()
                                .injectInputEvent(event, true));
            } finally {
                event.recycle();
            }
        }
    }

    @Test
    public void physicalSwitchTapCanRetryAndDisableAfterCanceledAuthentication() throws Exception {
        Assume.assumeTrue(
                "Requires emulator fingerprint injection",
                "true".equals(InstrumentationRegistry.getArguments().getString("lock_auth")));
        Assume.assumeTrue(lock.deviceSecure());
        security();
        tapProtectionSwitch();
        await(this::gateVisible);
        phase("touch_enable");
        await(() -> lock.enabled() && mainResumed());
        AppLockTestUi.assertNoOrphanPrompt();
        security();
        tapProtectionSwitch();
        await(this::gateVisible);
        AppLockTestUi.waitForNativePrompt();
        AppLockTestUi.cancelNativePrompt();
        main(
                () -> {
                    for (Activity a :
                            ActivityLifecycleMonitorRegistry.getInstance()
                                    .getActivitiesInStage(Stage.RESUMED))
                        if (a instanceof UnlockActivity gate)
                            gate.getOnBackPressedDispatcher().onBackPressed();
                });
        await(this::mainResumed);
        assertTrue(lock.enabled());
        tapProtectionSwitch();
        await(this::gateVisible);
        phase("touch_disable");
        await(() -> !lock.enabled() && mainResumed());
        AppLockTestUi.assertNoOrphanPrompt();
        scenario.onActivity(
                a ->
                        assertFalse(
                                ((android.widget.CompoundButton)
                                                a.findViewById(R.id.settings_app_lock_enabled))
                                        .isChecked()));
    }
}

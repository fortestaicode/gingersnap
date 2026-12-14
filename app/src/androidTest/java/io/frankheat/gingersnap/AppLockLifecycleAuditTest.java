package io.frankheat.gingersnap;

import android.app.Activity;
import android.content.*;
import android.os.Bundle;
import android.view.View;
import androidx.lifecycle.ViewModelProvider;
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
public class AppLockLifecycleAuditTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private final List<Stage> stages =
            List.of(Stage.RESUMED, Stage.STARTED, Stage.PAUSED, Stage.STOPPED, Stage.CREATED);
    private Context context;
    private AppLock lock;
    private SharedPreferences preferences;
    private Map<String, ?> saved;
    private ActivityScenario<MainActivity> scenario;
    private MainActivity original;

    @Before
    public void open() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        lock = AppLock.get(context);
        preferences = context.getSharedPreferences("app_lock", 0);
        saved = preferences.getAll();
        preferences.edit().putBoolean("enabled", false).putLong("timeout", 0).commit();
        scenario = ActivityScenario.launch(MainActivity.class);
        scenario.onActivity(a -> original = a);
    }

    @After
    public void close() {
        AppLockTestUi.cancelNativePrompt();
        preferences.edit().putBoolean("enabled", false).commit();
        main(
                () -> {
                    for (var stage : stages)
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

    private void main(Runnable action) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(action);
    }

    private UnlockActivity gate() {
        var result = new AtomicReference<UnlockActivity>();
        main(
                () -> {
                    for (Activity a :
                            ActivityLifecycleMonitorRegistry.getInstance()
                                    .getActivitiesInStage(Stage.RESUMED))
                        if (a instanceof UnlockActivity gate && !gate.isFinishing())
                            result.set(gate);
                });
        return result.get();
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
        assertTrue("Lock lifecycle did not settle", condition.getAsBoolean());
    }

    private boolean resumed() {
        var value = new AtomicReference<Boolean>();
        main(
                () ->
                        value.set(
                                ActivityLifecycleMonitorRegistry.getInstance()
                                                .getLifecycleStageOf(original)
                                        == Stage.RESUMED));
        return value.get();
    }

    private boolean stopped() {
        var value = new AtomicReference<Boolean>();
        main(
                () ->
                        value.set(
                                ActivityLifecycleMonitorRegistry.getInstance()
                                                .getLifecycleStageOf(original)
                                        == Stage.STOPPED));
        return value.get();
    }

    private UnlockActivity lockedGate() throws Exception {
        preferences.edit().putBoolean("enabled", true).commit();
        main(lock::lock);
        await(() -> gate() != null);
        return gate();
    }

    private UnlockActivity.AuthenticationModel model(UnlockActivity gate) {
        var result = new AtomicReference<UnlockActivity.AuthenticationModel>();
        main(
                () ->
                        result.set(
                                new ViewModelProvider(gate)
                                        .get(UnlockActivity.AuthenticationModel.class)));
        return result.get();
    }

    private void finishAuthenticated(String marker) throws Exception {
        phase(marker);
        await(this::resumed);
        AppLockTestUi.assertNoOrphanPrompt();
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

    private void phase(String phase) {
        Bundle status = new Bundle();
        status.putString("lock_auth_phase", phase);
        InstrumentationRegistry.getInstrumentation().sendStatus(2, status);
    }

    private boolean nativeChecks() {
        return "true".equals(InstrumentationRegistry.getArguments().getString("lock_auth"));
    }

    @Test
    public void openingAndCancelingReauthenticationDoesNotTriggerImmediateRelocking()
            throws Exception {
        Assume.assumeTrue(nativeChecks());
        Assume.assumeTrue(lock.deviceSecure());
        lockedGate();
        finishAuthenticated("reauth_unlock");
        await(this::resumed);
        assertFalse(lock.locked());
        security();
        scenario.onActivity(a -> a.findViewById(R.id.settings_app_lock_enabled).performClick());
        await(() -> gate() != null);
        assertFalse("The app counted its own authentication screen as background", lock.locked());
        AppLockTestUi.waitForNativePrompt();
        AppLockTestUi.cancelNativePrompt();
        var reauthentication = gate();
        main(() -> reauthentication.getOnBackPressedDispatcher().onBackPressed());
        await(this::resumed);
        assertFalse(lock.locked());
        assertTrue(lock.enabled());
        assertNull(gate());
    }

    @Test
    public void cancelDuringPromptStartupDoesNotLeaveAnOrphanDialog() throws Exception {
        security();
        scenario.onActivity(a -> a.findViewById(R.id.settings_app_lock_enabled).performClick());
        await(() -> gate() != null);
        var gate = gate();
        main(() -> gate.getOnBackPressedDispatcher().onBackPressed());
        await(this::resumed);
        assertFalse(lock.enabled());
        AppLockTestUi.assertNoOrphanPrompt();
    }

    @Test
    public void cancelingAccessDuringStartupDoesNotLeaveADialogOverTheLauncher() throws Exception {
        var gate = lockedGate();
        main(() -> gate.getOnBackPressedDispatcher().onBackPressed());
        await(() -> !resumed() && gate() == null);
        AppLockTestUi.assertNoOrphanPrompt();
        assertTrue(lock.locked());
        context.startActivity(AppNavigation.open(context));
        await(() -> gate() != null);
        assertTrue(lock.locked());
        main(
                () ->
                        assertEquals(
                                View.INVISIBLE,
                                original.getWindow().getDecorView().getVisibility()));
    }

    @Test
    public void rotationRetainsTheAttemptAndTheSingleGate() throws Exception {
        var first = lockedGate();
        var before = model(first);
        await(() -> model(first).attempt.active());
        main(first::recreate);
        await(() -> gate() != null && gate() != first);
        var after = gate();
        assertSame(before, model(after));
        assertTrue(model(after).attempt.active());
        main(
                () ->
                        assertEquals(
                                View.INVISIBLE,
                                original.getWindow().getDecorView().getVisibility()));
    }

    @Test
    public void screenOffInvalidatesEnrollmentEvenBeforeProtectionIsEnabled() throws Exception {
        security();
        scenario.onActivity(a -> a.findViewById(R.id.settings_app_lock_enabled).performClick());
        await(() -> gate() != null);
        var gate = gate();
        var model = model(gate);
        await(() -> model(gate).attempt.active());
        AppLockTestUi.waitForNativePrompt();
        long old = lock.epoch();
        main(lock::screenOff);
        await(() -> gate.isFinishing() || gate.isDestroyed() || !model(gate).attempt.active());
        main(() -> assertFalse(lock.authenticated(gate, old, UnlockActivity.ENABLE)));
        assertFalse(lock.enabled());
        AppLockTestUi.assertNoOrphanPrompt();
    }

    @Test
    public void aBackgroundOrWrongOwnerCannotCommitAuthentication() throws Exception {
        var gate = lockedGate();
        long epoch = lock.epoch();
        main(() -> assertFalse(lock.authenticated(original, epoch, UnlockActivity.UNLOCK)));
        InstrumentationRegistry.getInstrumentation()
                .getUiAutomation()
                .performGlobalAction(
                        android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME);
        await(() -> gate() == null);
        main(
                () -> {
                    assertFalse(lock.authenticated(gate, epoch, UnlockActivity.UNLOCK));
                    assertFalse(gate.canReportAuthenticationFailure());
                });
        assertTrue(lock.locked());
    }

    @Test
    public void duplicateGateCannotReplaceTheActiveOwner() throws Exception {
        var gate = lockedGate();
        context.startActivity(
                UnlockActivity.intent(context, UnlockActivity.UNLOCK)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        Thread.sleep(600);
        assertSame(gate, gate());
        main(() -> assertTrue(lock.ownsAuthentication(gate)));
    }

    @Test
    public void shortAppSwitchPreservesGraceAndImmediateModeRequiresOneGate() throws Exception {
        Assume.assumeTrue(nativeChecks());
        Assume.assumeTrue(lock.deviceSecure());
        lockedGate();
        finishAuthenticated("grace_unlock");
        await(this::resumed);
        var browser = original.browserTabs.active().view;
        ProxyEngine engine = Session.get(context).engine;
        main(() -> lock.setTimeout(30000));
        InstrumentationRegistry.getInstrumentation()
                .getUiAutomation()
                .performGlobalAction(
                        android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME);
        await(this::stopped);
        context.startActivity(AppNavigation.open(context));
        await(this::resumed);
        assertNull(gate());
        assertFalse(lock.locked());
        main(() -> lock.setTimeout(0));
        InstrumentationRegistry.getInstrumentation()
                .getUiAutomation()
                .performGlobalAction(
                        android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME);
        await(this::stopped);
        context.startActivity(AppNavigation.open(context));
        await(() -> gate() != null);
        assertTrue(lock.locked());
        main(
                () ->
                        assertEquals(
                                View.INVISIBLE,
                                original.getWindow().getDecorView().getVisibility()));
        finishAuthenticated("grace_return");
        await(this::resumed);
        assertNull(gate());
        scenario.onActivity(a -> assertSame(browser, a.browserTabs.active().view));
        assertSame(engine, Session.get(context).engine);
    }

    @Test
    public void lateSuccessFromADestroyedGateCannotUnlockItsReplacement() throws Exception {
        var first = lockedGate();
        AppLockTestUi.waitForNativePrompt();
        long old = lock.epoch();
        main(first::finish);
        await(() -> gate() != null && gate() != first);
        main(() -> assertFalse(lock.authenticated(first, old, UnlockActivity.UNLOCK)));
        assertTrue(lock.locked());
        main(
                () ->
                        assertEquals(
                                View.INVISIBLE,
                                original.getWindow().getDecorView().getVisibility()));
    }

    @Test
    public void realImmediateModeReauthenticationDoesNotInsertAnExtraUnlock() throws Exception {
        Assume.assumeTrue(nativeChecks());
        lockedGate();
        phase("immediate_unlock");
        await(this::resumed);
        assertFalse(lock.locked());
        security();
        scenario.onActivity(a -> a.findViewById(R.id.settings_app_lock_enabled).performClick());
        await(() -> gate() != null);
        assertFalse(lock.locked());
        phase("immediate_disable");
        await(this::resumed);
        AppLockTestUi.assertNoOrphanPrompt();
        assertFalse(lock.enabled());
        assertNull(gate());
    }

    @Test
    public void systemPromptCancellationKeepsTheWorkspaceLockedAndAllowsOneRetry()
            throws Exception {
        Assume.assumeTrue(nativeChecks());
        var gate = lockedGate();
        await(() -> model(gate).attempt.active());
        phase("system_cancel");
        await(() -> !model(gate).attempt.active());
        assertTrue(lock.locked());
        assertSame(gate, gate());
        main(() -> gate.findViewById(R.id.app_lock_unlock).performClick());
        await(() -> model(gate).attempt.active());
        phase("retry_success");
        await(this::resumed);
        AppLockTestUi.assertNoOrphanPrompt();
        assertFalse(lock.locked());
        assertNull(gate());
    }

    @Test
    public void realFingerprintCompletesAfterRotationWithoutASecondGate() throws Exception {
        Assume.assumeTrue(nativeChecks());
        var gate = lockedGate();
        var state = model(gate);
        await(() -> model(gate).attempt.active());
        main(gate::recreate);
        await(() -> gate() != null && gate() != gate);
        assertSame(state, model(gate()));
        phase("rotation_success");
        await(this::resumed);
        AppLockTestUi.assertNoOrphanPrompt();
        assertFalse(lock.locked());
        assertNull(gate());
    }

    @Test
    public void wrongFingerprintThenCorrectFingerprintUsesTheSameAttempt() throws Exception {
        Assume.assumeTrue(nativeChecks());
        var gate = lockedGate();
        var state = model(gate);
        await(() -> model(gate).attempt.active());
        phase("wrong_finger");
        await(
                () ->
                        context.getString(R.string.app_lock_try_again)
                                .equals(Objects.toString(model(gate).message, "")));
        assertTrue(lock.locked());
        assertSame(gate, gate());
        phase("correct_finger");
        await(this::resumed);
        AppLockTestUi.assertNoOrphanPrompt();
        assertFalse(lock.locked());
        assertNull(gate());
    }
}

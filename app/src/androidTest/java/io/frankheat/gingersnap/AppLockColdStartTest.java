package io.frankheat.gingersnap;

import android.app.Activity;
import android.content.*;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.*;
import org.junit.*;
import org.junit.runner.RunWith;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

/** Run in a fresh instrumentation process to include first Activity locale setup. */
@RunWith(AndroidJUnit4.class)
public class AppLockColdStartTest {
    private final AtomicInteger created = new AtomicInteger();
    private final ActivityLifecycleCallback lifecycle =
            (activity, stage) -> {
                if (activity instanceof UnlockActivity && stage == Stage.CREATED)
                    created.incrementAndGet();
            };
    private SharedPreferences preferences;
    private Map<String, ?> saved;
    private final List<Stage> stages =
            List.of(Stage.RESUMED, Stage.STARTED, Stage.PAUSED, Stage.STOPPED, Stage.CREATED);

    @After
    public void cleanup() {
        AppLockTestUi.cancelNativePrompt();
        ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(lifecycle);
        if (preferences == null) return;
        preferences.edit().putBoolean("enabled", false).commit();
        main(
                () -> {
                    for (var stage : stages)
                        for (Activity a :
                                List.copyOf(
                                        ActivityLifecycleMonitorRegistry.getInstance()
                                                .getActivitiesInStage(stage)))
                            if (a instanceof UnlockActivity || a instanceof MainActivity)
                                a.finish();
                });
        var edit = preferences.edit().clear();
        for (var entry : saved.entrySet()) {
            if (entry.getValue() instanceof Boolean b) edit.putBoolean(entry.getKey(), b);
            if (entry.getValue() instanceof Long l) edit.putLong(entry.getKey(), l);
        }
        edit.commit();
        AppLockTestUi.assertNoOrphanPrompt();
    }

    private void main(Runnable action) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(action);
    }

    private int gates() {
        var count = new AtomicInteger();
        main(
                () -> {
                    for (var stage : stages)
                        for (Activity a :
                                ActivityLifecycleMonitorRegistry.getInstance()
                                        .getActivitiesInStage(stage))
                            if (a instanceof UnlockActivity && !a.isFinishing())
                                count.incrementAndGet();
                });
        return count.get();
    }

    @Test
    public void freshLauncherStartCreatesExactlyOneAuthenticationActivity() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        preferences = context.getSharedPreferences("app_lock", 0);
        saved = preferences.getAll();
        preferences.edit().putBoolean("enabled", true).putLong("timeout", 60000).commit();
        AppLock.get(context).lock();
        ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(lifecycle);
        context.startActivity(
                context.getPackageManager()
                        .getLaunchIntentForPackage(context.getPackageName())
                        .addFlags(
                                Intent.FLAG_ACTIVITY_NEW_TASK
                                        | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
        long end = System.currentTimeMillis() + 10000;
        while (gates() == 0 && System.currentTimeMillis() < end) Thread.sleep(50);
        assertTrue(gates() > 0);
        Thread.sleep(800);
        assertEquals("More than one authentication screen was created", 1, created.get());
        assertEquals("More than one authentication screen was stacked", 1, gates());
    }
}

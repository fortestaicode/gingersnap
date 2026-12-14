package io.frankheat.gingersnap;

import android.app.*;
import android.content.*;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.*;
import org.junit.*;
import org.junit.runner.RunWith;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class ProxyNotificationReturnTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;
    private MainActivity original;
    private android.webkit.WebView browser;
    private Context context;
    private Session session;

    @Before
    public void open() throws Exception {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        session = Session.get(context);
        scenario = ActivityScenario.launch(MainActivity.class);
        scenario.onActivity(
                a -> {
                    original = a;
                    ((com.google.android.material.bottomnavigation.BottomNavigationView)
                                    a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_browser);
                    browser = a.browserTabs.active().view;
                });
        await(() -> session.engine.running() && notice() != null);
        scenario.onActivity(a -> browser = a.browserTabs.active().view);
    }

    @After
    public void close() {
        InstrumentationRegistry.getInstrumentation()
                .runOnMainSync(
                        () -> {
                            for (var stage : List.of(Stage.RESUMED, Stage.STARTED, Stage.STOPPED))
                                for (Activity a :
                                        List.copyOf(
                                                ActivityLifecycleMonitorRegistry.getInstance()
                                                        .getActivitiesInStage(stage)))
                                    if (a instanceof MainActivity && a != original) a.finish();
                        });
        if (scenario != null) scenario.close();
        context.stopService(new Intent(context, ProxyService.class));
    }

    private Notification notice() {
        return Arrays.stream(
                        context.getSystemService(NotificationManager.class)
                                .getActiveNotifications())
                .filter(n -> n.getId() == 1)
                .map(n -> n.getNotification())
                .findFirst()
                .orElse(null);
    }

    private MainActivity resumed() {
        var result = new AtomicReference<MainActivity>();
        InstrumentationRegistry.getInstrumentation()
                .runOnMainSync(
                        () -> {
                            for (Activity activity :
                                    ActivityLifecycleMonitorRegistry.getInstance()
                                            .getActivitiesInStage(Stage.RESUMED))
                                if (activity instanceof MainActivity main) result.set(main);
                        });
        return result.get();
    }

    private void await(BooleanSupplier ready) throws Exception {
        long until = System.currentTimeMillis() + 8000;
        while (System.currentTimeMillis() < until) {
            if (ready.getAsBoolean()) return;
            Thread.sleep(30);
        }
        assertTrue("Notification return did not settle", ready.getAsBoolean());
    }

    private void tapAndCheck() throws Exception {
        ProxyEngine engine = session.engine;
        int port = engine.port();
        notice().contentIntent.send();
        await(() -> resumed() != null);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(300);
        assertSame(
                "Notification created another activity instead of resuming the existing browser",
                original,
                resumed());
        scenario.onActivity(
                a ->
                        assertSame(
                                "Notification replaced the active WebView",
                                browser,
                                a.browserTabs.active().view));
        assertSame(engine, session.engine);
        assertTrue(engine.running());
        assertEquals(port, engine.port());
    }

    @Test
    public void repeatedNotificationTapsReuseTheForegroundBrowser() throws Exception {
        for (int i = 0; i < 3; i++) tapAndCheck();
    }

    @Test
    public void notificationRestoresTheBackgroundBrowserWithoutCreatingAnotherActivity()
            throws Exception {
        InstrumentationRegistry.getInstrumentation()
                .getUiAutomation()
                .performGlobalAction(
                        android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME);
        await(() -> resumed() == null);
        tapAndCheck();
    }
}

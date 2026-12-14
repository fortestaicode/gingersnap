package io.frankheat.gingersnap;

import android.app.NotificationManager;
import android.content.*;
import androidx.core.content.ContextCompat;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import org.junit.runner.RunWith;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class ProxyLifecycleAuditTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();
    private Session session;
    private Context context;
    private ActivityScenario<MainActivity> scenario;

    @Before
    public void open() throws Exception {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        session = Session.get(context);
        scenario = ActivityScenario.launch(MainActivity.class);
        await(() -> session.engine.running() && notification());
    }

    @After
    public void close() {
        if (scenario != null) scenario.close();
        context.stopService(new Intent(context, ProxyService.class));
    }

    private void await(BooleanSupplier ready) throws Exception {
        long deadline = System.currentTimeMillis() + 10000;
        while (System.currentTimeMillis() < deadline) {
            if (ready.getAsBoolean()) return;
            Thread.sleep(40);
        }
        assertTrue("Proxy lifecycle did not settle: " + session.error, ready.getAsBoolean());
    }

    private boolean notification() {
        return Arrays.stream(
                        context.getSystemService(NotificationManager.class)
                                .getActiveNotifications())
                .anyMatch(n -> n.getId() == 1);
    }

    @Test
    public void lateForegroundStartsAfterDisableDoNotCrashOrStopTheFinalEnable() throws Exception {
        long previousMode = session.proxyModeVersion();
        session.changeProxyEnabled(false).get(10, TimeUnit.SECONDS);
        context.stopService(new Intent(context, ProxyService.class));
        await(() -> !notification());
        for (int i = 0; i < 8; i++) {
            ContextCompat.startForegroundService(context, new Intent(context, ProxyService.class));
            context.startService(
                    new Intent(context, ProxyService.class)
                            .setAction("STOP")
                            .putExtra(ProxyService.MODE_VERSION, previousMode));
        }
        await(() -> !session.proxyEnabled());
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        session.changeProxyEnabled(true).get(10, TimeUnit.SECONDS);
        ProxyService.start(context);
        await(() -> session.engine.running() && notification());
        Thread.sleep(6000);
        assertTrue(
                "An old stop destroyed the latest listener; enabled=" + session.proxyEnabled(),
                session.engine.running());
        assertTrue(session.proxyEnabled());
        assertTrue(notification());
    }

    @Test
    public void enablingClaimsForegroundBeforeTheUserLeavesWhileNetworkWorkIsBusy()
            throws Exception {
        session.changeProxyEnabled(false).get(10, TimeUnit.SECONDS);
        context.stopService(new Intent(context, ProxyService.class));
        await(() -> !notification());
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        session.proxyControlExecutor()
                .execute(
                        () -> {
                            entered.countDown();
                            try {
                                release.await(10, TimeUnit.SECONDS);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                        });
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        try {
            scenario.onActivity(
                    a -> {
                        ((com.google.android.material.bottomnavigation.BottomNavigationView)
                                        a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_settings);
                        SettingsTestNavigation.click(a, R.id.settings_proxy_enabled);
                    });
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED);
            await(this::notification);
            assertFalse("Control operation should still be blocked", session.engine.running());
        } finally {
            release.countDown();
        }
        await(() -> session.engine.running() && notification());
        scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED);
        assertTrue(session.proxyEnabled());
    }

    @Test
    public void proxyServiceStartupDoesNotWaitForRepeaterWorkers() throws Exception {
        context.stopService(new Intent(context, ProxyService.class));
        await(() -> !notification());
        session.engine.stop();
        var entered = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        try {
            for (int i = 0; i < 2; i++)
                session.io.execute(
                        () -> {
                            entered.countDown();
                            try {
                                release.await(10, TimeUnit.SECONDS);
                            } catch (InterruptedException e) {
                                Thread.currentThread().interrupt();
                            }
                        });
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            ProxyService.start(context);
            await(() -> session.engine.running() && notification());
            assertEquals(1, release.getCount());
        } finally {
            release.countDown();
        }
    }

    @Test
    public void destructionOfAnOlderServiceCannotStopANewerOwnerOfTheSameProxy() {
        var engine = session.engine;
        long mode = session.proxyModeVersion();
        long older = session.claimProxyService(), newer = session.claimProxyService();
        session.releaseProxyService(older, mode, engine);
        assertTrue("Old service stopped the current listener", engine.running());
        session.releaseProxyService(newer, mode, engine);
        assertFalse(engine.running());
    }

    @Test
    public void theCurrentNotificationStopActionStillDisablesTheProxy() throws Exception {
        await(
                () ->
                        Arrays.stream(
                                        context.getSystemService(NotificationManager.class)
                                                .getActiveNotifications())
                                .anyMatch(
                                        n ->
                                                n.getId() == 1
                                                        && n.getNotification().actions != null
                                                        && n.getNotification().actions.length > 0));
        var notice =
                Arrays.stream(
                                context.getSystemService(NotificationManager.class)
                                        .getActiveNotifications())
                        .filter(n -> n.getId() == 1)
                        .findFirst()
                        .orElseThrow();
        notice.getNotification().actions[0].actionIntent.send();
        await(() -> !session.proxyEnabled() && !session.engine.running() && !notification());
    }

    @Test
    public void portChangesRefreshTheExistingNotificationWhileTheActivityIsStopped()
            throws Exception {
        int previous = session.proxyPort(), port;
        try (var free =
                new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            port = free.getLocalPort();
        }
        try {
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED);
            session.changeProxyPort(port).get(10, TimeUnit.SECONDS);
            await(
                    () ->
                            Arrays.stream(
                                            context.getSystemService(NotificationManager.class)
                                                    .getActiveNotifications())
                                    .anyMatch(
                                            n ->
                                                    n.getId() == 1
                                                            && Objects.toString(
                                                                            n.getNotification()
                                                                                    .extras
                                                                                    .getCharSequence(
                                                                                            android
                                                                                                    .app
                                                                                                    .Notification
                                                                                                    .EXTRA_TEXT),
                                                                            "")
                                                                    .contains(":" + port)));
            assertTrue(session.engine.running());
        } finally {
            session.changeProxyPort(previous).get(10, TimeUnit.SECONDS);
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED);
        }
    }
}

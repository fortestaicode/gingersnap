package io.frankheat.gingersnap;

import android.app.*;
import android.content.*;
import android.content.res.Configuration;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import org.junit.runner.RunWith;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class ProxyNotificationConfigurationTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();
    private Context context;
    private Session session;
    private ActivityScenario<MainActivity> scenario;
    private String night;

    @Before
    public void open() throws Exception {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        session = Session.get(context);
        night = shell("cmd uimode night").trim();
        night = night.substring(night.lastIndexOf(' ') + 1);
        scenario = ActivityScenario.launch(MainActivity.class);
        await(() -> session.engine.running() && runningNotice());
    }

    @After
    public void close() throws Exception {
        try {
            if (night != null) shell("cmd uimode night " + night);
        } finally {
            if (scenario != null) scenario.close();
            context.stopService(new Intent(context, ProxyService.class));
        }
    }

    private String shell(String command) throws Exception {
        try (var descriptor =
                        InstrumentationRegistry.getInstrumentation()
                                .getUiAutomation()
                                .executeShellCommand(command);
                var stream = new java.io.FileInputStream(descriptor.getFileDescriptor())) {
            var bytes = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int count;
            while ((count = stream.read(buffer)) != -1) bytes.write(buffer, 0, count);
            return bytes.toString("UTF-8");
        }
    }

    private void await(BooleanSupplier ready) throws Exception {
        long until = System.currentTimeMillis() + 10000;
        while (System.currentTimeMillis() < until) {
            if (ready.getAsBoolean()) return;
            Thread.sleep(40);
        }
        assertTrue("Notification did not reflect the listener: " + notice(), ready.getAsBoolean());
    }

    private android.app.Notification notice() {
        return Arrays.stream(
                        context.getSystemService(NotificationManager.class)
                                .getActiveNotifications())
                .filter(n -> n.getId() == 1)
                .map(n -> n.getNotification())
                .findFirst()
                .orElse(null);
    }

    private boolean runningNotice() {
        var n = notice();
        return n != null
                && Objects.toString(n.extras.getCharSequence(Notification.EXTRA_TEXT), "")
                        .contains(":" + session.engine.port())
                && n.actions != null
                && n.actions.length == 1;
    }

    private boolean darkTheme() {
        return (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    private void toggleTheme() throws Exception {
        // The selected policy can be automatic. Toggle the effective configuration so the
        // service receives a real configuration change, then wait for notification delivery.
        boolean dark = darkTheme();
        shell("cmd uimode night " + (dark ? "no" : "yes"));
        await(() -> darkTheme() != dark);
        await(this::runningNotice);
    }

    @Test
    public void themeChangeKeepsTheLiveNotificationAndProxyWhileBackgrounded() throws Exception {
        ProxyEngine engine = session.engine;
        int port = engine.port();
        scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED);
        toggleTheme();
        assertSame(engine, session.engine);
        assertTrue(engine.running());
        assertEquals(port, engine.port());
        assertTrue("Theme restored a stale foreground notification: " + notice(), runningNotice());
        // A fresh connection must still be accepted by the same listener.
        try (var socket = new java.net.Socket("127.0.0.1", port)) {
            assertTrue(socket.isConnected());
        }
    }

    @Test
    public void configurationRefreshRepairsARepostedStartupNotification() throws Exception {
        scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED);
        // Model a system repost of the initial foreground notification while the service's
        // address cache already contains the running listener.
        var stale =
                Notification.Builder.recoverBuilder(context, notice())
                        .setContentText(context.getString(R.string.proxy_starting))
                        .setActions(new Notification.Action[0])
                        .build();
        context.getSystemService(NotificationManager.class).notify(1, stale);
        await(() -> !runningNotice());
        toggleTheme();
        assertTrue("Configuration retained the startup notification", runningNotice());
        assertTrue(session.engine.running());
    }

    @Test
    public void batterySaverKeepsTheListenerAndWorkingStopAction() throws Exception {
        // Leave an existing shell battery simulation untouched.
        Assume.assumeFalse(shell("dumpsys battery").contains("UPDATES STOPPED"));
        var power = context.getSystemService(android.os.PowerManager.class);
        boolean previous = power.isPowerSaveMode();
        ProxyEngine engine = session.engine;
        try {
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED);
            shell("cmd uimode night auto");
            shell("cmd battery unplug");
            shell("cmd power set-mode 1");
            await(power::isPowerSaveMode);
            Thread.sleep(1500);
            assertSame(engine, session.engine);
            assertTrue(engine.running());
            assertTrue("Battery saver left a stale notification", runningNotice());
            notice().actions[0].actionIntent.send();
            await(() -> !session.proxyEnabled() && !engine.running() && notice() == null);
        } finally {
            shell("cmd power set-mode " + (previous ? "1" : "0"));
            shell("cmd battery reset");
        }
    }

    @Test
    public void aPortUpdateRemainsInTheNotificationAfterThemeChange() throws Exception {
        int previous = session.proxyPort(), port;
        try (var free =
                new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            port = free.getLocalPort();
        }
        try {
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED);
            session.changeProxyPort(port).get(10, TimeUnit.SECONDS);
            await(this::runningNotice);
            toggleTheme();
            assertTrue("Theme lost the new listener address", runningNotice());
            assertEquals(port, session.engine.port());
            assertTrue(session.engine.running());
        } finally {
            session.changeProxyPort(previous).get(10, TimeUnit.SECONDS);
        }
    }
}

package io.frankheat.gingersnap;

import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.*;
import org.junit.runner.RunWith;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class ProxyAutostartTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();

    @Test
    public void openingAppAndSwitchingProjectsStartsTheProxyWithoutButton() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Session session = Session.get(context);
        session.engine.stop();
        try (var activity = ActivityScenario.launch(MainActivity.class)) {
            awaitRunning(session);
            assertTrue(session.engine.running());
            String first = session.projectId();
            var second = session.createProject("Autostart fixture").get(10, TimeUnit.SECONDS);
            try {
                session.openProject(second.id()).get(10, TimeUnit.SECONDS);
                awaitRunning(session);
                assertEquals(second.id(), session.projectId());
                activity.recreate();
                awaitRunning(session);
                assertTrue(session.engine.running());
                context.startService(
                        new android.content.Intent(context, ProxyService.class).setAction("STOP"));
                long end = System.currentTimeMillis() + 5000;
                while (session.engine.running() && System.currentTimeMillis() < end)
                    Thread.sleep(50);
                Thread.sleep(300);
                assertFalse(
                        "Notification stop must not immediately restart", session.engine.running());
                assertFalse(session.proxyEnabled());
                activity.moveToState(androidx.lifecycle.Lifecycle.State.CREATED);
                activity.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED);
                awaitRunning(session);
                assertTrue(session.proxyEnabled());
            } finally {
                session.openProject(first).get(10, TimeUnit.SECONDS);
                session.deleteProject(second.id()).get(10, TimeUnit.SECONDS);
            }
        } finally {
            context.stopService(new android.content.Intent(context, ProxyService.class));
        }
    }

    @Test
    public void startupPreferenceDefaultsOnAndIsIndependentFromTheCurrentMode() {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String name = "proxy-startup-" + java.util.UUID.randomUUID();
        try {
            AppSettings settings = new AppSettings(context, name);
            assertTrue(settings.proxyAutoStart());
            settings.setProxyEnabled(false);
            assertTrue(settings.proxyAutoStart());
            settings.setProxyAutoStart(false);
            assertFalse(new AppSettings(context, name).proxyAutoStart());
            settings.setProxyEnabled(true);
            assertFalse(settings.proxyAutoStart());
            settings.setProxyAutoStart(true);
            assertTrue(new AppSettings(context, name).proxyAutoStart());
        } finally {
            context.deleteSharedPreferences(name);
        }
    }

    @Test
    public void changingStartupPreferenceDoesNotToggleTheRunningProxy() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Session session = Session.get(context);
        AppSettings settings = new AppSettings(context);
        String owner = session.projectId();
        try (var activity = ActivityScenario.launch(MainActivity.class)) {
            awaitRunning(session);
            activity.onActivity(
                    a -> {
                        ((com.google.android.material.bottomnavigation.BottomNavigationView)
                                        a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_settings);
                        SettingsTestNavigation.ensure(a, R.id.settings_proxy_auto_start);
                        ((com.google.android.material.materialswitch.MaterialSwitch)
                                        a.findViewById(R.id.settings_proxy_auto_start))
                                .performClick();
                    });
            assertFalse(settings.proxyAutoStart());
            assertTrue(session.proxyEnabled());
            assertTrue(session.engine.running());
            activity.recreate();
            awaitRunning(session);
            session.closeProject().get(10, TimeUnit.SECONDS);
            session.openProject(owner).get(10, TimeUnit.SECONDS);
            Thread.sleep(300);
            assertFalse(session.proxyEnabled());
            assertFalse(session.engine.running());
            session.changeProxyEnabled(true).get(10, TimeUnit.SECONDS);
            awaitRunning(session);
            activity.moveToState(androidx.lifecycle.Lifecycle.State.CREATED);
            activity.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED);
            assertTrue(session.engine.running());
            session.closeProject().get(10, TimeUnit.SECONDS);
            session.openProject(owner).get(10, TimeUnit.SECONDS);
            Thread.sleep(300);
            assertFalse(session.proxyEnabled());
            assertFalse(session.engine.running());
            activity.onActivity(
                    a -> {
                        SettingsTestNavigation.ensure(a, R.id.settings_proxy_auto_start);
                        a.findViewById(R.id.settings_proxy_auto_start).performClick();
                    });
            assertTrue(settings.proxyAutoStart());
            assertFalse(session.engine.running());
            session.closeProject().get(10, TimeUnit.SECONDS);
            session.openProject(owner).get(10, TimeUnit.SECONDS);
            awaitRunning(session);
            session.changeProxyEnabled(false).get(10, TimeUnit.SECONDS);
            activity.recreate();
            assertFalse(session.proxyEnabled());
            assertFalse(session.engine.running());
            session.closeProject().get(10, TimeUnit.SECONDS);
            session.openProject(owner).get(10, TimeUnit.SECONDS);
            awaitRunning(session);
        } finally {
            context.stopService(new android.content.Intent(context, ProxyService.class));
        }
    }

    private void awaitRunning(Session session) throws Exception {
        long end = System.currentTimeMillis() + 10000;
        while (!session.engine.running() && System.currentTimeMillis() < end) Thread.sleep(50);
        assertTrue("Proxy starts automatically", session.engine.running());
    }
}

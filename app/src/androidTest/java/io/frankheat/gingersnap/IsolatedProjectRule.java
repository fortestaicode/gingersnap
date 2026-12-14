package io.frankheat.gingersnap;

import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.rules.ExternalResource;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** UI tests must never capture traffic or save temporary browser URLs into the user's project. */
public final class IsolatedProjectRule extends ExternalResource {
    private BrowserPreferences browserPreferences;
    private boolean saveHistory, proxyWasEnabled, hadProxyPreference;
    private boolean hadAutoStartPreference, proxyWasAutoStart, hadAppLock, appLockWasEnabled;
    private Session session;
    private String original, fixture;
    private String historyOptions;
    private String toolOrder;
    private java.util.Set<String> toolVisible;

    @Override
    protected void before() throws Throwable {
        var lockPreferences =
                InstrumentationRegistry.getInstrumentation()
                        .getTargetContext()
                        .getSharedPreferences("app_lock", 0);
        hadAppLock = lockPreferences.contains("enabled");
        appLockWasEnabled = lockPreferences.getBoolean("enabled", false);
        lockPreferences.edit().putBoolean("enabled", false).commit();
        session = Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        session.ready.get(20, TimeUnit.SECONDS);
        var appPreferences =
                InstrumentationRegistry.getInstrumentation()
                        .getTargetContext()
                        .getSharedPreferences("settings", 0);
        hadAutoStartPreference = appPreferences.contains("proxy_auto_start");
        proxyWasAutoStart = appPreferences.getBoolean("proxy_auto_start", true);
        appPreferences.edit().putBoolean("proxy_auto_start", true).commit();
        hadProxyPreference = appPreferences.contains("proxy_enabled");
        proxyWasEnabled = appPreferences.getBoolean("proxy_enabled", true);
        appPreferences.edit().putBoolean("proxy_enabled", true).commit();
        historyOptions = appPreferences.getString("history_query_options", null);
        appPreferences.edit().remove("history_query_options").commit();
        toolOrder = appPreferences.getString("tools_order", null);
        var savedTools = appPreferences.getStringSet("tools_visible", null);
        toolVisible = savedTools == null ? null : new java.util.HashSet<>(savedTools);
        new AppSettings(InstrumentationRegistry.getInstrumentation().getTargetContext())
                .setToolLayout(ToolLayout.defaults());
        browserPreferences =
                new BrowserPreferences(
                        InstrumentationRegistry.getInstrumentation().getTargetContext());
        saveHistory = browserPreferences.saveHistory();
        browserPreferences.setSaveHistory(false);
        original = session.projectId();
        fixture =
                session.createProject("Automated test " + UUID.randomUUID())
                        .get(10, TimeUnit.SECONDS)
                        .id();
        session.openProject(fixture).get(10, TimeUnit.SECONDS);
    }

    @Override
    protected void after() {
        try {
            session.flush().get(10, TimeUnit.SECONDS);
            if (original.isEmpty()) session.closeProject().get(10, TimeUnit.SECONDS);
            else session.openProject(original).get(10, TimeUnit.SECONDS);
            session.deleteProject(fixture).get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new AssertionError("Could not restore the original project after testing", e);
        } finally {
            var lockEdit =
                    InstrumentationRegistry.getInstrumentation()
                            .getTargetContext()
                            .getSharedPreferences("app_lock", 0)
                            .edit();
            if (hadAppLock) lockEdit.putBoolean("enabled", appLockWasEnabled);
            else lockEdit.remove("enabled");
            lockEdit.commit();
            var edit =
                    InstrumentationRegistry.getInstrumentation()
                            .getTargetContext()
                            .getSharedPreferences("settings", 0)
                            .edit();
            if (hadAutoStartPreference) edit.putBoolean("proxy_auto_start", proxyWasAutoStart);
            else edit.remove("proxy_auto_start");
            if (hadProxyPreference) edit.putBoolean("proxy_enabled", proxyWasEnabled);
            else edit.remove("proxy_enabled");
            if (historyOptions == null) edit.remove("history_query_options");
            else edit.putString("history_query_options", historyOptions);
            if (toolOrder == null) edit.remove("tools_order");
            else edit.putString("tools_order", toolOrder);
            if (toolVisible == null) edit.remove("tools_visible");
            else edit.putStringSet("tools_visible", toolVisible);
            edit.commit();
            InstrumentationRegistry.getInstrumentation()
                    .getTargetContext()
                    .getSharedPreferences("browser_settings", 0)
                    .edit()
                    .putBoolean("save_history", saveHistory)
                    .commit();
        }
    }
}

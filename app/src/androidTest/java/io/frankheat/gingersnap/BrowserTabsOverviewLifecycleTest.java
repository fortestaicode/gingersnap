package io.frankheat.gingersnap;

import android.view.View;
import android.view.inspector.WindowInspector;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import org.junit.runner.RunWith;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class BrowserTabsOverviewLifecycleTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();

    private <T> T read(ActivityScenario<MainActivity> scenario, Function<MainActivity, T> action) {
        var value = new AtomicReference<T>();
        scenario.onActivity(a -> value.set(action.apply(a)));
        return value.get();
    }

    private void await(BooleanSupplier ready) throws Exception {
        long end = System.currentTimeMillis() + 6000;
        while (System.currentTimeMillis() < end) {
            if (ready.getAsBoolean()) return;
            Thread.sleep(30);
        }
        assertTrue("Overview did not settle", ready.getAsBoolean());
    }

    @Test
    public void duplicateOpenAndOldDismissalCannotClearTheNewWindow() throws Exception {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a -> {
                        a.findViewById(R.id.browser_tabs).performClick();
                        var first = a.tabOverviewDialog();
                        assertNotNull(first);
                        a.findViewById(R.id.browser_tabs).performClick();
                        assertSame(first, a.tabOverviewDialog());
                        first.dismiss();
                        a.findViewById(R.id.browser_tabs).performClick();
                        var second = a.tabOverviewDialog();
                        assertNotNull(second);
                        assertNotSame(first, second);
                        first.dismiss();
                        assertSame(second, a.tabOverviewDialog());
                        assertTrue(second.isShowing());
                        RecyclerView list = second.findViewById(R.id.browser_tabs_list);
                        assertNotNull(list.getAdapter());
                    });
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(
                    a -> {
                        assertTrue(a.tabOverviewDialog().isShowing());
                        RecyclerView list =
                                a.tabOverviewDialog().findViewById(R.id.browser_tabs_list);
                        assertEquals(a.browserTabs.tabs().size(), list.getAdapter().getItemCount());
                    });
        }
    }

    @Test
    public void staleCloseCommandsCannotChangeAReopenedProjectBeforeUiRefresh() throws Exception {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            var session =
                    Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
            scenario.onActivity(
                    a -> {
                        a.browserTabs.newTab("", true);
                        a.findViewById(R.id.browser_tabs).performClick();
                    });
            await(
                    () ->
                            read(
                                    scenario,
                                    a -> {
                                        RecyclerView list =
                                                a.tabOverviewDialog()
                                                        .findViewById(R.id.browser_tabs_list);
                                        return list.getChildCount() > 0;
                                    }));
            var oldWindow = read(scenario, MainActivity::tabOverviewDialog);
            View oldCard =
                    read(
                            scenario,
                            a -> {
                                RecyclerView list = oldWindow.findViewById(R.id.browser_tabs_list);
                                return list.getChildAt(0);
                            });
            View oldClose =
                    read(
                            scenario,
                            a ->
                                    oldCard.findViewWithTag(
                                            oldCard.getTag()
                                                    .toString()
                                                    .replace("select:", "close:")));
            scenario.onActivity(a -> oldWindow.findViewById(R.id.tabs_options).performClick());
            RepeaterUi.click("Close all tabs");
            var confirmation =
                    read(
                            scenario,
                            a ->
                                    WindowInspector.getGlobalWindowViews().stream()
                                            .filter(
                                                    v ->
                                                            v.findViewById(android.R.id.button1)
                                                                    != null)
                                            .findFirst()
                                            .orElseThrow());
            View staleConfirm = confirmation.findViewById(android.R.id.button1);
            scenario.onActivity(
                    a -> {
                        var ids = a.browserTabs.tabs().stream().map(t -> t.id).toList();
                        String selected = a.browserTabs.active().id, owner = session.projectId();
                        long version = session.projectVersion();
                        try {
                            session.closeProject().get(10, TimeUnit.SECONDS);
                            session.openProject(owner).get(10, TimeUnit.SECONDS);
                        } catch (Exception error) {
                            throw new AssertionError(error);
                        }
                        assertTrue(session.projectVersion() > version);
                        // Deliver actions before MainActivity's delayed project binding executes.
                        staleConfirm.performClick();
                        assertEquals(ids, a.browserTabs.tabs().stream().map(t -> t.id).toList());
                        assertNotNull(oldClose);
                        oldClose.performClick();
                        oldCard.performClick();
                        assertEquals(ids, a.browserTabs.tabs().stream().map(t -> t.id).toList());
                        assertEquals(selected, a.browserTabs.active().id);
                    });
            await(() -> read(scenario, a -> a.tabOverviewDialog() == null));
            scenario.onActivity(
                    a -> {
                        assertFalse(oldWindow.isShowing());
                        assertFalse(confirmation.isAttachedToWindow());
                        a.findViewById(R.id.browser_tabs).performClick();
                        assertTrue(a.tabOverviewDialog().isShowing());
                    });
        }
    }
}

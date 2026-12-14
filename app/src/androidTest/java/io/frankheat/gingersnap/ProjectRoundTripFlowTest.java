package io.frankheat.gingersnap;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import org.junit.runner.RunWith;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class ProjectRoundTripFlowTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();

    @Test
    public void aLateSnapshotCannotOverwriteTheSameProjectsNewActivation() throws Exception {
        var session = Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        var old = session.activeWorkspace();
        String owner = old.owner();
        session.closeProject().get(10, TimeUnit.SECONDS);
        session.openProject(owner).get(10, TimeUnit.SECONDS);
        var active = session.activeWorkspace();

        Workspace fresh =
                new Workspace("https://fresh.example", "", "", "", null, "", BrowserState.blank());
        session.saveWorkspaceIfCurrent(owner, active.version(), fresh);
        session.saveWorkspaceIfCurrent(owner, old.version(), old.workspace());

        assertEquals(fresh.address(), session.workspace().address());
        session.flush().get(10, TimeUnit.SECONDS);
        session.closeProject().get(10, TimeUnit.SECONDS);
        session.openProject(owner).get(10, TimeUnit.SECONDS);
        assertEquals(fresh.address(), session.workspace().address());
    }

    @Test
    public void returningToTheSameProjectBeforeUiRefreshRebindsItsNewModels() throws Exception {
        var session = Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        String owner = session.projectId(),
                other =
                        session.createProject("Round trip " + UUID.randomUUID())
                                .get(10, TimeUnit.SECONDS)
                                .id();
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            var original = session.repeaterTabs();
            scenario.onActivity(
                    a -> {
                        try {
                            session.openProject(other).get(10, TimeUnit.SECONDS);
                            session.openProject(owner).get(10, TimeUnit.SECONDS);
                        } catch (Exception failure) {
                            throw new AssertionError(failure);
                        }
                    });
            assertNotSame(original, session.repeaterTabs());
            long end = System.currentTimeMillis() + 6000;
            var matches = new AtomicBoolean();
            while (!matches.get() && System.currentTimeMillis() < end) {
                scenario.onActivity(
                        a -> {
                            matches.set(a.repeaterModel() == session.repeaterTabs());
                        });
                Thread.sleep(30);
            }
            assertTrue("UI retained an older session's Repeater model", matches.get());
        } finally {
            session.openProject(owner).get(10, TimeUnit.SECONDS);
            session.deleteProject(other).get(10, TimeUnit.SECONDS);
        }
    }

    @Test
    public void aTapBeforeTheNewProjectIsRenderedCannotSendTheOldDraftIntoIt() throws Exception {
        var session = Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        String owner = session.projectId(),
                other =
                        session.createProject("Stale send " + UUID.randomUUID())
                                .get(10, TimeUnit.SECONDS)
                                .id();
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a -> {
                        ((com.google.android.material.bottomnavigation.BottomNavigationView)
                                        a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_tools);
                        var tools =
                                (com.google.android.material.tabs.TabLayout)
                                        a.findViewById(R.id.tool_tabs);
                        for (int i = 0; i < tools.getTabCount(); i++)
                            if (tools.getTabAt(i).getTag() == ToolLayout.Tool.REPEATER)
                                tools.getTabAt(i).select();
                    });
            var old = session.repeaterTabs();
            scenario.onActivity(
                    a -> {
                        try {
                            session.openProject(other).get(10, TimeUnit.SECONDS);
                        } catch (Exception error) {
                            throw new AssertionError(error);
                        }
                        a.findViewById(R.id.replay_send).performClick();
                        assertFalse(
                                "Old draft was dispatched in the new project", old.selected().busy);
                    });
            session.flush().get(10, TimeUnit.SECONDS);
            assertEquals(0, session.historyCount);
        } finally {
            session.openProject(owner).get(10, TimeUnit.SECONDS);
            session.deleteProject(other).get(10, TimeUnit.SECONDS);
        }
    }

    @Test
    public void renameWindowCannotMutateAReopenedProjectModel() throws Exception {
        var session = Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        String owner = session.projectId();
        var bound = session.repeaterTabs();
        String name = bound.selected().name;
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a -> {
                        ((com.google.android.material.bottomnavigation.BottomNavigationView)
                                        a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_tools);
                        var tabs =
                                (com.google.android.material.tabs.TabLayout)
                                        a.findViewById(R.id.tool_tabs);
                        for (int i = 0; i < tabs.getTabCount(); i++)
                            if (tabs.getTabAt(i).getTag() == ToolLayout.Tool.REPEATER)
                                tabs.getTabAt(i).select();
                    });
            RepeaterUi.options(scenario, R.id.repeater_tab_options);
            RepeaterUi.click("Rename tab");
            var save = new java.util.concurrent.atomic.AtomicReference<android.view.View>();
            var field = new java.util.concurrent.atomic.AtomicReference<android.widget.EditText>();
            scenario.onActivity(
                    a -> {
                        var root =
                                android.view.inspector.WindowInspector.getGlobalWindowViews()
                                        .stream()
                                        .filter(v -> v.findViewById(R.id.repeater_tab_name) != null)
                                        .findFirst()
                                        .orElseThrow();
                        field.set(root.findViewById(R.id.repeater_tab_name));
                        field.get().setText("Stale rename");
                        save.set(root.findViewById(android.R.id.button1));
                        try {
                            session.closeProject().get(10, TimeUnit.SECONDS);
                            session.openProject(owner).get(10, TimeUnit.SECONDS);
                        } catch (Exception failure) {
                            throw new AssertionError(failure);
                        }
                        // Even a queued click delivered before the next UI refresh must be
                        // harmless.
                        save.get().performClick();
                        assertEquals(name, session.repeaterTabs().selected().name);
                    });
            long end = System.currentTimeMillis() + 6000;
            var rebound = new AtomicBoolean();
            while (!rebound.get() && System.currentTimeMillis() < end) {
                scenario.onActivity(a -> rebound.set(a.repeaterModel() == session.repeaterTabs()));
                Thread.sleep(30);
            }
            scenario.onActivity(
                    a -> {
                        assertTrue(rebound.get());
                        assertFalse(field.get().isAttachedToWindow());
                        save.get().performClick();
                        assertEquals(name, session.repeaterTabs().selected().name);
                        assertEquals(name, bound.selected().name);
                    });
        }
    }
}

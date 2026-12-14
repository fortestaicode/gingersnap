package io.frankheat.gingersnap;

import android.view.View;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import org.junit.runner.RunWith;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

@android.annotation.TargetApi(29)
@androidx.test.filters.SdkSuppress(minSdkVersion = 29)
@RunWith(AndroidJUnit4.class)
public class ProjectPromptLifecycleTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();

    @Test
    public void replacedDeleteConfirmationCannotDeleteTheProject() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        Session session = Session.get(instrumentation.getTargetContext());
        var project = session.createProject("Prompt lifecycle test").get(10, TimeUnit.SECONDS);
        AtomicReference<ProjectHomeController> controller = new AtomicReference<>();
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            try {
                scenario.onActivity(
                        a -> {
                            var home =
                                    new ProjectHomeController(
                                            a,
                                            session,
                                            new ScreenWidgets(a),
                                            new ProjectHomeController.Actions() {
                                                public boolean confirmSwitch() {
                                                    return false;
                                                }

                                                public void beforeSwitch() {}

                                                public void beforeDeleteActive() {}

                                                public void opened() {}

                                                public void refresh() {}

                                                public void error(String message) {
                                                    fail(message);
                                                }
                                            });
                            controller.set(home);
                            home.delete(project);
                            View stale = null;
                            for (var root :
                                    android.view.inspector.WindowInspector.getGlobalWindowViews()) {
                                View button = root.findViewById(android.R.id.button1);
                                if (button != null) stale = button;
                            }
                            assertNotNull(stale);
                            home.rename(project);
                            stale.performClick();
                        });
                instrumentation.waitForIdleSync();
                session.flush().get(10, TimeUnit.SECONDS);
                assertTrue(
                        "Dismissed confirmation must not delete a project",
                        session.projects().stream().anyMatch(p -> p.id().equals(project.id())));
            } finally {
                scenario.onActivity(
                        a -> {
                            if (controller.get() != null) controller.get().dispose();
                        });
            }
        } finally {
            session.deleteProject(project.id()).get(10, TimeUnit.SECONDS);
        }
    }
}

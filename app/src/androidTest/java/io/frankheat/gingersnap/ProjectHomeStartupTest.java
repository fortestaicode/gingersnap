package io.frankheat.gingersnap;

import android.view.View;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

/** Run in a fresh instrumentation process: persisted active preferences must never auto-open a project. */
@RunWith(AndroidJUnit4.class)
public class ProjectHomeStartupTest {
    @Test
    public void coldStartupShowsHomeWithoutProxyAndRecreationKeepsHome() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Session session = Session.get(context);
        session.ready.get(20, TimeUnit.SECONDS);
        assertEquals("", session.projectId());
        assertNull(session.engine);
        try (var activity = ActivityScenario.launch(MainActivity.class)) {
            Thread.sleep(500);
            activity.onActivity(
                    a -> {
                        assertEquals(
                                View.VISIBLE, a.findViewById(R.id.projects_screen).getVisibility());
                        assertEquals(View.GONE, a.findViewById(R.id.navigation).getVisibility());
                    });
            activity.recreate();
            Thread.sleep(300);
            assertNull(session.engine);
            assertEquals("", session.projectId());
        }
    }
}

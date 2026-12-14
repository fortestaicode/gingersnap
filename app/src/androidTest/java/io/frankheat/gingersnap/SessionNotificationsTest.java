package io.frankheat.gingersnap;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.*;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class SessionNotificationsTest {
    @Test
    public void continuousTrafficDoesNotPostponeUiUpdatesUntilTrafficStops() throws Exception {
        Session session =
                Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        AtomicInteger updates = new AtomicInteger();
        Runnable observer = updates::incrementAndGet;
        session.observe(observer);
        try {
            for (int i = 0; i < 40; i++) {
                session.changed();
                Thread.sleep(15);
            }
            assertTrue("History observers must run while changes continue", updates.get() >= 3);
        } finally {
            session.remove(observer);
        }
    }
}

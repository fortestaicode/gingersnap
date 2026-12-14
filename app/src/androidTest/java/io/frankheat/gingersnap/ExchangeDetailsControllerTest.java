package io.frankheat.gingersnap;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.net.URI;
import java.util.*;
import java.util.concurrent.*;
import org.junit.*;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;

@RunWith(AndroidJUnit4.class)
public class ExchangeDetailsControllerTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;
    private Session session;
    private ExchangeDetailsController controller;
    private ProxyEngine.Exchange exchange;

    @Before
    public void setup() throws Exception {
        session = Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        exchange =
                new ProxyEngine.Exchange(
                        "controller-test",
                        1,
                        "Browser",
                        new Request(
                                "GET",
                                URI.create("https://controller.example/test"),
                                List.of(),
                                new byte[0]),
                        new Response(200, "OK", List.of(), new byte[0]),
                        "Completed",
                        1,
                        "");
        session.exchange(exchange);
        session.flush().get(10, TimeUnit.SECONDS);
        scenario = ActivityScenario.launch(MainActivity.class);
        scenario.onActivity(
                a ->
                        controller =
                                new ExchangeDetailsController(
                                        a,
                                        session,
                                        session::projectId,
                                        Map::of,
                                        message -> fail(message)));
    }

    @After
    public void close() {
        if (scenario != null) {
            scenario.onActivity(a -> controller.dispose());
            scenario.close();
        }
    }

    private void cancelledLookup(boolean dispose, boolean showAnother) throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try {
            session.intruderJob(
                    () -> {
                        entered.countDown();
                        assertTrue(release.await(10, TimeUnit.SECONDS));
                        return null;
                    });
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            scenario.onActivity(
                    a -> {
                        controller.open(exchange);
                        assertNull(controller.current());
                        if (showAnother) {
                            controller.show(exchange);
                            assertNotNull(controller.current());
                            controller.current().dismiss();
                        } else if (dispose) controller.dispose();
                        else controller.projectChanged();
                    });
            release.countDown();
            session.flush().get(10, TimeUnit.SECONDS);
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(
                    a ->
                            assertNull(
                                    "Cancelled lookup must not open a late window",
                                    controller.current()));
        } finally {
            release.countDown();
        }
    }

    @Test
    public void projectChangeInvalidatesThePendingLookup() throws Exception {
        cancelledLookup(false, false);
        scenario.onActivity(
                a -> {
                    controller.show(exchange);
                    assertTrue(controller.current().isShowing());
                });
    }

    @Test
    public void destructionDiscardsPendingResultsAndPreventsNewWindows() throws Exception {
        cancelledLookup(true, false);
        scenario.onActivity(
                a -> {
                    controller.show(exchange);
                    assertNull(controller.current());
                });
    }

    @Test
    public void aNewDetailCancelsTheEarlierPendingLookup() throws Exception {
        cancelledLookup(false, true);
    }

    @Test
    public void oldDismissalCannotClearAReplacementWindow() {
        var replacement = new java.util.concurrent.atomic.AtomicReference<ExchangeDetailsDialog>();
        scenario.onActivity(
                a -> {
                    controller.show(exchange);
                    var first = controller.current();
                    controller.projectChanged();
                    assertNull(controller.current());
                    controller.show(exchange);
                    replacement.set(controller.current());
                    assertNotSame(first, replacement.get());
                });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        scenario.onActivity(
                a -> {
                    assertSame(replacement.get(), controller.current());
                    assertTrue(controller.current().isShowing());
                });
    }
}

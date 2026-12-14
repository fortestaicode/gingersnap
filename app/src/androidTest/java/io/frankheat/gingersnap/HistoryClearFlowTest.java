package io.frankheat.gingersnap;

import android.os.SystemClock;
import android.view.View;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import org.junit.*;
import org.junit.runner.RunWith;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.Exchange;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class HistoryClearFlowTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private Session session;
    private ActivityScenario<MainActivity> scenario;

    private Exchange row(String id, String state) {
        return new Exchange(
                id,
                System.currentTimeMillis(),
                "Browser",
                new Request(
                        "POST",
                        java.net.URI.create("https://clear-ui.example/" + id),
                        List.of(),
                        new byte[] {1}),
                new Response(200, "OK", List.of(), new byte[] {2, 3, 4}),
                state,
                1,
                "");
    }

    private void await(BooleanSupplier condition) throws Exception {
        long end = SystemClock.uptimeMillis() + 12000;
        while (SystemClock.uptimeMillis() < end) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(25);
        }
        fail("Clear UI did not settle: " + session.error);
    }

    private <T> T read(Function<MainActivity, T> f) {
        AtomicReference<T> value = new AtomicReference<>();
        scenario.onActivity(a -> value.set(f.apply(a)));
        return value.get();
    }

    @After
    public void cleanup() {
        if (scenario != null) scenario.close();
    }

    @Test
    public void clearShowsImmediateFeedbackSurvivesRecreationAndLetsCapturesThroughBetweenBatches()
            throws Exception {
        session = Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        for (int n = 0; n < 80; n++) session.exchange(row("clear-old-" + n, "Completed"));
        session.exchange(row("clear-pending", "Pending"));
        session.flush().get(20, TimeUnit.SECONDS);
        scenario = ActivityScenario.launch(MainActivity.class);
        scenario.onActivity(
                a ->
                        ((BottomNavigationView) a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_tools));
        await(() -> session.history().size() == 81);
        CountDownLatch waitingEntered = new CountDownLatch(1),
                waitingRelease = new CountDownLatch(1),
                storageEntered = new CountDownLatch(1),
                storageRelease = new CountDownLatch(1);
        AtomicBoolean capturedDuringCleanup = new AtomicBoolean();
        Consumer<HistoryStore.Change> observer =
                change -> {
                    if (change.after().id().equals("clear-new"))
                        capturedDuringCleanup.set(session.historyClearProgress() != null);
                };
        session.observeHistory(observer);
        try {
            session.intruderJob(
                    () -> {
                        waitingEntered.countDown();
                        waitingRelease.await();
                        return null;
                    });
            assertTrue(waitingEntered.await(5, TimeUnit.SECONDS));
            scenario.onActivity(a -> a.findViewById(R.id.history_options).performClick());
            RepeaterUi.click("Clear history");
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(
                    a ->
                            android.view.inspector.WindowInspector.getGlobalWindowViews().stream()
                                    .filter(v -> v.findViewById(android.R.id.button1) != null)
                                    .findFirst()
                                    .orElseThrow()
                                    .findViewById(android.R.id.button1)
                                    .performClick());
            await(() -> session.historyClearFuture() != null);
            var result = session.historyClearFuture();
            assertNotNull(result);
            assertSame(result, session.clearHistory());
            assertEquals(
                    "Preparing to clear history…",
                    read(
                            a ->
                                    ((TextView) a.findViewById(R.id.history_clear_status))
                                            .getText()
                                            .toString()));
            assertTrue(read(a -> a.findViewById(R.id.history_clear_status).isShown()));
            assertEquals(
                    View.ACCESSIBILITY_LIVE_REGION_POLITE,
                    (int)
                            read(
                                    a ->
                                            a.findViewById(R.id.history_clear_status)
                                                    .getAccessibilityLiveRegion()));
            scenario.recreate();
            await(() -> read(a -> a.findViewById(R.id.history_clear_status).isShown()));
            assertEquals(Session.ClearPhase.WAITING, session.historyClearProgress().phase());
            session.intruderJob(
                    () -> {
                        storageEntered.countDown();
                        storageRelease.await();
                        return null;
                    });
            waitingRelease.countDown();
            assertTrue(storageEntered.await(10, TimeUnit.SECONDS));
            await(
                    () ->
                            read(
                                    a ->
                                            ((TextView) a.findViewById(R.id.history_clear_status))
                                                    .getText()
                                                    .toString()
                                                    .startsWith("Freeing storage")));
            assertEquals(80, session.historyClearProgress().requests());
            assertEquals(240, session.historyClearProgress().itemsTotal());
            session.exchange(row("clear-new", "Completed"));
            storageRelease.countDown();
            assertEquals(80, result.get(15, TimeUnit.SECONDS).requests());
            session.flush().get(10, TimeUnit.SECONDS);
            await(
                    () ->
                            session.historyCount == 2
                                    && !session.loadingHistory
                                    && read(
                                            a ->
                                                    a.findViewById(R.id.history_clear_status)
                                                                    .getVisibility()
                                                            == View.GONE));
            assertTrue(capturedDuringCleanup.get());
            assertEquals(
                    Set.of("clear-pending", "clear-new"),
                    new HashSet<>(session.history().stream().map(Exchange::id).toList()));
        } finally {
            waitingRelease.countDown();
            storageRelease.countDown();
            session.removeHistoryObserver(observer);
            session.flush().get(10, TimeUnit.SECONDS);
        }
    }
}

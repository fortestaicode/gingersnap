package io.frankheat.gingersnap;

import android.os.*;
import android.widget.EditText;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import org.junit.*;
import org.junit.runner.RunWith;
import java.net.URI;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static io.frankheat.gingersnap.HttpCodec.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class HistoryScaleUiTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();

    private ProxyEngine.Exchange row(int n) {
        return new ProxyEngine.Exchange(
                "scale-ui-" + n,
                1_700_000_000_000L + n,
                "Browser",
                new Request(
                        "GET",
                        URI.create(
                                "https://scale.example.test/"
                                        + (n == 0 ? "unique-first" : "item-" + n)),
                        List.of(),
                        new byte[0]),
                new Response(200, "OK", List.of(), new byte[0]),
                "Completed",
                n % 100,
                "");
    }

    private void count(ActivityScenario<MainActivity> scenario, int expected, Session session)
            throws Exception {
        long end = SystemClock.uptimeMillis() + 15000;
        AtomicInteger actual = new AtomicInteger(-1);
        do {
            scenario.onActivity(
                    a -> {
                        var list = (RecyclerView) a.findViewById(R.id.history_list);
                        actual.set(list.getAdapter().getItemCount());
                        assertTrue(
                                "All archive rows were attached to the screen",
                                list.getChildCount() < 60);
                    });
            if (actual.get() == expected && !session.loadingHistory) return;
            Thread.sleep(20);
        } while (SystemClock.uptimeMillis() < end);
        fail("Expected " + expected + " visible-window rows, got " + actual.get());
    }

    @Test
    public void twentyThousandRowsStayResponsiveWhilePagingSearchingCapturingAndDeleting()
            throws Exception {
        Session session =
                Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        String owner = session.projectId();
        var field = Session.class.getDeclaredField("store");
        field.setAccessible(true);
        HistoryStore store = (HistoryStore) field.get(session);
        session.intruderJob(
                        () -> {
                            var db = store.getWritableDatabase();
                            db.beginTransaction();
                            try {
                                for (int n = 0; n < 20_000; n++) store.saveChange(owner, row(n));
                                db.setTransactionSuccessful();
                            } finally {
                                db.endTransaction();
                            }
                            return null;
                        })
                .get(90, TimeUnit.SECONDS);
        session.closeProject().get(15, TimeUnit.SECONDS);
        session.openProject(owner).get(15, TimeUnit.SECONDS);
        List<Long> latency = new CopyOnWriteArrayList<>();
        ScheduledExecutorService monitor = Executors.newSingleThreadScheduledExecutor();
        Handler main = new Handler(Looper.getMainLooper());
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a ->
                            ((BottomNavigationView) a.findViewById(R.id.navigation))
                                    .setSelectedItemId(R.id.nav_tools));
            count(scenario, 100, session);
            monitor.scheduleAtFixedRate(
                    () -> {
                        long posted = SystemClock.uptimeMillis();
                        main.post(() -> latency.add(SystemClock.uptimeMillis() - posted));
                    },
                    0,
                    30,
                    TimeUnit.MILLISECONDS);
            scenario.onActivity(
                    a -> ((RecyclerView) a.findViewById(R.id.history_list)).scrollToPosition(99));
            count(scenario, 200, session);
            scenario.onActivity(
                    a -> ((EditText) a.findViewById(R.id.history_filter)).setText("unique-first"));
            count(scenario, 1, session);
            scenario.onActivity(a -> ((EditText) a.findViewById(R.id.history_filter)).setText(""));
            count(scenario, 100, session);
            for (int n = 20_000; n < 20_100; n++) session.exchange(row(n));
            session.flush().get(20, TimeUnit.SECONDS);
            count(scenario, 100, session);
            assertEquals(20_100, session.historyCount);
            session.deleteHistory(owner, Set.of("scale-ui-0", "scale-ui-20099"))
                    .get(20, TimeUnit.SECONDS);
            count(scenario, 100, session);
            assertEquals(20_098, session.historyCount);
            session.clearHistory().get(40, TimeUnit.SECONDS);
            count(scenario, 0, session);
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            assertFalse(latency.isEmpty());
            var samples = new ArrayList<>(latency);
            Collections.sort(samples);
            long p95 = samples.get(Math.min(samples.size() - 1, samples.size() * 95 / 100));
            HistoryScalePerformanceTest.report(
                    "HISTORY_SCALE_UI main_queue_p95="
                            + p95
                            + " ms, max="
                            + samples.get(samples.size() - 1)
                            + " ms, samples="
                            + samples.size());
            assertTrue("Main queue p95 exceeded one second: " + p95, p95 < 1000);
        } finally {
            monitor.shutdownNow();
        }
    }
}

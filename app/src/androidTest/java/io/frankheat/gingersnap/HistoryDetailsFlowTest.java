package io.frankheat.gingersnap;

import android.os.SystemClock;
import android.view.*;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import org.junit.runner.RunWith;
import java.net.URI;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.Exchange;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
@androidx.test.filters.SdkSuppress(minSdkVersion = 29)
public class HistoryDetailsFlowTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;
    private Session session;

    @Before
    public void setup() throws Exception {
        session = Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        session.exchange(
                new Exchange(
                        "history-double-tap",
                        System.currentTimeMillis(),
                        "Browser",
                        new Request(
                                "GET",
                                URI.create("https://history.example/test"),
                                List.of(),
                                new byte[0]),
                        new Response(
                                200,
                                "OK",
                                List.of(),
                                "Response body".getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                        "Completed",
                        10,
                        ""));
        session.flush().get(10, TimeUnit.SECONDS);
        scenario = ActivityScenario.launch(MainActivity.class);
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_tools);
                    ((TabLayout) a.findViewById(R.id.tool_tabs)).getTabAt(0).select();
                });
        await(
                () ->
                        read(
                                a ->
                                        ((RecyclerView) a.findViewById(R.id.history_list))
                                                        .getChildCount()
                                                > 0));
    }

    @After
    public void cleanup() {
        if (scenario != null) scenario.close();
    }

    private <T> T read(Function<MainActivity, T> f) {
        AtomicReference<T> result = new AtomicReference<>();
        scenario.onActivity(a -> result.set(f.apply(a)));
        return result.get();
    }

    private ExchangeDetailsDialog details(MainActivity a) {
        try {
            return (ExchangeDetailsDialog) a.exchangeDetails();
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private View card(MainActivity a) {
        return ((RecyclerView) a.findViewById(R.id.history_list)).getChildAt(0);
    }

    private void await(BooleanSupplier condition) throws Exception {
        long until = SystemClock.uptimeMillis() + 10000;
        while (SystemClock.uptimeMillis() < until) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(25);
        }
        fail("History detail did not settle");
    }

    private long detailWindows() {
        return android.view.inspector.WindowInspector.getGlobalWindowViews().stream()
                .filter(v -> v.findViewById(R.id.exchange_details) != null)
                .count();
    }

    @Test
    public void duplicateTapsDuringLoadingOpenOnlyOneDetailAndAllowReopening() throws Exception {
        CountDownLatch firstEntered = new CountDownLatch(1),
                firstRelease = new CountDownLatch(1),
                secondEntered = new CountDownLatch(1),
                secondRelease = new CountDownLatch(1);
        try {
            session.intruderJob(
                    () -> {
                        firstEntered.countDown();
                        assertTrue(firstRelease.await(10, TimeUnit.SECONDS));
                        return null;
                    });
            assertTrue(firstEntered.await(5, TimeUnit.SECONDS));
            scenario.onActivity(a -> card(a).performClick());
            // Hold any second lookup until the first detail is visibly open.
            session.intruderJob(
                    () -> {
                        secondEntered.countDown();
                        assertTrue(secondRelease.await(10, TimeUnit.SECONDS));
                        return null;
                    });
            scenario.onActivity(a -> card(a).performClick());
            firstRelease.countDown();
            assertTrue(secondEntered.await(5, TimeUnit.SECONDS));
            await(() -> read(a -> details(a) != null && details(a).isShowing()));
            ExchangeDetailsDialog first = read(this::details);
            secondRelease.countDown();
            session.flush().get(10, TimeUnit.SECONDS);
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(
                    a -> {
                        assertSame(
                                "A late duplicate must not replace the detail window",
                                first,
                                details(a));
                        assertEquals(1, detailWindows());
                        card(a).performClick();
                    });
            session.flush().get(10, TimeUnit.SECONDS);
            scenario.onActivity(
                    a -> {
                        assertSame(first, details(a));
                        first.dismiss();
                    });
            await(() -> read(a -> details(a) == null));
            scenario.onActivity(a -> card(a).performClick());
            await(() -> read(a -> details(a) != null && details(a).isShowing()));
            scenario.onActivity(
                    a -> {
                        assertNotSame(first, details(a));
                        assertEquals(1, detailWindows());
                        details(a).dismiss();
                    });
            await(() -> read(a -> details(a) == null));
            scenario.onActivity(
                    a -> {
                        assertEquals(0, detailWindows());
                        assertTrue(a.findViewById(R.id.history_list).isShown());
                    });
        } finally {
            firstRelease.countDown();
            secondRelease.countDown();
        }
    }

    @Test
    public void rapidTouchDoubleTapsLeaveOneFullscreenDetailAndNoOrphanWindow() throws Exception {
        for (int repeat = 0; repeat < 3; repeat++) {
            int[] xy = new int[2];
            scenario.onActivity(
                    a -> {
                        View target = card(a);
                        target.getLocationOnScreen(xy);
                        xy[0] += target.getWidth() / 2;
                        xy[1] += target.getHeight() / 2;
                    });
            var ui = InstrumentationRegistry.getInstrumentation().getUiAutomation();
            for (int tap = 0; tap < 2; tap++) {
                long time = SystemClock.uptimeMillis();
                var down = MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN, xy[0], xy[1], 0);
                var up =
                        MotionEvent.obtain(time, time + 10, MotionEvent.ACTION_UP, xy[0], xy[1], 0);
                down.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                up.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                try {
                    assertTrue(ui.injectInputEvent(down, true));
                    assertTrue(ui.injectInputEvent(up, true));
                } finally {
                    down.recycle();
                    up.recycle();
                }
            }
            await(() -> read(a -> details(a) != null && details(a).isShowing()));
            session.flush().get(10, TimeUnit.SECONDS);
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(
                    a -> {
                        assertEquals(1, detailWindows());
                        var dialog = details(a);
                        View content = dialog.findViewById(R.id.exchange_details);
                        assertTrue(content.isShown());
                        assertEquals(
                                dialog.getWindow().getDecorView().getWidth(), content.getWidth());
                        dialog.onBackPressed();
                    });
            await(() -> read(a -> details(a) == null));
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(a -> assertEquals(0, detailWindows()));
        }
    }
}

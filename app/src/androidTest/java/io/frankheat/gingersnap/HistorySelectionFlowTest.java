package io.frankheat.gingersnap;

import android.view.*;
import android.widget.TextView;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import org.junit.runner.RunWith;
import java.net.URI;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.Exchange;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
@androidx.test.filters.SdkSuppress(minSdkVersion = 29)
public class HistorySelectionFlowTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;
    private Session session;

    @Before
    public void open() throws Exception {
        session = Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        for (int i = 0; i < 3; i++)
            session.exchange(
                    new Exchange(
                            "select-" + i,
                            System.currentTimeMillis() + i,
                            "Browser",
                            new Request(
                                    "GET",
                                    URI.create("https://selection.example/" + i),
                                    List.of(),
                                    new byte[0]),
                            new Response(200, "OK", List.of(), new byte[] {1, 2, 3}),
                            "Completed",
                            1,
                            ""));
        session.flush().get(10, TimeUnit.SECONDS);
        scenario = ActivityScenario.launch(MainActivity.class);
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_tools);
                    ((TabLayout) a.findViewById(R.id.tool_tabs)).getTabAt(0).select();
                });
        await(() -> read(a -> list(a).getChildCount() == 3));
    }

    @After
    public void close() {
        if (scenario != null) scenario.close();
    }

    private <T> T read(Function<MainActivity, T> action) {
        var result = new AtomicReference<T>();
        scenario.onActivity(a -> result.set(action.apply(a)));
        return result.get();
    }

    private void await(BooleanSupplier ready) throws Exception {
        long until = System.currentTimeMillis() + 10000;
        while (System.currentTimeMillis() < until) {
            if (ready.getAsBoolean()) return;
            Thread.sleep(30);
        }
        assertTrue("History selection did not settle", ready.getAsBoolean());
    }

    private RecyclerView list(MainActivity a) {
        return a.findViewById(R.id.history_list);
    }

    private View card(MainActivity a, int position) {
        return ((ViewGroup) list(a).getChildAt(position)).getChildAt(1);
    }

    private View dialogButton(int id) {
        return android.view.inspector.WindowInspector.getGlobalWindowViews().stream()
                .<View>map(v -> v.findViewById(id))
                .filter(Objects::nonNull)
                .filter(View::isShown)
                .findFirst()
                .orElseThrow();
    }

    private void select(int index) {
        scenario.onActivity(a -> assertTrue(card(a, index).performLongClick()));
    }

    private String count(MainActivity a) {
        return ((TextView) a.findViewById(R.id.history_selection_count)).getText().toString();
    }

    private void delete() throws Exception {
        scenario.onActivity(a -> a.findViewById(R.id.history_delete_selected).performClick());
        scenario.onActivity(a -> dialogButton(android.R.id.button1).performClick());
        await(() -> session.historyClearProgress() == null && !session.loadingHistory);
    }

    private static long nativeFeedbackCalls(String method) {
        return java.util.Arrays.stream(Thread.currentThread().getStackTrace())
                .filter(
                        frame ->
                                frame.getClassName().equals("android.view.View")
                                        && frame.getMethodName().equals(method))
                .count();
    }

    @Test
    public void visibleCardHasOnlyOneNativeClickAndLongPressDispatch() {
        scenario.onActivity(
                a -> {
                    long[] ordinary = new long[2], forwarded = new long[2];
                    int[] calls = new int[2];
                    View control = new View(a);
                    control.setOnClickListener(
                            v -> ordinary[0] = nativeFeedbackCalls("performClick"));
                    control.setOnLongClickListener(
                            v -> {
                                ordinary[1] = nativeFeedbackCalls("performLongClick");
                                return true;
                            });
                    control.performClick();
                    control.performLongClick();
                    View wrapper = list(a).getChildAt(0), visible = card(a, 0);
                    wrapper.setOnClickListener(
                            v -> {
                                calls[0]++;
                                forwarded[0] = nativeFeedbackCalls("performClick");
                            });
                    wrapper.setOnLongClickListener(
                            v -> {
                                calls[1]++;
                                forwarded[1] = nativeFeedbackCalls("performLongClick");
                                return true;
                            });
                    visible.performClick();
                    visible.performLongClick();
                    assertArrayEquals(new int[] {1, 1}, calls);
                    assertArrayEquals(
                            "Forwarding must not trigger native feedback a second time",
                            ordinary,
                            forwarded);
                });
    }

    @Test
    public void aSingleSelectedRequestCanBeDeletedWithoutDeletingOthers() throws Exception {
        select(0);
        scenario.onActivity(
                a -> {
                    assertEquals("1 selected", count(a));
                    assertTrue(a.findViewById(R.id.history_delete_selected).isShown());
                    assertTrue(((MaterialCardView) card(a, 0)).isSelected());
                });
        delete();
        await(() -> read(a -> list(a).getAdapter().getItemCount() == 2));
        assertEquals(2, session.historyCount);
        assertTrue(session.history().stream().noneMatch(x -> x.id().equals("select-2")));
    }

    @Test
    public void tapsAddOrRemoveSelectionsAndBulkDeletionSurvivesRecreation() throws Exception {
        select(0);
        scenario.onActivity(a -> card(a, 1).performClick());
        assertEquals("2 selected", read(this::count));
        scenario.recreate();
        await(
                () ->
                        read(
                                a ->
                                        list(a).getChildCount() == 3
                                                && a.findViewById(R.id.history_delete_selected)
                                                        .isShown()));
        assertEquals("2 selected", read(this::count));
        var bitmap =
                InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (var out =
                new java.io.FileOutputStream(
                        new java.io.File(
                                InstrumentationRegistry.getInstrumentation()
                                        .getTargetContext()
                                        .getCacheDir(),
                                "history-selection.png"))) {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
        } finally {
            bitmap.recycle();
        }
        scenario.onActivity(a -> card(a, 1).performClick());
        assertEquals("1 selected", read(this::count));
        scenario.onActivity(a -> card(a, 1).performClick());
        delete();
        await(
                () ->
                        session.historyCount == 1
                                && read(a -> list(a).getAdapter().getItemCount() == 1));
        assertEquals("select-0", session.history().get(0).id());
    }

    @Test
    public void cancelAndBackExitSelectionWithoutRemovingRequests() throws Exception {
        select(0);
        scenario.onActivity(a -> a.findViewById(R.id.history_selection_cancel).performClick());
        assertFalse(read(a -> a.findViewById(R.id.history_delete_selected).isShown()));
        select(0);
        scenario.onActivity(a -> a.getOnBackPressedDispatcher().onBackPressed());
        assertFalse(read(a -> a.findViewById(R.id.history_delete_selected).isShown()));
        assertEquals(3, session.historyCount);
        select(0);
        scenario.onActivity(a -> a.findViewById(R.id.history_delete_selected).performClick());
        scenario.onActivity(a -> dialogButton(android.R.id.button2).performClick());
        assertEquals("1 selected", read(this::count));
        assertEquals(3, session.historyCount);
    }
}

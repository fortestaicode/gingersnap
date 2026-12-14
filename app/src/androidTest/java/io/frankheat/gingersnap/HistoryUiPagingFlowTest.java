package io.frankheat.gingersnap;

import android.content.Context;
import android.widget.EditText;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.recyclerview.widget.*;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import org.junit.runner.RunWith;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.Exchange;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class HistoryUiPagingFlowTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private Session session;
    private ActivityScenario<MainActivity> scenario;
    private AppSettings settings;
    private Set<HistoryCardLayout.Field> originalFields;

    @Before
    public void setup() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        session = Session.get(context);
        session.ready.get(20, TimeUnit.SECONDS);
        settings = new AppSettings(context);
        originalFields = settings.historyFields();
        for (int i = 0; i < 400; i++) session.exchange(row(i, 200));
        session.flush().get(15, TimeUnit.SECONDS);
        scenario = ActivityScenario.launch(MainActivity.class);
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_tools);
                    ((TabLayout) a.findViewById(R.id.tool_tabs)).getTabAt(0).select();
                });
        awaitCount(100);
    }

    @After
    public void cleanup() {
        if (scenario != null) scenario.close();
        settings.setHistoryFields(originalFields);
    }

    private Exchange row(int i, int status) {
        return new Exchange(
                "ui-history-" + i,
                1000 + i,
                "Browser",
                new Request(
                        "GET",
                        java.net.URI.create(
                                "https://history-fixture.example/"
                                        + (i == 0 ? "needle/unique-first" : "item-" + i)),
                        List.of(),
                        new byte[0]),
                new Response(status, "OK", List.of(), new byte[0]),
                "Completed",
                10,
                "");
    }

    @SuppressWarnings("unchecked")
    private androidx.recyclerview.widget.ListAdapter<Exchange, ?> adapter(MainActivity a) {
        return (androidx.recyclerview.widget.ListAdapter<Exchange, ?>)
                ((RecyclerView) a.findViewById(R.id.history_list)).getAdapter();
    }

    private void awaitCount(int count) throws Exception {
        boolean[] ready = {false};
        long end = System.currentTimeMillis() + 8000;
        while (!ready[0] && System.currentTimeMillis() < end) {
            scenario.onActivity(
                    a -> ready[0] = adapter(a).getItemCount() == count && !session.loadingHistory);
            if (!ready[0]) Thread.sleep(25);
        }
        assertTrue("Expected " + count + " displayed history rows", ready[0]);
    }

    @Test
    public void scrollingLoadsNextPageAndSearchFindsRowsOutsideTheLoadedWindow() throws Exception {
        scenario.onActivity(
                a -> ((RecyclerView) a.findViewById(R.id.history_list)).scrollToPosition(99));
        awaitCount(200);
        assertEquals(400, session.historyCount);
        scenario.onActivity(
                a ->
                        ((EditText) a.findViewById(R.id.history_filter))
                                .setText("needle/unique-first"));
        awaitCount(1);
        scenario.onActivity(
                a -> assertEquals("ui-history-0", adapter(a).getCurrentList().get(0).id()));
        session.queryHistory(
                HistoryQuery.builder().text("needle/unique-first").status(400, 599).build());
        awaitCount(0);
        session.exchange(row(0, 500));
        session.flush().get(10, TimeUnit.SECONDS);
        awaitCount(1);
        scenario.onActivity(
                a -> assertEquals(500, adapter(a).getCurrentList().get(0).response().status()));
        session.clearHistory();
        session.flush().get(10, TimeUnit.SECONDS);
        awaitCount(0);
    }

    @Test
    public void changingTheQueryReturnsToTheFirstPageInsteadOfPrefetchingAtTheOldScrollPosition()
            throws Exception {
        scenario.onActivity(
                a -> ((RecyclerView) a.findViewById(R.id.history_list)).scrollToPosition(99));
        awaitCount(200);
        scenario.onActivity(a -> ((EditText) a.findViewById(R.id.history_filter)).setText("item-"));
        awaitCount(100);
        assertEquals(399, session.historyCount);
        scenario.onActivity(
                a ->
                        assertEquals(
                                0,
                                ((LinearLayoutManager)
                                                ((RecyclerView) a.findViewById(R.id.history_list))
                                                        .getLayoutManager())
                                        .findFirstVisibleItemPosition()));
    }

    @android.annotation.TargetApi(29)
    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test
    public void dateSharesTheFirstRowWithIdAndTheLastLayoutCheckboxCannotBeCleared()
            throws Exception {
        settings.setHistoryFields(
                EnumSet.of(HistoryCardLayout.Field.ID, HistoryCardLayout.Field.DATE));
        scenario.recreate();
        awaitCount(100);
        scenario.onActivity(
                a -> {
                    android.view.View card =
                            ((RecyclerView) a.findViewById(R.id.history_list)).getChildAt(0);
                    android.widget.TextView id = card.findViewById(R.id.history_card_id),
                            date = card.findViewById(R.id.history_card_date);
                    android.view.View first = card.findViewById(R.id.history_card_first_line);
                    assertEquals(android.view.View.VISIBLE, id.getVisibility());
                    assertEquals(android.view.View.VISIBLE, date.getVisibility());
                    assertFalse(date.getText().toString().isEmpty());
                    assertSame(id.getParent(), date.getParent());
                    assertSame(first, id.getParent());
                    assertEquals(
                            id.getTop() + id.getBaseline(), date.getTop() + date.getBaseline());
                    assertSame(first, ((android.view.ViewGroup) first.getParent()).getChildAt(0));
                    settings.setHistoryFields(EnumSet.of(HistoryCardLayout.Field.DATE));
                    a.findViewById(R.id.history_options).performClick();
                });
        RepeaterUi.click("Card layout");
        scenario.onActivity(
                a -> {
                    android.view.View root =
                            android.view.inspector.WindowInspector.getGlobalWindowViews().stream()
                                    .filter(v -> v.findViewWithTag("DATE") != null)
                                    .findFirst()
                                    .orElseThrow();
                    var dateCheck =
                            (com.google.android.material.checkbox.MaterialCheckBox)
                                    root.findViewWithTag("DATE");
                    var hostCheck =
                            (com.google.android.material.checkbox.MaterialCheckBox)
                                    root.findViewWithTag("HOST");
                    assertTrue(dateCheck.isChecked());
                    assertFalse(dateCheck.isEnabled());
                    assertTrue(hostCheck.isEnabled());
                    hostCheck.performClick();
                    assertTrue(dateCheck.isEnabled());
                    dateCheck.performClick();
                    assertFalse(dateCheck.isChecked());
                    assertFalse(hostCheck.isEnabled());
                    hostCheck.setChecked(false);
                    assertTrue(hostCheck.isChecked());
                    assertEquals(
                            EnumSet.of(HistoryCardLayout.Field.HOST), settings.historyFields());
                    root.findViewById(R.id.history_layout_reset).performClick();
                    assertEquals(HistoryCardLayout.defaults(), settings.historyFields());
                    assertTrue(dateCheck.isChecked());
                    assertTrue(dateCheck.isEnabled());
                });
        InstrumentationRegistry.getInstrumentation()
                .sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    @Test
    public void aChangedResponseUpdatesOneRowWithoutInvalidatingTheWholeAdapter() throws Exception {
        AtomicInteger resets = new AtomicInteger(), changedRows = new AtomicInteger();
        RecyclerView.AdapterDataObserver observer =
                new RecyclerView.AdapterDataObserver() {
                    @Override
                    public void onChanged() {
                        resets.incrementAndGet();
                    }

                    @Override
                    public void onItemRangeChanged(int position, int count, Object payload) {
                        changedRows.addAndGet(count);
                    }
                };
        scenario.onActivity(a -> adapter(a).registerAdapterDataObserver(observer));
        session.exchange(row(399, 500));
        session.flush().get(10, TimeUnit.SECONDS);
        boolean[] updated = {false};
        long end = System.currentTimeMillis() + 5000;
        while (!updated[0] && System.currentTimeMillis() < end) {
            scenario.onActivity(
                    a ->
                            updated[0] =
                                    adapter(a).getCurrentList().get(0).response().status() == 500);
            if (!updated[0]) Thread.sleep(25);
        }
        assertTrue(updated[0]);
        assertEquals(0, resets.get());
        assertEquals(1, changedRows.get());
        scenario.onActivity(a -> adapter(a).unregisterAdapterDataObserver(observer));
    }
}

package io.frankheat.gingersnap;

import android.content.Context;
import android.view.*;
import android.widget.*;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import org.junit.runner.RunWith;
import java.time.*;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class BrowserHistoryGroupsTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;
    private BrowserHub hub;
    private BrowserLibrary library;
    private String database;
    private Context context;

    @Before
    public void setup() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        database = "history-groups-" + UUID.randomUUID() + ".db";
        library = new BrowserLibrary(context, database);
    }

    @After
    public void cleanup() throws Exception {
        if (scenario != null) {
            scenario.onActivity(
                    a -> {
                        if (hub != null) hub.dismiss();
                    });
            scenario.close();
        }
        library.flush().get(10, TimeUnit.SECONDS);
        library.close();
        context.deleteDatabase(database);
    }

    private Object field(String name) {
        try {
            var field = BrowserHub.class.getDeclaredField(name);
            field.setAccessible(true);
            return field.get(hub);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private android.app.Dialog dialog() {
        return (android.app.Dialog) field("dialog");
    }

    private RecyclerView list() {
        return dialog().findViewById(R.id.browser_library_list);
    }

    private <T> T read(Supplier<T> value) {
        AtomicReference<T> result = new AtomicReference<>();
        scenario.onActivity(a -> result.set(value.get()));
        return result.get();
    }

    private void await(BooleanSupplier condition) throws Exception {
        long until = System.currentTimeMillis() + 8000;
        while (System.currentTimeMillis() < until) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(40);
        }
        fail("Browser history did not settle");
    }

    private long time(int day, int hour, int second) {
        return LocalDate.of(2026, 10, day)
                .atTime(hour, 0, second)
                .atZone(ZoneId.systemDefault())
                .toInstant()
                .toEpochMilli();
    }

    private View described(View view, String label) {
        if (view.getContentDescription() != null
                && label.contentEquals(view.getContentDescription())) return view;
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = described(group.getChildAt(i), label);
                if (found != null) return found;
            }
        return null;
    }

    private final CompletableFuture<Void> webClear = new CompletableFuture<>();
    private boolean clearStarted;

    private void showHistory() {
        scenario = ActivityScenario.launch(MainActivity.class);
        scenario.onActivity(
                a -> {
                    hub =
                            new BrowserHub(
                                    a,
                                    new BrowserPreferences(a),
                                    library,
                                    new BrowserHub.Actions() {
                                        public BrowserHub.Page page() {
                                            return new BrowserHub.Page(
                                                    "", "", false, false, false, false, false,
                                                    false);
                                        }

                                        public void back() {}

                                        public void forward() {}

                                        public void reload() {}

                                        public void open(String url) {}

                                        public void userAgentChanged() {}

                                        public CompletableFuture<Void> clearWebData(
                                                boolean history, boolean cookies, boolean cache) {
                                            assertTrue(history && cookies && cache);
                                            clearStarted = true;
                                            return webClear;
                                        }

                                        public void message(String text) {
                                            fail(text);
                                        }
                                    });
                    hub.show(BrowserHub.Screen.HISTORY);
                });
    }

    @Test
    public void confirmedDeletionSurvivesDismissalWithoutUpdatingClosedScreen() throws Exception {
        library.visit("https://fixture.example/", "Example").get(5, TimeUnit.SECONDS);
        showHistory();
        var notified = new java.util.concurrent.atomic.AtomicBoolean();
        scenario.onActivity(
                a -> {
                    hub.clearBrowsingData(true, true, true, () -> notified.set(true));
                    assertTrue(clearStarted);
                    hub.dismiss();
                    assertNull(field("root"));
                    assertNull(field("adapter"));
                });
        assertEquals(
                0,
                library.page(BrowserLibrary.Kind.HISTORY, "", 10).get(5, TimeUnit.SECONDS).total());
        scenario.onActivity(a -> webClear.complete(null));
        assertFalse(notified.get());
    }

    private View visit(int position) {
        return list().findViewHolderForAdapterPosition(position).itemView;
    }

    @Test
    public void longPressSelectsVisitsAndBackCancelsBeforeRemovingOnlyChosenRows()
            throws Exception {
        for (int i = 0; i < 3; i++)
            library.visit("https://fixture.example/" + i, "Page " + i).get(5, TimeUnit.SECONDS);
        showHistory();
        await(() -> read(() -> list().findViewHolderForAdapterPosition(3) != null));
        scenario.onActivity(
                a -> {
                    assertTrue(visit(1).performLongClick());
                    visit(2).performClick();
                });
        await(() -> read(() -> visit(1).isSelected() && visit(2).isSelected()));
        scenario.onActivity(
                a -> {
                    assertFalse(visit(3).isSelected());
                    visit(2).performClick();
                });
        await(() -> read(() -> visit(1).isSelected() && !visit(2).isSelected()));
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        await(() -> read(() -> dialog().isShowing() && !visit(1).isSelected()));
        scenario.onActivity(
                a -> {
                    assertTrue(visit(1).performLongClick());
                    visit(3).performClick();
                    dialog().findViewById(R.id.browser_history_clear).performClick();
                });
        RepeaterUi.click(context.getString(R.string.browser_remove));
        await(() -> read(() -> list().getAdapter().getItemCount() == 2));
        var page = library.page(BrowserLibrary.Kind.HISTORY, "", 10).get(5, TimeUnit.SECONDS);
        assertEquals(1, page.total());
        assertEquals("Page 1", page.entries().get(0).title());
        assertFalse(clearStarted);
    }

    @Test
    public void bookmarkCountOnlyAppearsWhileMoreResultsAreAvailable() throws Exception {
        var db = library.getWritableDatabase();
        for (int i = 0; i < 101; i++)
            db.execSQL(
                    "INSERT INTO bookmarks(url,title,time) VALUES(?,?,?)",
                    new Object[] {"https://fixture.example/" + i, "Bookmark " + i, i});
        showHistory();
        scenario.onActivity(a -> hub.show(BrowserHub.Screen.BOOKMARKS));
        await(() -> read(() -> list().getAdapter().getItemCount() == 100));
        scenario.onActivity(
                a -> {
                    TextView count = (TextView) field("count");
                    assertTrue(count.isShown());
                    assertEquals(
                            a.getResources()
                                    .getQuantityString(
                                            R.plurals.browser_library_count, 101, 100, 101),
                            count.getText().toString());
                    ((View) field("more")).performClick();
                });
        await(() -> read(() -> list().getAdapter().getItemCount() == 101));
        scenario.onActivity(a -> assertFalse(((View) field("count")).isShown()));
    }

    @Test
    public void daysStayGroupedAcrossPagingSearchDeletionAndBookmarks() throws Exception {
        var db = library.getWritableDatabase();
        for (int i = 0; i < 101; i++)
            db.execSQL(
                    "INSERT INTO visits(url,title,time) VALUES(?,?,?)",
                    new Object[] {
                        "https://fixture.example/" + i,
                        i == 0
                                ? "Milestone newest"
                                : i == 1 ? "Milestone same day" : "Recent page " + i,
                        i == 0
                                ? time(28, 15, 0)
                                : i == 1 ? time(28, 14, 0) : time(28, 13, 0) - i * 1000
                    });
        db.execSQL(
                "INSERT INTO visits(url,title,time) VALUES(?,?,?)",
                new Object[] {
                    "https://fixture.example/previous", "Milestone previous day", time(27, 23, 59)
                });
        library.bookmark("https://fixture.example/saved", "Saved page").get(5, TimeUnit.SECONDS);
        showHistory();
        await(() -> read(() -> list().getAdapter().getItemCount() == 101));
        scenario.onActivity(a -> ((View) field("more")).performClick());
        await(() -> read(() -> list().getAdapter().getItemCount() == 104));
        scenario.onActivity(
                a ->
                        ((EditText) dialog().findViewById(R.id.browser_library_search))
                                .setText("Milestone"));
        await(() -> read(() -> list().getAdapter().getItemCount() == 5));
        await(() -> read(() -> list().findViewHolderForAdapterPosition(3) != null));
        scenario.onActivity(
                a -> {
                    assertEquals(
                            "Wednesday, 28 October 2026",
                            ((TextView) list().findViewHolderForAdapterPosition(0).itemView)
                                    .getText()
                                    .toString());
                    assertEquals(
                            "Tuesday, 27 October 2026",
                            ((TextView) list().findViewHolderForAdapterPosition(3).itemView)
                                    .getText()
                                    .toString());
                    assertTrue(
                            androidx.core.view.ViewCompat.isAccessibilityHeading(
                                    list().findViewHolderForAdapterPosition(0).itemView));
                });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(100);
        var image = InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (var out =
                new java.io.FileOutputStream(
                        new java.io.File(context.getCacheDir(), "browser-history-days.png"))) {
            image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
        } finally {
            image.recycle();
        }
        scenario.onActivity(a -> list().scrollToPosition(4));
        await(() -> read(() -> list().findViewHolderForAdapterPosition(4) != null));
        scenario.onActivity(
                a -> {
                    View remove =
                            described(
                                    list(),
                                    a.getString(
                                            R.string.browser_remove_named,
                                            "Milestone previous day"));
                    assertNotNull(remove);
                    remove.performClick();
                });
        await(() -> read(() -> list().getAdapter().getItemCount() == 3));
        scenario.onActivity(a -> hub.show(BrowserHub.Screen.BOOKMARKS));
        await(() -> read(() -> list().getAdapter().getItemCount() == 1));
        scenario.onActivity(a -> assertEquals(1, list().getAdapter().getItemViewType(0)));
    }
}

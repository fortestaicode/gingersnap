package io.frankheat.gingersnap;

import android.view.*;
import android.widget.LinearLayout;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import java.lang.reflect.*;
import java.util.*;
import static org.junit.Assert.*;

/** UI refreshes must not invalidate unchanged rows or restart their control animations. */
public class ListUpdateFlowTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();

    private static Object field(Object target, String name) {
        try {
            Field f = target.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return f.get(target);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static void call(Object target, String name) {
        try {
            Method m = target.getClass().getDeclaredMethod(name);
            m.setAccessible(true);
            m.invoke(target);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static final class Updates extends RecyclerView.AdapterDataObserver {
        int invalidations, changed, moved;
        int removedAt = -1;

        public void onItemRangeRemoved(int start, int count) {
            removedAt = start;
        }

        public void onChanged() {
            invalidations++;
        }

        public void onItemRangeChanged(int start, int count, Object payload) {
            changed += count;
        }

        public void onItemRangeMoved(int from, int to, int count) {
            moved += count;
        }
    }

    @Test
    public void browserCardsRefreshOnlyWhenTheirVisibleStateChanges() {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a -> {
                        var adapter =
                                new BrowserTabCardsAdapter(
                                        a, new RecyclerView(a), tab -> {}, tab -> {});
                        var first =
                                new BrowserTabs.Tab(new BrowserState.Tab("1", "", "First", false));
                        var second =
                                new BrowserTabs.Tab(new BrowserState.Tab("2", "", "Second", false));
                        var entries = List.of(first, second);
                        adapter.update(entries, first);
                        var updates = new Updates();
                        adapter.registerAdapterDataObserver(updates);
                        first.loading = true;
                        adapter.update(entries, first);
                        assertEquals(0, updates.changed);
                        second.title = "Renamed";
                        adapter.update(entries, first);
                        assertEquals(1, updates.changed);
                        adapter.update(entries, second);
                        assertEquals(3, updates.changed);
                        adapter.update(List.of(first), first);
                        assertEquals(1, adapter.getItemCount());
                        assertEquals(1, updates.removedAt);
                        assertEquals(4, updates.changed);
                        assertEquals(0, updates.invalidations);
                    });
        }
    }

    @Test
    public void englishCountsUseTheRightQuantity() {
        var config = new android.content.res.Configuration();
        config.setLocale(Locale.US);
        var resources =
                InstrumentationRegistry.getInstrumentation()
                        .getTargetContext()
                        .createConfigurationContext(config)
                        .getResources();
        assertEquals(
                "1 request · 0 B of body data",
                resources.getQuantityString(R.plurals.projects_summary, 1, 1L, "0 B"));
        assertEquals(
                "1 of 1 page",
                resources.getQuantityString(R.plurals.browser_library_count, 1, 1, 1));
        assertEquals(
                "1 of 2 pages",
                resources.getQuantityString(R.plurals.browser_library_count, 2, 1, 2));
        assertEquals("1 error", resources.getQuantityString(R.plurals.intruder_errors, 1, 1L));
        assertEquals("0 errors", resources.getQuantityString(R.plurals.intruder_errors, 0, 0L));
    }

    @Test
    public void repeaterPickerRefreshesOnlyChangedRequests() {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a -> {
                        var model = new RepeaterTabs(Workspace.empty().repeater());
                        model.add(null);
                        var first = model.entries().get(0);
                        var sheet =
                                new RepeaterSessionsSheet(
                                        a,
                                        () -> model,
                                        () -> {},
                                        id -> {},
                                        (id, v) -> {},
                                        model::move);
                        try {
                            sheet.show();
                            RecyclerView list = sheet.findViewById(R.id.repeater_sessions_list);
                            var updates = new Updates();
                            list.getAdapter().registerAdapterDataObserver(updates);
                            sheet.render();
                            sheet.render();
                            assertEquals(0, updates.invalidations);
                            assertEquals(0, updates.changed);
                            model.rename(first.id, "Renamed");
                            sheet.render();
                            assertEquals(1, updates.changed);
                            assertEquals(0, updates.invalidations);
                            model.move(first.id, 1);
                            sheet.render();
                            assertEquals(1, updates.moved);
                            assertEquals(0, updates.invalidations);
                        } finally {
                            sheet.dismiss();
                        }
                    });
        }
    }

    @Test
    public void scopeChangesKeepTheOtherListIntact() {
        var session = Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a -> {
                        var editor = new ScopeEditor(a, session, null);
                        try {
                            editor.show();
                            LinearLayout out = (LinearLayout) field(editor, "outList");
                            View original = out.getChildAt(0);
                            @SuppressWarnings("unchecked")
                            List<String> included = (List<String>) field(editor, "included");
                            included.add("example.com");
                            call(editor, "render");
                            assertSame(original, out.getChildAt(0));
                            LinearLayout in = (LinearLayout) field(editor, "inList");
                            View row = in.getChildAt(0);
                            call(editor, "render");
                            assertSame(row, in.getChildAt(0));
                        } finally {
                            editor.dismiss();
                        }
                    });
        }
    }

    @Test
    public void downloadsProgressUpdatesOnlyTheAffectedRow() {
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a -> {
                        var controller = DownloadController.get(a);
                        Object original = field(controller, "items");
                        try {
                            Field items = DownloadController.class.getDeclaredField("items");
                            items.setAccessible(true);
                            var one =
                                    new DownloadStore.Item(
                                            "ui-one",
                                            "https://example.com/a",
                                            "one",
                                            "text/plain",
                                            "Downloading",
                                            10,
                                            100,
                                            1,
                                            "",
                                            "test",
                                            "");
                            var two =
                                    new DownloadStore.Item(
                                            "ui-two",
                                            "https://example.com/b",
                                            "two",
                                            "text/plain",
                                            "Completed",
                                            100,
                                            100,
                                            2,
                                            "",
                                            "test",
                                            "");
                            items.set(controller, List.of(one, two));
                            var view =
                                    new DownloadsView(
                                            a,
                                            new DownloadsView.Actions() {
                                                public void save(DownloadStore.Item item) {}

                                                public void message(String text) {}
                                            });
                            RecyclerView list = view.findViewById(R.id.downloads_list);
                            var updates = new Updates();
                            list.getAdapter().registerAdapterDataObserver(updates);
                            call(view, "refresh");
                            assertEquals(0, updates.invalidations);
                            assertEquals(0, updates.changed);
                            var progress =
                                    new DownloadStore.Item(
                                            one.id(),
                                            one.url(),
                                            one.name(),
                                            one.mime(),
                                            one.state(),
                                            20,
                                            100,
                                            one.created(),
                                            "",
                                            one.project(),
                                            one.exchange());
                            items.set(controller, List.of(progress, two));
                            call(view, "refresh");
                            assertEquals(1, updates.changed);
                            assertEquals(0, updates.invalidations);
                        } catch (ReflectiveOperationException e) {
                            throw new AssertionError(e);
                        } finally {
                            try {
                                Field items = DownloadController.class.getDeclaredField("items");
                                items.setAccessible(true);
                                items.set(controller, original);
                            } catch (Exception e) {
                                throw new AssertionError(e);
                            }
                        }
                    });
        }
    }
}

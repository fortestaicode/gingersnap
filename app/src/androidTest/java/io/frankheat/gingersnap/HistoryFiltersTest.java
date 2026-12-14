package io.frankheat.gingersnap;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.zip.GZIPOutputStream;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.Exchange;

@RunWith(AndroidJUnit4.class)
public class HistoryFiltersTest {
    private Context context;
    private HistoryStore store;
    private String name;
    private final List<HistoryFeed> feeds = new ArrayList<>();

    @Before
    public void setup() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        name = "filters-" + UUID.randomUUID() + ".db";
        store = new HistoryStore(context, name);
    }

    @After
    public void cleanup() throws Exception {
        feeds.forEach(HistoryFeed::close);
        store.close();
        context.deleteDatabase(name);
        File dir = new File(context.getNoBackupFilesDir(), name + "-bodies");
        if (dir.exists())
            try (var walk = Files.walk(dir.toPath())) {
                for (var path : walk.sorted(Comparator.reverseOrder()).toList())
                    Files.deleteIfExists(path);
            }
    }

    private Exchange message(String id, String source, String path, Integer status, String body) {
        return new Exchange(
                id,
                10,
                source,
                new Request(
                        "POST",
                        java.net.URI.create("https://example.test/" + path),
                        List.of(new Header("X-Request", "request-header-Éclair")),
                        "request-only-東京".getBytes(StandardCharsets.UTF_8)),
                status == null
                        ? null
                        : new Response(
                                status,
                                "OK",
                                List.of(
                                        new Header("Content-Type", "text/plain; charset=utf-8"),
                                        new Header("X-Response", "response-header")),
                                body.getBytes(StandardCharsets.UTF_8)),
                status == null ? "Pending" : "Completed",
                50,
                "");
    }

    private Set<String> results(HistoryQuery q) {
        var page = store.page("default", q, null, 100, null);
        return new HashSet<>(page.items().stream().map(Exchange::id).toList());
    }

    private Set<String> search(
            String text, boolean sensitive, boolean negative, Set<Integer> parts) {
        return results(
                HistoryQuery.builder()
                        .text(text)
                        .searchOptions(sensitive, negative, parts)
                        .build());
    }

    @Test
    public void globalSearchLocationsCaseNegativeAndWildcardsUseEntireMessages() throws Exception {
        Exchange
                a =
                        message(
                                "a",
                                "Browser",
                                "one.json",
                                201,
                                "alpha\nÉclair [literal] %_\\ delta omega"),
                b = message("b", "Repeater", "two.css", 404, "beta");
        store.save(a);
        store.save(b);
        assertEquals(Set.of("a"), search("ÉCLAIR [literal]", false, false, Set.of(3)));
        assertEquals(Set.of(), search("ÉCLAIR", true, false, Set.of(3)));
        assertEquals(Set.of("a"), search("Éclair", true, false, Set.of(3)));
        assertEquals(Set.of("a"), search("alpha*delta?omega", false, false, Set.of(3)));
        assertEquals(Set.of("b"), search("alpha*omega", false, true, Set.of(3)));
        assertEquals(Set.of("a"), search("%_\\", false, false, Set.of(3)));
        assertEquals(Set.of("a", "b"), search("request-only-??", false, false, Set.of(1)));
        assertEquals(Set.of(), search("request-only-??", false, false, Set.of(3)));
        assertEquals(Set.of("a", "b"), search("response-header", false, false, Set.of(2)));
        assertEquals(Set.of(), search("response-header", false, false, Set.of(0)));
        assertEquals(Set.of(), search("' OR 1=1 --", false, false, Set.of(0, 1, 2, 3)));
        for (String text :
                List.of(
                        "ÉCLAIR [literal]",
                        "alpha*delta?omega",
                        "%_\\",
                        "request-only-??",
                        "[literal]",
                        "request-header-Éclair"))
            for (boolean negative : new boolean[] {false, true}) {
                var q =
                        HistoryQuery.builder()
                                .text(text)
                                .searchOptions(false, negative, Set.of(0, 1, 2, 3))
                                .build();
                assertEquals(
                        List.of(a, b).stream()
                                .filter(q::matches)
                                .map(Exchange::id)
                                .collect(java.util.stream.Collectors.toSet()),
                        results(q));
            }
    }

    @Test
    public void decodedCompressedAndLargeBodiesAreSearchableWithoutCursorWindowOverflow()
            throws Exception {
        String text = "x".repeat(3 * 1024 * 1024) + "tail-needle";
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(bytes)) {
            gzip.write(text.getBytes(StandardCharsets.UTF_8));
        }
        var base = message("large", "Browser", "compressed.json", 200, "");
        store.save(
                new Exchange(
                        base.id(),
                        base.time(),
                        base.source(),
                        base.request(),
                        new Response(
                                200,
                                "OK",
                                List.of(new Header("Content-Encoding", "gzip")),
                                bytes.toByteArray()),
                        "Completed",
                        1,
                        ""));
        assertEquals(Set.of("large"), search("tail-needle", false, false, Set.of(3)));
        assertEquals(
                0,
                store.page("default", HistoryQuery.all(), null, 100, null)
                        .items()
                        .get(0)
                        .response()
                        .body()
                        .length);
        assertArrayEquals(bytes.toByteArray(), store.get("default", "large").response().body());
    }

    @Test
    public void statusExtensionToolCombinationsAndNegativeSearchCompose() throws Exception {
        store.save(message("a", "Browser", "a.aspx", 200, "needle"));
        store.save(message("b", "Repeater", "b.js", 302, "needle"));
        store.save(message("c", "Download", "c.gif", 500, "needle"));
        store.save(message("d", "Browser", "d", null, ""));
        assertEquals(
                Set.of("a", "b"),
                results(HistoryQuery.builder().statusClasses(Set.of(2, 3)).build()));
        assertEquals(Set.of("d"), results(HistoryQuery.builder().statusClasses(Set.of(0)).build()));
        assertEquals(
                Set.of("a"),
                results(
                        HistoryQuery.builder()
                                .extensions(Set.of(".ASPX", "js"), Set.of("js"))
                                .sources(Set.of("Browser", "Repeater"))
                                .build()));
        assertEquals(
                Set.of("a", "b", "c", "d"), results(HistoryQuery.builder().inScope(true).build()));
        assertEquals(
                Set.of("a"),
                results(
                        HistoryQuery.builder()
                                .text("absent")
                                .searchOptions(false, true, Set.of(3))
                                .statusClasses(Set.of(2))
                                .build()));
    }

    @Test
    public void searchDocumentsAreUpdatedRemovedAndIsolatedByProject() throws Exception {
        store.save(message("a", "Browser", "old.json", 200, "obsolete"));
        var other = store.createProject("Other");
        store.save(other.id(), message("b", "Browser", "b.json", 200, "obsolete"));
        assertEquals(Set.of("a"), search("obsolete", false, false, Set.of(3)));
        store.save(message("a", "Browser", "new.json", 200, "replacement"));
        assertEquals(Set.of(), search("obsolete", false, false, Set.of(3)));
        assertEquals(Set.of("a"), search("replacement", false, false, Set.of(3)));
        store.clear();
        assertEquals(Set.of(), search("replacement", false, false, Set.of(3)));
        store.deleteProject(other.id());
        try (var c =
                store.getReadableDatabase().rawQuery("SELECT COUNT(*) FROM history_search", null)) {
            c.moveToFirst();
            assertEquals(0, c.getInt(0));
        }
    }

    @Test
    public void v6MigrationIndexesExistingBodiesWithoutChangingMessages() throws Exception {
        store.save(message("a", "Browser", "old.json?q=42", 200, "legacy-body"));
        store.close();
        try (SQLiteDatabase db = context.openOrCreateDatabase(name, 0, null)) {
            db.execSQL("DROP TRIGGER history_search_delete");
            db.execSQL("DROP TABLE history_search");
            for (String c : List.of("method", "path", "query", "extension", "source"))
                db.execSQL("DROP INDEX history_project_" + c + "_sequence");
            db.execSQL("ALTER TABLE history RENAME COLUMN path TO unused_path");
            db.execSQL("ALTER TABLE history RENAME COLUMN query TO unused_query");
            for (String table :
                    List.of(
                            "intruder_results",
                            "intruder_runs",
                            "intruder_tabs",
                            "intruder_state",
                            "intruder_wordlists")) db.execSQL("DROP TABLE " + table);
            db.setVersion(6);
        }
        store = new HistoryStore(context, name);
        assertEquals(Set.of("a"), search("legacy-body", false, false, Set.of(3)));
        assertEquals(
                "legacy-body",
                new String(store.get("default", "a").response().body(), StandardCharsets.UTF_8));
        assertEquals(1, store.projects().get(0).count());
        assertEquals(
                "q=42",
                HistoryQuery.query(
                        store.page("default", HistoryQuery.all(), null, 100, null).items().get(0)));
    }

    private HistoryFeed.Snapshot settled(HistoryFeed feed) throws Exception {
        long end = System.currentTimeMillis() + 10000;
        while (feed.snapshot().loading() && System.currentTimeMillis() < end) Thread.sleep(10);
        assertFalse(feed.snapshot().loading());
        return feed.snapshot();
    }

    @Test
    public void liveBodySearchRefreshesMatchesAndDiscardsStalePages() throws Exception {
        store.save(message("a", "Browser", "a.json", 200, "no match"));
        List<String> errors = new CopyOnWriteArrayList<>();
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicBoolean block = new AtomicBoolean();
        HistoryFeed feed =
                new HistoryFeed(
                        (p, q, b, l, c) -> {
                            var page = store.page(p, q, b, l, c);
                            if (q.contentSearch() && block.compareAndSet(true, false)) {
                                started.countDown();
                                try {
                                    release.await(5, TimeUnit.SECONDS);
                                } catch (InterruptedException e) {
                                    throw new RuntimeException(e);
                                }
                            }
                            return page;
                        },
                        errors::add,
                        () -> {});
        feeds.add(feed);
        feed.open("default", store.page("default", HistoryQuery.all(), null, 100, null));
        feed.search("needle");
        assertEquals(0, settled(feed).total());
        block.set(true);
        feed.saved(store.saveChange("default", message("b", "Browser", "b.json", 200, "needle")));
        assertTrue(started.await(5, TimeUnit.SECONDS));
        feed.saved(store.saveChange("default", message("a", "Browser", "a.json", 200, "needle")));
        release.countDown();
        assertEquals(2, settled(feed).total());
        feed.saved(store.saveChange("default", message("b", "Browser", "b.json", 200, "gone")));
        assertEquals(1, settled(feed).total());
        assertEquals("a", feed.snapshot().items().get(0).id());
        assertTrue(errors.toString(), errors.isEmpty());
    }

    @Test
    public void mutationsBeforeAnAppendSnapshotStillRefreshThePreviouslyLoadedContentWindow()
            throws Exception {
        for (int i = 0; i < 130; i++)
            store.save(message("row-" + i, "Browser", "row-" + i, 200, "needle"));
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicBoolean block = new AtomicBoolean(true);
        List<String> errors = new CopyOnWriteArrayList<>();
        HistoryFeed feed =
                new HistoryFeed(
                        (p, q, b, l, c) -> {
                            if (b != null && block.compareAndSet(true, false)) {
                                started.countDown();
                                try {
                                    release.await(5, TimeUnit.SECONDS);
                                } catch (InterruptedException e) {
                                    throw new RuntimeException(e);
                                }
                            }
                            return store.page(p, q, b, l, c);
                        },
                        errors::add,
                        () -> {});
        feeds.add(feed);
        feed.open("default", store.page("default", HistoryQuery.all(), null, 100, null));
        feed.search("needle");
        assertEquals(100, settled(feed).items().size());
        feed.loadMore();
        assertTrue(started.await(5, TimeUnit.SECONDS));
        // Both writes precede the append's SQL snapshot, but invalidate the old first page.
        feed.saved(
                store.saveChange(
                        "default", message("row-129", "Browser", "row-129", 200, "removed")));
        feed.saved(store.saveChange("default", message("new", "Browser", "new", 200, "needle")));
        release.countDown();
        var snapshot = settled(feed);
        assertEquals(130, snapshot.total());
        assertEquals(130, snapshot.items().size());
        assertFalse(snapshot.items().stream().anyMatch(x -> x.id().equals("row-129")));
        assertEquals("new", snapshot.items().get(0).id());
        assertTrue(errors.toString(), errors.isEmpty());
    }

    @Test
    public void preferencesKeepAllUserControlsAndIgnoreInvalidStoredValues() {
        var q =
                HistoryQuery.builder()
                        .order(HistoryQuery.Sort.QUERY, true)
                        .statusClasses(Set.of(2, 4))
                        .extensions(Set.of("asp", "json"), Set.of("css"))
                        .sources(Set.of("Browser"))
                        .inScope(true)
                        .searchOptions(true, true, Set.of(2, 3))
                        .build();
        assertEquals(q, HistoryPreferences.decode(HistoryPreferences.encode(q)));
        assertEquals(HistoryQuery.all(), HistoryPreferences.decode("broken"));
    }
}

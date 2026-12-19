package io.frankheat.gingersnap;

import android.content.*;
import android.database.sqlite.SQLiteDatabase;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static org.junit.Assert.*;

/** Reproducible device benchmark; all data and body files belong to a disposable database. */
@RunWith(AndroidJUnit4.class)
public class HistoryScalePerformanceTest {
    private Context context;
    private HistoryStore store;
    private String database;

    @Before
    public void setup() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        database = "scale-" + UUID.randomUUID() + ".db";
        store = new HistoryStore(context, database);
    }

    @After
    public void cleanup() throws Exception {
        store.close();
        context.deleteDatabase(database);
        try (var paths = Files.walk(store.bodyDirectory().toPath())) {
            for (var path : paths.sorted(Comparator.reverseOrder()).toList())
                Files.deleteIfExists(path);
        }
    }

    static void report(String text) {
        System.out.println(text);
        var status = new android.os.Bundle();
        status.putString("stream", text + "\n");
        InstrumentationRegistry.getInstrumentation().sendStatus(2, status);
    }

    private void measure(String label, long start) {
        report("HISTORY_SCALE " + label + "=" + (System.nanoTime() - start) / 1_000_000d + " ms");
    }

    private ProxyEngine.Exchange fixture(int i, byte[] bytes) {
        String extension = new String[] {"json", "html", "js", "css"}[i % 4];
        String type =
                new String[] {"application/json", "text/html", "application/javascript", "text/css"}
                        [i % 4];
        return new ProxyEngine.Exchange(
                "scale-row-" + i,
                1_700_000_000_000L + i,
                i % 3 == 0 ? "Repeater" : "Browser",
                new Request(
                        i % 7 == 0 ? "POST" : "GET",
                        URI.create(
                                "https://host"
                                        + (i % 8)
                                        + ".example.test/api/item-"
                                        + i
                                        + "."
                                        + extension
                                        + "?page="
                                        + (i % 100)),
                        List.of(new Header("X-Fixture", "header-" + i)),
                        new byte[0]),
                new Response(
                        new int[] {200, 301, 404, 500}[i % 4],
                        "Fixture",
                        List.of(new Header("Content-Type", type)),
                        bytes),
                "Completed",
                i % 1000,
                "");
    }

    private void seed(int count) throws Exception {
        SQLiteDatabase db = store.getWritableDatabase();
        byte[][] bodies = new byte[4][];
        for (int n = 0; n < 4; n++)
            bodies[n] =
                    ("fixture payload " + "x".repeat(new int[] {128, 2048, 8192, 16384}[n]))
                            .getBytes(StandardCharsets.UTF_8);
        long total = 0, start = System.nanoTime();
        db.beginTransaction();
        try {
            for (int i = 0; i < count; i++) {
                byte[] body =
                        i == 42
                                ? "fixture payload unique-body-needle"
                                        .getBytes(StandardCharsets.UTF_8)
                                : bodies[i % 4];
                var x = fixture(i, body);
                String name = "scale-body-" + i;
                Files.write(new File(store.bodyDirectory(), name).toPath(), body);
                total += body.length;
                ContentValues v = new ContentValues();
                v.put("id", x.id());
                v.put("project_id", "default");
                v.put("time", x.time());
                v.put("source", i % 3 == 0 ? "Repeater" : "Browser");
                v.put("method", x.request().method());
                v.put("url", x.request().uri().toString());
                v.put("request_headers", headerText(x.request().headers()));
                v.put("request_body", "");
                v.put("status", x.response().status());
                v.put("reason", "Fixture");
                v.put("response_headers", headerText(x.response().headers()));
                v.put("response_body", name);
                v.put("state", "Completed");
                v.put("duration", x.durationMs());
                v.put("error", "");
                v.put("bytes", body.length);
                v.put("sequence", i + 1);
                v.put("response_length", body.length);
                v.put("host", HistoryQuery.host(x));
                v.put("extension", HistoryQuery.extension(x));
                v.put("path", HistoryQuery.path(x));
                v.put("query", HistoryQuery.query(x));
                v.put("origin", SitemapNode.origin(x.request().uri()));
                v.put("search_text", HistoryQuery.searchable(x));
                db.insertOrThrow("history", null, v);
                for (int part : new int[] {0, 2, 3, 4}) {
                    String text = HistorySearch.part(x, part),
                            folded = text.toLowerCase(Locale.ROOT);
                    ContentValues search = new ContentValues();
                    search.put("history_id", x.id());
                    search.put("part", part);
                    search.put("content", text);
                    if (!text.equals(folded)) search.put("folded", folded);
                    db.insertOrThrow("history_search", null, search);
                }
                if (i % 5000 == 4999) System.out.println("HISTORY_SCALE seeded=" + (i + 1));
            }
            db.execSQL(
                    "UPDATE projects SET request_count=?,total_bytes=?,next_sequence=?,revision=? WHERE id='default'",
                    new Object[] {count, total, count + 1, count});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        measure("seed_20000", start);
    }

    @Test
    public void twentyThousandMixedBodiesRemainPagedSearchableAndClearable() throws Exception {
        seed(20_000);
        long start = System.nanoTime();
        HistoryStore.Page first = store.page("default", HistoryQuery.all(), null, 100, null);
        measure("first_page", start);
        assertEquals(20_000, first.total());
        assertEquals(100, first.items().size());
        start = System.nanoTime();
        Set<String> seen = new HashSet<>();
        HistoryQuery.Position cursor = null;
        do {
            var page = store.page("default", HistoryQuery.all(), cursor, 100, null);
            assertEquals(20_000, page.total());
            for (var row : page.items()) {
                assertTrue(seen.add(row.id()));
                assertEquals(0, row.response().content().length());
            }
            cursor = page.next();
            if (!page.hasMore()) break;
        } while (true);
        measure("page_all_20000", start);
        assertEquals(20_000, seen.size());
        for (var sort : HistoryQuery.Sort.values())
            for (boolean ascending : new boolean[] {false, true}) {
                var query = HistoryQuery.builder().order(sort, ascending).build();
                start = System.nanoTime();
                var page = store.page("default", query, null, 100, null);
                measure("sort_" + sort + "_" + ascending, start);
                for (int i = 1; i < page.items().size(); i++)
                    assertTrue(query.compare(page.items().get(i - 1), page.items().get(i)) < 0);
            }
        start = System.nanoTime();
        var needle =
                store.page(
                        "default",
                        HistoryQuery.all().withText("unique-body-needle"),
                        null,
                        100,
                        null);
        measure("global_body_search", start);
        assertEquals(1, needle.total());
        assertEquals("scale-row-42", needle.items().get(0).id());
        var common = HistoryQuery.all().withText("fixture payload");
        start = System.nanoTime();
        var match = store.page("default", common, null, 100, null);
        measure("common_body_first_page", start);
        assertEquals(20_000, match.total());
        start = System.nanoTime();
        for (int n = 0; n < 10; n++) {
            match = store.page("default", common, match.next(), 100, null);
            assertEquals(20_000, match.total());
        }
        measure("common_body_next_10_pages", start);
        var filtered =
                HistoryQuery.builder()
                        .source("Repeater")
                        .extension("json")
                        .status(200, 299)
                        .build();
        start = System.nanoTime();
        var filteredPage = store.page("default", filtered, null, 100, null);
        measure("combined_filter", start);
        assertTrue(filteredPage.total() > 100);
        List<String> errors = new CopyOnWriteArrayList<>();
        try (var feed = new HistoryFeed(store::page, errors::add, () -> {})) {
            feed.open("default", first);
            feed.setQuery(common);
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (feed.loading() && System.nanoTime() < end) Thread.sleep(10);
            assertFalse(feed.loading());
            start = System.nanoTime();
            for (int n = 20_000; n < 20_030; n++)
                feed.saved(
                        store.saveChange(
                                "default",
                                fixture(
                                        n,
                                        "fixture payload live".getBytes(StandardCharsets.UTF_8))));
            end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (feed.loading() && System.nanoTime() < end) Thread.sleep(10);
            measure("search_with_30_live_captures", start);
            assertFalse(feed.loading());
            assertEquals(20_030, feed.snapshot().total());
            assertEquals(100, feed.snapshot().items().size());
            assertTrue(errors.toString(), errors.isEmpty());
        }
        byte[] large = new byte[12 * 1024 * 1024 + 17];
        new Random(78).nextBytes(large);
        var captured = fixture(30_000, large);
        store.save(captured);
        start = System.nanoTime();
        var opened = store.get("default", captured.id());
        measure("open_12MiB_body", start);
        assertTrue(opened.response().content().onDisk());
        assertArrayEquals(Arrays.copyOf(large, 32), opened.response().content().range(0, 32));
        start = System.nanoTime();
        var removed = store.clearRecords("default", seen.stream().limit(500).toList());
        measure("delete_500", start);
        assertEquals(500, removed.requests());
        start = System.nanoTime();
        store.clearRecords("default");
        measure("clear_visible_records", start);
        assertEquals(0, store.count("default", ""));
        start = System.nanoTime();
        var plan = store.prepareCleanup("default");
        while (store.cleanupClearedHistory(plan, HistoryStore.CLEANUP_BATCH_SIZE).hasMore()) {}
        measure("reclaim_body_and_search_files", start);
        assertEquals(0, Objects.requireNonNull(store.bodyDirectory().list()).length);
    }
}

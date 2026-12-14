package io.frankheat.gingersnap;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.CancellationSignal;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.Exchange;
import static org.junit.Assert.*;

/** Real SQLite/WAL queries, migrations and concurrent page/live-update races. */
@RunWith(AndroidJUnit4.class)
public class HistoryPagingTest {
    private Context context;
    private HistoryStore store;
    private String name;
    private File bodies;
    private final List<HistoryFeed> feeds = new ArrayList<>();
    private final List<String> errors = new CopyOnWriteArrayList<>();

    @Before
    public void setup() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        name = "history-paging-" + UUID.randomUUID() + ".db";
        store = new HistoryStore(context, name);
        bodies = new File(context.getNoBackupFilesDir(), name + "-bodies");
    }

    @After
    public void cleanup() throws Exception {
        for (var feed : feeds) feed.close();
        store.close();
        context.deleteDatabase(name);
        if (bodies.exists())
            try (var walk = Files.walk(bodies.toPath())) {
                for (Path path : walk.sorted(Comparator.reverseOrder()).toList())
                    Files.deleteIfExists(path);
            }
    }

    private Exchange fixture(int i, Integer status) {
        String url =
                "https://"
                        + (i % 2 == 0 ? "api.example" : "assets.example")
                        + "/item-"
                        + i
                        + (i % 2 == 0 ? ".json" : ".css")
                        + "?q=%25_";
        return new Exchange(
                "row-" + i,
                i / 3,
                i % 3 == 0 ? "Repeater" : "Browser",
                new Request(
                        i % 2 == 0 ? "GET" : "POST",
                        java.net.URI.create(url),
                        List.of(),
                        new byte[0]),
                status == null ? null : new Response(status, "OK", List.of(), new byte[0]),
                status == null ? "Pending" : "Completed",
                i % 51,
                "",
                i % 71,
                i % 71,
                0);
    }

    private List<Exchange> seed(int count) throws Exception {
        List<Exchange> result = new ArrayList<>();
        SQLiteDatabase db = store.getWritableDatabase();
        db.beginTransaction();
        try {
            for (int i = 0; i < count; i++)
                result.add(
                        store.saveChange(
                                        "default",
                                        fixture(i, i % 5 == 0 ? null : i % 2 == 0 ? 200 : 404))
                                .after());
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        return result;
    }

    private HistoryFeed feed(HistoryFeed.Loader loader) {
        var feed = new HistoryFeed(loader, errors::add, () -> {});
        feeds.add(feed);
        feed.open("default", store.page("default", HistoryQuery.all(), null, 100, null));
        return feed;
    }

    private HistoryFeed feed() {
        return feed(store::page);
    }

    private HistoryFeed.Snapshot settled(HistoryFeed feed) throws Exception {
        long end = System.currentTimeMillis() + 10000;
        while (feed.snapshot().loading() && System.currentTimeMillis() < end) Thread.sleep(10);
        assertFalse("History query did not finish", feed.snapshot().loading());
        assertTrue(errors.toString(), errors.isEmpty());
        return feed.snapshot();
    }

    private List<Exchange> all(HistoryQuery q) {
        List<Exchange> rows = new ArrayList<>();
        HistoryQuery.Position cursor = null;
        do {
            var p = store.page("default", q, cursor, 100, null);
            rows.addAll(p.items());
            cursor = p.next();
            if (!p.hasMore()) break;
        } while (true);
        return rows;
    }

    @Test
    public void cancelledPageReleasesLoadingAndReloadAllowsImmediatePagination() throws Exception {
        seed(250);
        var cancel = new java.util.concurrent.atomic.AtomicBoolean(true);
        var feed =
                feed(
                        (owner, query, before, limit, signal) -> {
                            if (cancel.getAndSet(false))
                                throw new android.os.OperationCanceledException();
                            return store.page(owner, query, before, limit, signal);
                        });
        feed.loadMore();
        assertEquals(100, settled(feed).items().size());
        feed.reload();
        assertEquals(100, settled(feed).items().size());
        feed.loadMore();
        assertEquals(200, settled(feed).items().size());
    }

    @Test
    public void cachedTotalsTrackCommitsDeletionsAndInterruptedRecoveryWithoutLeakingRollbacks()
            throws Exception {
        seed(200);
        HistoryQuery query = HistoryQuery.all().withText("item-");
        assertEquals(200, store.page("default", query, null, 100, null).total());
        SQLiteDatabase db = store.getWritableDatabase();
        db.beginTransaction();
        try {
            store.saveChange("default", fixture(999, 200));
            assertEquals(201, store.page("default", query, null, 100, null).total());
        } finally {
            db.endTransaction();
        }
        assertEquals(
                "Rolled-back count escaped into later pages",
                200,
                store.page("default", query, null, 100, null).total());
        store.saveChange("default", fixture(1000, 200));
        var first = store.page("default", query, null, 100, null);
        assertEquals(201, first.total());
        assertEquals(201, store.page("default", query, first.next(), 100, null).total());
        store.clearRecords("default", List.of("row-1000"));
        assertEquals(200, store.page("default", query, null, 100, null).total());
        HistoryQuery interrupted = HistoryQuery.all().withText("Interrupted");
        assertEquals(0, store.page("default", interrupted, null, 100, null).total());
        store.recoverInterrupted();
        assertEquals(40, store.page("default", interrupted, null, 100, null).total());
    }

    @Test
    public void cachedTotalsAndPageRowsUseTheSameSnapshotDuringConcurrentCaptures()
            throws Exception {
        seed(200);
        HistoryQuery query = HistoryQuery.all().withText("item-");
        store.page("default", query, null, 100, null);
        var writer = Executors.newSingleThreadExecutor();
        try {
            var writes =
                    writer.submit(
                            () -> {
                                for (int n = 200; n < 240; n++)
                                    try {
                                        store.saveChange("default", fixture(n, 200));
                                    } catch (Exception error) {
                                        throw new RuntimeException(error);
                                    }
                            });
            for (int n = 0; n < 40; n++) {
                var page = store.page("default", query, null, 100, null);
                assertEquals(page.revision(), page.total());
                assertEquals(page.total(), page.items().get(0).sequenceNumber());
            }
            writes.get(10, TimeUnit.SECONDS);
            assertEquals(240, store.page("default", query, null, 100, null).total());
        } finally {
            writer.shutdownNow();
        }
    }

    @Test
    public void thousandsOfRowsPageInEveryOrderWithoutOffsetsDuplicatesOrBodyReads()
            throws Exception {
        List<Exchange> expected = seed(5000);
        for (var sort : HistoryQuery.Sort.values())
            for (boolean ascending : new boolean[] {false, true}) {
                var q = HistoryQuery.builder().order(sort, ascending).build();
                List<Exchange> rows = all(q);
                assertEquals(5000, rows.size());
                assertEquals(5000, rows.stream().map(Exchange::id).distinct().count());
                for (int i = 1; i < rows.size(); i++)
                    assertTrue(sort + " at " + i, q.compare(rows.get(i - 1), rows.get(i)) < 0);
                assertEquals(
                        expected.stream().sorted(q::compare).map(Exchange::id).toList(),
                        rows.stream().map(Exchange::id).toList());
            }
        // These represent cached metadata; paging must not inspect headers or body files.
        assertEquals(0, Objects.requireNonNull(bodies.list()).length);
        var q =
                HistoryQuery.builder()
                        .host("API.EXAMPLE")
                        .method("get")
                        .source("Browser")
                        .extension("JSON")
                        .status(200, 299)
                        .responseLength(3L, 60L)
                        .duration(5L, 40L)
                        .build();
        assertEquals(
                expected.stream().filter(q::matches).sorted(q::compare).map(Exchange::id).toList(),
                all(q).stream().map(Exchange::id).toList());
        assertEquals(
                1,
                store.page("default", HistoryQuery.all().withText("item-42.json"), null, 100, null)
                        .total());
        assertEquals(5000, store.count("default", "%25_"));
        assertEquals(0, store.count("default", "%_"));
        assertEquals(0, store.count("default", "' OR 1=1 --"));
    }

    @Test
    public void scalarOrdersUseIndexesAndDeepCursorsSeekInsteadOfSortingTheArchive()
            throws Exception {
        seed(2500);
        SQLiteDatabase db = store.getReadableDatabase();
        for (var sort : HistoryQuery.Sort.values()) {
            HistoryQuery q = HistoryQuery.builder().order(sort, false).build();
            Exchange tail = all(q).get(2300);
            var spec = q.sql("default", q.position(tail));
            StringBuilder plan = new StringBuilder();
            try (Cursor c =
                    db.rawQuery(
                            "EXPLAIN QUERY PLAN SELECT "
                                    + HistoryStore.SUMMARY
                                    + " FROM history WHERE "
                                    + spec.where()
                                    + " ORDER BY "
                                    + spec.order()
                                    + " LIMIT 101",
                            spec.arguments().toArray(new String[0]))) {
                while (c.moveToNext()) plan.append(c.getString(3)).append('\n');
            }
            assertTrue(sort + " " + plan, plan.toString().contains("INDEX"));
            assertFalse(sort + " " + plan, plan.toString().contains("TEMP B-TREE"));
        }
    }

    @Test
    public void liveCapturesStayBoundedAndDoNotIssueAFullQueryOrCountPerCapture() throws Exception {
        seed(1000);
        AtomicInteger reads = new AtomicInteger();
        var feed =
                feed(
                        (owner, q, before, size, signal) -> {
                            reads.incrementAndGet();
                            return store.page(owner, q, before, size, signal);
                        });
        for (int i = 1000; i < 1800; i++) feed.saved(store.saveChange("default", fixture(i, 200)));
        var snapshot = feed.snapshot();
        assertEquals(100, snapshot.items().size());
        assertEquals(1800, snapshot.total());
        assertTrue(snapshot.hasMore());
        assertEquals(0, reads.get());
        assertEquals("row-1799", snapshot.items().get(0).id());
        feed.loadMore();
        snapshot = settled(feed);
        assertEquals(200, snapshot.items().size());
        assertEquals(1, reads.get());
        feed.search("item-42.json");
        snapshot = settled(feed);
        assertEquals(1, snapshot.total());
        assertEquals("row-42", snapshot.items().get(0).id());
        assertFalse(snapshot.hasMore());
    }

    @Test
    public void pendingPageCannotOverwriteNewerLiveRowsOrDoubleCountThem() throws Exception {
        seed(350);
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicBoolean block = new AtomicBoolean(true);
        var feed =
                feed(
                        (owner, q, before, size, signal) -> {
                            var page = store.page(owner, q, before, size, signal);
                            if (block.compareAndSet(true, false)) {
                                started.countDown();
                                try {
                                    if (!release.await(5, TimeUnit.SECONDS))
                                        throw new AssertionError("Page release timed out");
                                } catch (InterruptedException e) {
                                    throw new RuntimeException(e);
                                }
                            }
                            return page;
                        });
        try {
            feed.loadMore();
            assertTrue(started.await(5, TimeUnit.SECONDS));
            feed.saved(store.saveChange("default", fixture(1000, 200)));
            feed.saved(store.saveChange("default", fixture(180, 201)));
            release.countDown();
            var actual = settled(feed);
            var expected = store.page("default", HistoryQuery.all(), null, 200, null);
            assertEquals(351, actual.total());
            assertEquals(
                    expected.items().stream().map(Exchange::id).toList(),
                    actual.items().stream().map(Exchange::id).toList());
            assertEquals(
                    201,
                    actual.items().stream()
                            .filter(x -> x.id().equals("row-180"))
                            .findFirst()
                            .orElseThrow()
                            .response()
                            .status());
        } finally {
            release.countDown();
        }
    }

    @Test
    public void cancelledSearchAndProjectSwitchCannotPublishStalePages() throws Exception {
        seed(350);
        CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicReference<CancellationSignal> cancellation = new AtomicReference<>();
        var feed =
                feed(
                        (owner, q, before, size, signal) -> {
                            if (q.text.equals("slow")) {
                                cancellation.set(signal);
                                started.countDown();
                                try {
                                    release.await(5, TimeUnit.SECONDS);
                                } catch (InterruptedException e) {
                                    throw new RuntimeException(e);
                                }
                            }
                            return store.page(owner, q, before, size, null);
                        });
        try {
            feed.search("slow");
            assertTrue(started.await(5, TimeUnit.SECONDS));
            feed.search("item-42.json");
            assertTrue(cancellation.get().isCanceled());
            release.countDown();
            var result = settled(feed);
            assertEquals(1, result.total());
            assertEquals("row-42", result.items().get(0).id());
            feed.search("item");
            feed.open("another-project", new HistoryStore.Page(List.of(), false, 0, 0, null));
            Thread.sleep(180);
            assertEquals(0, feed.snapshot().total());
            assertTrue(feed.snapshot().items().isEmpty());
        } finally {
            release.countDown();
        }
    }

    @Test
    public void filteredUpdatesAddRemoveAndReorderRowsWithCorrectCounts() throws Exception {
        seed(250);
        var feed = feed();
        HistoryQuery q =
                HistoryQuery.builder()
                        .host("api.example")
                        .status(200, 299)
                        .order(HistoryQuery.Sort.RESPONSE_TIME, false)
                        .build();
        feed.setQuery(q);
        settled(feed);
        feed.saved(store.saveChange("default", fixture(0, 201)));
        feed.saved(store.saveChange("default", fixture(2, 500)));
        var result = settled(feed);
        var expected = store.page("default", q, null, 100, null);
        assertEquals(expected.total(), result.total());
        assertEquals(
                expected.items().stream().map(Exchange::id).toList(),
                result.items().stream().map(Exchange::id).toList());
        feed.saved(
                store.saveChange(
                        "default",
                        new Exchange(
                                "row-0",
                                0,
                                "Browser",
                                fixture(0, 201).request(),
                                fixture(0, 201).response(),
                                "Completed",
                                999,
                                "",
                                0,
                                0,
                                0)));
        result = settled(feed);
        assertEquals("row-0", result.items().get(0).id());
    }

    @Test
    public void projectCountersLengthsAndClearRemainAccurateAcrossUpdatesAndReopen()
            throws Exception {
        seed(8);
        long bytes = store.projects().get(0).bytes();
        store.saveChange("default", fixture(0, 200));
        assertEquals(8, store.projects().get(0).count());
        assertEquals(bytes, store.projects().get(0).bytes());
        Exchange binary =
                new Exchange(
                        "binary",
                        99,
                        "Browser",
                        new Request(
                                "POST",
                                java.net.URI.create("https://api.example/download"),
                                List.of(new Header("X-Test", "preserve")),
                                new byte[] {1, 2}),
                        new Response(200, "OK", List.of(), new byte[37]),
                        "Completed",
                        5,
                        "");
        store.save(binary);
        store.close();
        store = new HistoryStore(context, name);
        assertEquals(9, store.count("default", ""));
        assertEquals(37, store.page("default", "download", null).get(0).responseBytes());
        assertArrayEquals(new byte[] {1, 2}, store.get("default", "binary").request().body());
        store.clear();
        assertEquals(1, store.projects().get(0).count());
        assertEquals("row-5", store.page("default", "", null).get(0).id());
        assertEquals(10, store.save(fixture(50, 200)));
    }

    @Test
    public void v5MigrationPreservesBodiesAndBuildsCachedMetadata() throws Exception {
        store.close();
        context.deleteDatabase(name);
        Files.write(new File(bodies, "legacy-request").toPath(), new byte[] {1, 2});
        Files.write(new File(bodies, "legacy-response").toPath(), new byte[7]);
        try (SQLiteDatabase db = context.openOrCreateDatabase(name, 0, null)) {
            db.execSQL(
                    "CREATE TABLE history (id TEXT PRIMARY KEY,time INTEGER,source TEXT,method TEXT,url TEXT,request_headers TEXT,request_body BLOB,status INTEGER,reason TEXT,response_headers TEXT,response_body BLOB,state TEXT,duration INTEGER,error TEXT,bytes INTEGER,project_id TEXT,sequence INTEGER,request_protocol TEXT,response_protocol TEXT,request_trailers TEXT,response_trailers TEXT)");
            db.execSQL(
                    "CREATE TABLE projects (id TEXT PRIMARY KEY,name TEXT,created INTEGER,updated INTEGER,next_sequence INTEGER)");
            db.execSQL("INSERT INTO projects VALUES('default','Default project',1,2,8)");
            db.execSQL(
                    "INSERT INTO history VALUES('legacy',10,'Browser','GET','https://example.com/old.JSON?q=1','X-Test: keep','legacy-request',200,'OK','','legacy-response','Completed',25,'',9,'default',7,'HTTP/2','HTTP/2','','')");
            db.setVersion(5);
        }
        store = new HistoryStore(context, name);
        var page =
                store.page(
                        "default",
                        HistoryQuery.builder().host("EXAMPLE.COM").extension("json").build(),
                        null,
                        100,
                        null);
        assertEquals(1, page.total());
        assertEquals(7, page.items().get(0).responseBytes());
        assertEquals(7, page.items().get(0).sequenceNumber());
        assertEquals(9, store.projects().get(0).bytes());
        assertArrayEquals(new byte[] {1, 2}, store.get("default", "legacy").request().body());
        assertEquals(8, store.save(fixture(8, 200)));
    }

    @Test
    public void queryLatencyFixtureUsesTenThousandSummaries() throws Exception {
        seed(10000);
        double[] samples = new double[20];
        for (int i = 0; i < samples.length; i++) {
            long start = System.nanoTime();
            var page =
                    store.page(
                            "default",
                            HistoryQuery.all().withText("item-42.json"),
                            null,
                            100,
                            null);
            samples[i] = (System.nanoTime() - start) / 1_000_000d;
            assertEquals(1, page.total());
        }
        Arrays.sort(samples);
        double meanMs = Arrays.stream(samples).average().orElseThrow();
        android.util.Log.i(
                "GingersnapHistoryBench",
                "10000-row substring search: mean=" + meanMs + " ms, p95=" + samples[18] + " ms");
        assertTrue("Queries must remain comfortably off the UI thread: " + meanMs, meanMs < 1500);
    }
}

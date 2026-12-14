package io.frankheat.gingersnap;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.*;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import org.junit.runner.RunWith;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.Exchange;

@RunWith(AndroidJUnit4.class)
public class SitemapStoreTest {
    private HistoryStore history;
    private SitemapStore sitemap;
    private String name;
    private Context context;

    @Before
    public void setup() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        name = "sitemap-" + UUID.randomUUID() + ".db";
        history = new HistoryStore(context, name);
        sitemap = new SitemapStore(history);
    }

    @After
    public void cleanup() {
        history.close();
        context.deleteDatabase(name);
        remove(new java.io.File(context.getNoBackupFilesDir(), name + "-bodies"));
    }

    private void remove(java.io.File file) {
        var children = file.listFiles();
        if (children != null) for (var child : children) remove(child);
        file.delete();
    }

    private Exchange fixture(String id, String url) {
        return new Exchange(
                id,
                100,
                "Browser",
                new Request(
                        "GET",
                        URI.create(url),
                        List.of(new Header("X-Test", "retained")),
                        "request-bytes".getBytes(StandardCharsets.UTF_8)),
                new Response(
                        200, "OK", List.of(), "response-bytes".getBytes(StandardCharsets.UTF_8)),
                "Completed",
                4,
                "");
    }

    private List<SitemapNode> nodes(SitemapNode parent) {
        return sitemap.nodes("default", parent, "", "", 100, null).nodes();
    }

    private SitemapNode node(String origin, String path, boolean branch) {
        return new SitemapNode(origin, path, branch, 0);
    }

    @Test
    public void originsAndImmediateChildrenRespectSchemesPortsQueriesAndEncodedBoundaries()
            throws Exception {
        String origin = "https://example.test";
        String[] urls = {
            origin,
            origin + "/api",
            origin + "/api/",
            origin + "/api/v1/items?a=1",
            origin + ":443/api/v1/items?a=2",
            origin + "/api%2Fsecret",
            origin + "/api2/other",
            "http://example.test/api",
            "https://example.test:8443/api",
            "https://sub.example.test/api"
        };
        for (int i = 0; i < urls.length; i++) history.save("default", fixture("r" + i, urls[i]));
        assertEquals(4, nodes(null).size());
        assertEquals(
                7,
                nodes(null).stream()
                        .filter(n -> n.origin().equals(origin))
                        .findFirst()
                        .orElseThrow()
                        .requests());
        var root = node(origin, "", true);
        assertEquals(
                List.of("/", "/api", "/api%2Fsecret", "/api/", "/api2/"),
                nodes(root).stream().map(SitemapNode::path).toList());
        var api = node(origin, "/api/", true);
        assertEquals(List.of("/api/v1/"), nodes(api).stream().map(SitemapNode::path).toList());
        assertEquals(3, history.page("default", api.query(), null, 100, null).total());
        var leaf = node(origin, "/api/v1/items", false);
        assertEquals(2, history.page("default", leaf.query(), null, 100, null).total());
        assertEquals(
                1,
                history.page("default", node(origin, "/", false).query(), null, 100, null).total());
        assertEquals(
                1, sitemap.nodes("default", null, "SUB.EXAMPLE", "", 100, null).nodes().size());
        assertTrue(sitemap.nodes("default", null, "%_", "", 100, null).nodes().isEmpty());
        var other = history.createProject("Other");
        assertTrue(sitemap.nodes(other.id(), null, "", "", 100, null).nodes().isEmpty());
        history.save("default", fixture("r1", "https://moved.example/new"));
        assertEquals(
                0,
                history.page("default", node(origin, "/api", false).query(), null, 100, null)
                        .total());
        assertEquals(5, nodes(null).size());
        history.clear("default");
        assertTrue(nodes(null).isEmpty());
    }

    @Test
    public void treeAndRequestPagingDoNotReadBodiesAndUseLiteralPrefixRanges() throws Exception {
        SQLiteDatabase db = history.getWritableDatabase();
        db.beginTransaction();
        try {
            for (int i = 0; i < 1500; i++)
                db.execSQL(
                        "INSERT INTO history(id,project_id,sequence,time,source,method,url,path,origin,host,state,bytes,duration,response_length) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                        new Object[] {
                            "p" + i,
                            "default",
                            i + 1,
                            i,
                            "Intruder",
                            "GET",
                            "https://large.example/a%25_*/item-"
                                    + String.format(Locale.ROOT, "%04d", i),
                            "/a%25_*/item-" + String.format(Locale.ROOT, "%04d", i),
                            "https://large.example",
                            "large.example",
                            "Completed",
                            0,
                            1,
                            0
                        });
            db.execSQL(
                    "UPDATE projects SET request_count=1500,next_sequence=1501 WHERE id='default'");
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        SitemapNode folder = node("https://large.example", "/a%25_*/", true);
        String after = "";
        int count = 0;
        Set<String> paths = new HashSet<>();
        do {
            var page = sitemap.nodes("default", folder, "", after, 100, null);
            assertTrue(page.nodes().size() <= 100);
            for (var child : page.nodes()) assertTrue(paths.add(child.path()));
            count += page.nodes().size();
            if (!page.more()) break;
            after = SitemapStore.cursor(folder, page.nodes().get(page.nodes().size() - 1));
        } while (true);
        assertEquals(1500, count);
        int requests = 0;
        HistoryQuery.Position before = null;
        do {
            var page = sitemap.requests("default", folder.query(), before, 100, null);
            requests += page.items().size();
            assertEquals(1500, page.total());
            for (var item : page.items()) assertEquals(0, item.request().body().length);
            before = page.next();
            if (!page.hasMore()) break;
        } while (true);
        assertEquals(1500, requests);
        StringBuilder plan = new StringBuilder();
        var spec = folder.query().sql("default", null);
        try (Cursor c =
                db.rawQuery(
                        "EXPLAIN QUERY PLAN SELECT id FROM history WHERE " + spec.where(),
                        spec.arguments().toArray(new String[0]))) {
            while (c.moveToNext()) plan.append(c.getString(3));
        }
        assertTrue(
                plan.toString(),
                plan.toString().contains("SEARCH") && plan.toString().contains("INDEX"));
        CancellationSignal signal = new CancellationSignal();
        signal.cancel();
        try {
            sitemap.nodes("default", null, "", "", 100, signal);
            fail("Cancelled query executed");
        } catch (OperationCanceledException expected) {
        }
    }

    @Test
    public void removalPersistsButHistoryAndLateUpdatesRemainIntact() throws Exception {
        var parent = node("https://remove.example", "/ddm/", true);
        var root = node("https://remove.example", "", true);
        history.save("default", fixture("remove-1", root.origin() + "/ddm/one?a=1"));
        history.save("default", fixture("remove-2", root.origin() + "/ddm/nested/two"));
        history.save("default", fixture("keep-prefix", root.origin() + "/ddm-other/one"));
        history.save("default", fixture("keep-leaf", root.origin() + "/ddm"));
        history.save("default", fixture("keep-scheme", "http://remove.example/ddm/one"));
        var other = history.createProject("Removal other");
        history.save(other.id(), fixture("other-project", root.origin() + "/ddm/one"));
        long total = history.count("default", "");
        byte[] bytes = history.get("default", "remove-1").response().body();
        assertEquals(2, sitemap.remove("default", parent));
        assertEquals(0, history.page("default", parent.query(), null, 100, null).total());
        assertEquals(total, history.count("default", ""));
        assertArrayEquals(bytes, history.get("default", "remove-1").response().body());
        assertEquals(1, sitemap.nodes(other.id(), null, "", "", 100, null).nodes().size());
        HistoryStore.Change late =
                history.saveChange("default", fixture("remove-1", root.origin() + "/ddm/one?a=1"));
        assertFalse(late.sitemapVisible());
        assertEquals(0, history.page("default", parent.query(), null, 100, null).total());
        history.close();
        history = new HistoryStore(context, name);
        sitemap = new SitemapStore(history);
        assertEquals(0, history.page("default", parent.query(), null, 100, null).total());
        history.save("default", fixture("new-capture", root.origin() + "/ddm/new"));
        assertEquals(1, history.page("default", parent.query(), null, 100, null).total());
        assertEquals(3, sitemap.remove("default", root));
        assertTrue(nodes(null).stream().noneMatch(n -> n.origin().equals(root.origin())));
        assertEquals(total + 1, history.count("default", ""));
    }

    @Test
    public void leafRemovalDoesNotRemoveDirectoryAndFeedIgnoresHiddenUpdates() throws Exception {
        var leaf = node("https://leaf.example", "/entry", false);
        history.save("default", fixture("leaf", leaf.origin() + "/entry?a=1"));
        history.save("default", fixture("directory", leaf.origin() + "/entry/child"));
        assertEquals(1, sitemap.remove("default", leaf));
        assertEquals(1, nodes(null).get(0).requests());
        var feed =
                new HistoryFeed(
                        sitemap::requests,
                        error -> {
                            throw new AssertionError(error);
                        },
                        () -> {});
        try {
            feed.open("default", new HistoryStore.Page(List.of(), false, 0, 0, null));
            feed.setQuery(leaf.query());
            long end = System.currentTimeMillis() + 5000;
            while (feed.loading() && System.currentTimeMillis() < end) Thread.sleep(10);
            assertFalse(feed.loading());
            assertTrue(feed.snapshot().items().isEmpty());
            feed.saved(
                    history.saveChange("default", fixture("leaf", leaf.origin() + "/entry?a=1")));
            assertTrue(feed.snapshot().items().isEmpty());
            assertEquals(0, feed.total());
            feed.saved(
                    history.saveChange("default", fixture("fresh", leaf.origin() + "/entry?a=2")));
            assertEquals(1, feed.total());
            assertEquals(
                    List.of("fresh"), feed.snapshot().items().stream().map(Exchange::id).toList());
        } finally {
            feed.close();
        }
    }

    @Test
    public void literalUnicodeAndEmptyPathSegmentsRemainDistinct() throws Exception {
        for (String path : List.of("/😀/", "/😀/leaf", "//empty", "/a%2Fb"))
            history.save(
                    "default",
                    fixture(UUID.randomUUID().toString(), "https://unicode.example" + path));
        var parent = node("https://unicode.example", "/😀/", true);
        assertEquals(List.of("/😀/leaf"), nodes(parent).stream().map(SitemapNode::path).toList());
        assertEquals(2, history.page("default", parent.query(), null, 100, null).total());
        assertEquals(
                List.of("//empty"),
                nodes(node("https://unicode.example", "//", true)).stream()
                        .map(SitemapNode::path)
                        .toList());
    }

    @Test
    public void migrationBackfillsOnlyMetadataAndPreservesMessagesAndSequences() throws Exception {
        history.save("default", fixture("retained", "https://Example.test:443/a%2Fb?q=1"));
        long sequence = history.get("default", "retained").sequenceNumber();
        history.close();
        try (SQLiteDatabase db = context.openOrCreateDatabase(name, 0, null)) {
            db.execSQL(
                    "INSERT INTO history(id,project_id,sequence,url) VALUES('damaged','default',100,NULL)");
            db.execSQL("DROP INDEX history_project_origin_path");
            db.execSQL("DROP INDEX history_project_origin_time");
            db.execSQL("ALTER TABLE history RENAME COLUMN origin TO previous_origin");
            db.execSQL("ALTER TABLE history RENAME COLUMN sitemap_visible TO previous_visibility");
            db.setVersion(9);
        }
        history = new HistoryStore(context, name);
        sitemap = new SitemapStore(history);
        assertEquals("https://example.test", nodes(null).get(0).origin());
        Exchange item = history.get("default", "retained");
        assertEquals(sequence, item.sequenceNumber());
        assertArrayEquals("request-bytes".getBytes(StandardCharsets.UTF_8), item.request().body());
        assertArrayEquals(
                "response-bytes".getBytes(StandardCharsets.UTF_8), item.response().body());
        assertEquals("retained", header(item.request().headers(), "X-Test"));
        assertEquals("/a%2Fb", nodes(nodes(null).get(0)).get(0).path());
    }
}

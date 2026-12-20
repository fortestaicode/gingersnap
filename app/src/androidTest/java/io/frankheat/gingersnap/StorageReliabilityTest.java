package io.frankheat.gingersnap;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.Exchange;
import static org.junit.Assert.*;

/** Fault injection against real WAL transactions and retained, shared body files. */
@RunWith(AndroidJUnit4.class)
public class StorageReliabilityTest {
    private Context context;
    private HistoryStore history;
    private String database;
    private File root;

    @Before
    public void setup() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        database = "reliability-" + UUID.randomUUID() + ".db";
        history = new HistoryStore(context, database);
        root = history.bodyDirectory();
    }

    @After
    public void cleanup() throws Exception {
        history.close();
        context.deleteDatabase(database);
        if (root.exists())
            try (var paths = Files.walk(root.toPath())) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toList())
                    Files.deleteIfExists(path);
            }
    }

    private Exchange capture(byte value) {
        return new Exchange(
                "retained",
                1,
                "Intruder",
                new Request(
                        "POST",
                        java.net.URI.create("https://example.test/"),
                        List.of(),
                        new byte[] {value, 1}),
                new Response(200, "OK", List.of(), new byte[] {value, 2, 3}),
                "Completed",
                4,
                "");
    }

    private IntruderStore.Run retain(Exchange exchange) throws Exception {
        IntruderStore intruder = new IntruderStore(history);
        var spec = IntruderSpec.from(exchange.request());
        var tab = intruder.create("default", spec);
        var run = intruder.createRun("default", tab.id(), spec, 1);
        history.save(exchange);
        intruder.result(run.id(), 1, exchange, List.of("payload"), List.of());
        return run;
    }

    @Test
    public void sessionOrderSurvivesUpgradeAndBulkDeletionIsAtomic() throws Exception {
        var spec = IntruderSpec.from(capture((byte) 1).request());
        var original = new IntruderStore(history);
        var a = original.create("default", spec);
        var b = original.create("default", spec);
        var c = original.create("default", spec);
        var db = history.getWritableDatabase();
        db.execSQL(
                "CREATE TABLE old_tabs AS SELECT id, project_id, number, name FROM intruder_tabs");
        db.execSQL("DROP TABLE intruder_tabs");
        db.execSQL("ALTER TABLE old_tabs RENAME TO intruder_tabs");
        db.setVersion(18);
        history.close();
        history = new HistoryStore(context, database);
        var store = new IntruderStore(history);
        assertEquals(List.of(a, b, c), store.workspace("default").tabs());
        store.reorder("default", List.of(c, a, b));
        assertEquals(c.id(), store.workspace("default").selected());
        var d = store.create("default", spec);
        assertEquals(List.of(c, a, b, d), store.workspace("default").tabs());
        var other = store.create(history.createProject("Other").id(), spec);
        assertThrows(
                IOException.class,
                () ->
                        store.deleteTabs(
                                "default",
                                new LinkedHashSet<>(List.of(c.id(), other.id())),
                                a.id()));
        assertEquals(List.of(c, a, b, d), store.workspace("default").tabs());
        assertEquals(spec.template(), store.draft("default", c.id()).template());
        assertEquals(List.of(other), store.workspace(other.project()).tabs());
        store.deleteTabs("default", Set.of(c.id(), d.id()), b.id());
        assertEquals(
                new IntruderStore.Workspace(List.of(a, b), b.id()), store.workspace("default"));
    }

    @Test
    public void historyUpdatesCannotDeleteBodiesRetainedByIntruder() throws Exception {
        var original = capture((byte) 4);
        var run = retain(original);
        history.save(capture((byte) 9));
        IntruderStore intruder = new IntruderStore(history);
        assertArrayEquals(
                original.request().body(),
                intruder.exchange("default", run.id(), 1).request().body());
        assertArrayEquals(
                original.response().body(),
                intruder.exchange("default", run.id(), 1).response().body());
        assertArrayEquals(
                new byte[] {9, 2, 3}, history.get("default", "retained").response().body());
        history.clear();
        history.cleanupBodies();
        assertArrayEquals(
                original.response().body(),
                intruder.exchange("default", run.id(), 1).response().body());
        intruder.deleteTab("default", run.tab());
        assertEquals(
                0,
                Arrays.stream(Objects.requireNonNull(root.listFiles()))
                        .filter(File::isFile)
                        .count());
    }

    @Test
    public void enclosingTransactionRollbackRestoresReadableOriginalBodies() throws Exception {
        Exchange original = capture((byte) 5);
        history.save(original);
        SQLiteDatabase db = history.getWritableDatabase();
        db.beginTransaction();
        try {
            history.save(capture((byte) 8));
            assertArrayEquals(
                    new byte[] {8, 2, 3}, history.get("default", "retained").response().body());
        } finally {
            db.endTransaction();
        }
        assertArrayEquals(
                original.request().body(), history.get("default", "retained").request().body());
        assertArrayEquals(
                original.response().body(), history.get("default", "retained").response().body());
        assertEquals(1, history.projects().get(0).count());
        history.cleanupBodies();
        assertEquals(
                2,
                Arrays.stream(Objects.requireNonNull(root.listFiles()))
                        .filter(File::isFile)
                        .count());
    }

    @Test
    public void failedDatabaseCommitCleansNewFilesAndPreservesPreviousCapture() throws Exception {
        Exchange original = capture((byte) 6);
        history.save(original);
        history.getWritableDatabase()
                .execSQL(
                        "CREATE TRIGGER fail_capture BEFORE UPDATE ON history BEGIN SELECT RAISE(ABORT,'Simulated storage failure'); END");
        try {
            history.save(capture((byte) 7));
            fail("Expected injected storage failure");
        } catch (android.database.sqlite.SQLiteException expected) {
            assertTrue(expected.getMessage().contains("Simulated storage failure"));
        }
        assertArrayEquals(
                original.response().body(), history.get("default", "retained").response().body());
        assertEquals(
                2,
                Arrays.stream(Objects.requireNonNull(root.listFiles()))
                        .filter(File::isFile)
                        .count());
        assertEquals(1, history.projects().get(0).count());
    }

    @Test
    public void schema8UpgradeKeepsRunBodiesAndAddsIndexedReferenceChecks() throws Exception {
        Exchange original = capture((byte) 3);
        var run = retain(original);
        history.close();
        try (SQLiteDatabase db = context.openOrCreateDatabase(database, 0, null)) {
            db.execSQL("DROP INDEX intruder_request_body_ref");
            db.execSQL("DROP INDEX intruder_response_body_ref");
            db.execSQL("DROP TABLE notes_current");
            db.execSQL("DROP TABLE notes");
            db.setVersion(8);
        }
        history = new HistoryStore(context, database);
        assertTrue("Schema 8 was not upgraded", history.getReadableDatabase().getVersion() > 8);
        assertArrayEquals(
                original.response().body(),
                new IntruderStore(history).exchange("default", run.id(), 1).response().body());
        StringBuilder plan = new StringBuilder();
        try (var c =
                history.getReadableDatabase()
                        .rawQuery(
                                "EXPLAIN QUERY PLAN SELECT 1 FROM intruder_results WHERE request_body=? OR response_body=? LIMIT 1",
                                new String[] {"old", "old"})) {
            while (c.moveToNext()) plan.append(c.getString(3));
        }
        assertTrue(plan.toString(), plan.toString().contains("intruder_request_body_ref"));
        assertTrue(plan.toString(), plan.toString().contains("intruder_response_body_ref"));
    }

    @Test
    public void anOlderRepeaterSidecarCannotBeReadAsANewerResponseAfterFailedReplacement()
            throws Exception {
        String tab = UUID.randomUUID().toString();
        Response old = new Response(200, "OK", List.of(), new byte[] {1, 2, 3});
        history.saveRepeaterResponse("default", tab, old, "old-exchange");
        assertArrayEquals(
                old.body(), history.repeaterResponse("default", tab, "old-exchange").body());
        assertNull(
                "Old response bytes were returned for a new exchange ID",
                history.repeaterResponse("default", tab, "new-exchange"));
        Response fresh = new Response(201, "Created", List.of(), new byte[] {4, 5});
        history.saveRepeaterResponse("default", tab, fresh, "new-exchange");
        assertArrayEquals(
                fresh.body(), history.repeaterResponse("default", tab, "new-exchange").body());
    }
}

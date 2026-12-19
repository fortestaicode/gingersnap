package io.frankheat.gingersnap;

import android.content.Context;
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

@RunWith(AndroidJUnit4.class)
public class HistoryClearStorageTest {
    private Context context;
    private HistoryStore store;
    private String name;

    @Before
    public void setup() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        name = "history-clear-" + UUID.randomUUID() + ".db";
        store = new HistoryStore(context, name);
    }

    @After
    public void cleanup() throws Exception {
        store.close();
        context.deleteDatabase(name);
        try (var walk = Files.walk(store.bodyDirectory().toPath())) {
            for (var path : walk.sorted(Comparator.reverseOrder()).toList())
                Files.deleteIfExists(path);
        }
    }

    private Exchange row(String id, String state) {
        return new Exchange(
                id,
                System.currentTimeMillis(),
                "Browser",
                new Request(
                        "POST",
                        java.net.URI.create("https://clear.example/" + id),
                        List.of(),
                        new byte[] {1, 2}),
                new Response(200, "OK", List.of(), new byte[] {3, 4, 5}),
                state,
                1,
                "");
    }

    private void collect(String project) throws Exception {
        var plan = store.prepareCleanup(project);
        while (store.cleanupClearedHistory(plan, 2).hasMore()) {}
    }

    @Test
    public void metadataClearIsImmediateAndCleanupKeepsPendingAndOtherProjects() throws Exception {
        String owner = "default", other = store.createProject("Other").id();
        store.save(owner, row("completed", "Completed"));
        store.save(owner, row("pending", "Pending"));
        store.save(owner, row("running", "In progress"));
        store.save(other, row("other", "Completed"));
        var result = store.clearRecords(owner);
        assertEquals(1, result.requests());
        assertEquals(3, result.work());
        try {
            store.get(owner, "completed");
            fail("Cleared request is still available");
        } catch (IOException expected) {
        }
        assertEquals(2, store.count(owner, ""));
        assertEquals(1, store.count(other, ""));
        assertEquals(8, Objects.requireNonNull(store.bodyDirectory().list()).length);
        var first = store.cleanupClearedHistory(store.prepareCleanup(owner), 1);
        assertEquals(1, first.processed());
        assertTrue(first.hasMore());
        collect(owner);
        assertEquals(6, Objects.requireNonNull(store.bodyDirectory().list()).length);
        assertArrayEquals(new byte[] {3, 4, 5}, store.get(other, "other").response().body());
        store.save(owner, row("pending", "Completed"));
        assertEquals(2, store.count(owner, ""));
        assertEquals(4, store.save(owner, row("new-request", "Completed")));
    }

    @Test
    public void sharedIntruderAndLegacyBodyReferencesArePreserved() throws Exception {
        store.save(row("shared", "Completed"));
        String other = store.createProject("Legacy references").id();
        store.save(other, row("legacy", "Completed"));
        var db = store.getWritableDatabase();
        new IntruderStore(store)
                .result("retained-run", 1, store.get("default", "shared"), List.of(), List.of());
        db.execSQL(
                "UPDATE history SET response_body=(SELECT response_body FROM history WHERE id='shared') WHERE id='legacy'");
        store.clearRecords("default");
        collect("default");
        assertArrayEquals(new byte[] {3, 4, 5}, store.get(other, "legacy").response().body());
        try (var cursor =
                db.rawQuery(
                        "SELECT request_body,response_body FROM intruder_results WHERE run_id='retained-run'",
                        null)) {
            assertTrue(cursor.moveToFirst());
            assertArrayEquals(
                    new byte[] {1, 2},
                    Files.readAllBytes(
                            new File(store.bodyDirectory(), cursor.getString(0)).toPath()));
            assertArrayEquals(
                    new byte[] {3, 4, 5},
                    Files.readAllBytes(
                            new File(store.bodyDirectory(), cursor.getString(1)).toPath()));
        }
    }

    @Test
    public void cleanupResumesAfterReopenAndLateCallbacksCannotResurrectClearedRows()
            throws Exception {
        var original = row("late", "Completed");
        store.save(original);
        store.clearRecords("default");
        assertNull(store.saveChange("default", original).after());
        store.close();
        store = new HistoryStore(context, name);
        assertEquals(Long.valueOf(3), store.pendingHistoryCleanup().get("default"));
        assertNull(store.saveChange("default", original).after());
        collect("default");
        assertEquals(0, store.count("default", ""));
        assertTrue(store.pendingHistoryCleanup().isEmpty());
        assertEquals(0, Objects.requireNonNull(store.bodyDirectory().list()).length);
        assertEquals(2, store.save(row("fresh", "Completed")));
    }

    @Test
    public void rollbackNeverDeletesBodiesOrLeavesClearedMarkers() throws Exception {
        store.save(row("rollback", "Completed"));
        var db = store.getWritableDatabase();
        db.beginTransaction();
        try {
            store.clear();
            assertEquals(0, store.count("default", ""));
            assertEquals(2, Objects.requireNonNull(store.bodyDirectory().list()).length);
        } finally {
            db.endTransaction();
        }
        assertEquals(1, store.count("default", ""));
        assertTrue(store.pendingHistoryCleanup().isEmpty());
        assertNotNull(store.saveChange("default", row("rollback", "Completed")).after());
        assertArrayEquals(new byte[] {3, 4, 5}, store.get("default", "rollback").response().body());
    }

    @Test
    public void lastBatchRemovesAtomicSidecarsEvenWhenTheMainFileIsGone() throws Exception {
        store.save(row("finish", "Completed"));
        var result = store.clearRecords("default");
        assertEquals(3, result.work());
        File[] files = Objects.requireNonNull(store.bodyDirectory().listFiles());
        assertEquals(2, files.length);
        for (File file : files) {
            Files.write(new File(file + ".new").toPath(), new byte[] {1});
            Files.write(new File(file + ".bak").toPath(), new byte[] {2});
        }
        Files.delete(files[0].toPath());
        var plan = store.prepareCleanup("default");
        var first = store.cleanupClearedHistory(plan, 2);
        assertEquals(2, first.processed());
        assertTrue(first.hasMore());
        var last = store.cleanupClearedHistory(plan, 1);
        assertEquals(1, last.processed());
        assertFalse(last.hasMore());
        assertEquals(0, Objects.requireNonNull(store.bodyDirectory().list()).length);
        assertTrue(store.pendingHistoryCleanup().isEmpty());
    }

    @Test
    public void bulkCleanupOnlyRemovesSidecarsForUnreferencedQueuedBodies() throws Exception {
        var db = store.getWritableDatabase();
        store.save(row("retained", "Completed"));
        String retained =
                android.database.DatabaseUtils.stringForQuery(
                        db, "SELECT response_body FROM history WHERE id='retained'", null);
        db.beginTransaction();
        try {
            for (int i = 0; i < HistoryStore.CLEANUP_BATCH_SIZE; i++) {
                db.execSQL(
                        "INSERT INTO history_body_garbage VALUES (?, 'default')",
                        new Object[] {"bulk-" + i});
            }
            db.execSQL(
                    "INSERT INTO history_body_garbage VALUES (?, 'default')",
                    new Object[] {retained});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        var dir = store.bodyDirectory().toPath();
        for (String file : List.of("bulk-0.bak", "bulk-1.new", retained + ".bak", "other.new"))
            Files.write(dir.resolve(file), new byte[] {1});
        collect("default");
        assertFalse(Files.exists(dir.resolve("bulk-0.bak")));
        assertFalse(Files.exists(dir.resolve("bulk-1.new")));
        assertTrue(Files.exists(dir.resolve(retained)));
        assertTrue(Files.exists(dir.resolve(retained + ".bak")));
        assertTrue(Files.exists(dir.resolve("other.new")));
        assertTrue(store.pendingHistoryCleanup().isEmpty());
    }

    @Test
    public void invalidBodyNameAbortsCleanupWithoutDroppingTheQueue() throws Exception {
        var db = store.getWritableDatabase();
        db.execSQL("INSERT INTO history_body_garbage VALUES ('../other', 'default')");
        assertThrows(
                IOException.class,
                () -> store.cleanupClearedHistory(store.prepareCleanup("default"), 128));
        assertEquals(Long.valueOf(1), store.pendingHistoryCleanup().get("default"));
    }

    @Test
    public void unlinkFailureLeavesDurableWorkForRetry() throws Exception {
        store.save(row("retry", "Completed"));
        store.clearRecords("default");
        String candidate;
        try (var cursor =
                store.getReadableDatabase()
                        .rawQuery("SELECT name FROM history_body_garbage LIMIT 1", null)) {
            assertTrue(cursor.moveToFirst());
            candidate = cursor.getString(0);
        }
        File blocked = new File(store.bodyDirectory(), candidate);
        assertTrue(blocked.delete());
        assertTrue(blocked.mkdir());
        File child = new File(blocked, "block");
        Files.write(child.toPath(), new byte[] {1});
        try {
            store.cleanupClearedHistory(store.prepareCleanup("default"), 128);
            fail("Expected cleanup failure");
        } catch (IOException expected) {
        }
        assertEquals(Long.valueOf(3), store.pendingHistoryCleanup().get("default"));
        assertTrue(child.delete());
        assertTrue(blocked.delete());
        collect("default");
        assertTrue(store.pendingHistoryCleanup().isEmpty());
    }

    @Test
    public void migrationFromVersionElevenPreservesCapturesAndCreatesCleanupIndexes()
            throws Exception {
        store.save(row("upgrade", "Completed"));
        var db = store.getWritableDatabase();
        for (String table :
                List.of("history_cleared", "history_body_garbage", "history_search_garbage"))
            db.execSQL("DROP TABLE " + table);
        db.execSQL("DROP INDEX history_request_body_ref");
        db.execSQL("DROP INDEX history_response_body_ref");
        db.execSQL("DROP TABLE notes_current");
        db.execSQL("DROP TABLE notes");
        db.setVersion(11);
        store.close();
        store = new HistoryStore(context, name);
        assertArrayEquals(new byte[] {3, 4, 5}, store.get("default", "upgrade").response().body());
        assertTrue(store.pendingHistoryCleanup().isEmpty());
        store.clear();
        assertEquals(0, store.count("default", ""));
    }

    @Test
    public void selectedDeletionRetainsOthersAndCannotBeResurrected() throws Exception {
        String other = store.createProject("Other selection").id();
        var removed = row("remove", "Completed");
        store.save(removed);
        store.save(row("keep", "Completed"));
        store.save(row("pending", "Pending"));
        store.save(other, row("other", "Completed"));
        var result = store.clearRecords("default", Set.of("remove", "other", "pending", "missing"));
        assertEquals(1, result.requests());
        assertEquals(2, store.count("default", ""));
        assertEquals(1, store.count(other, ""));
        assertNull(store.saveChange("default", removed).after());
        collect("default");
        assertArrayEquals(new byte[] {3, 4, 5}, store.get("default", "keep").response().body());
        assertNotNull(store.get("default", "pending"));
        assertNotNull(store.get(other, "other"));
        assertEquals(4, store.save(row("next", "Completed")));
        assertEquals(0, store.clearRecords("default", Set.of()).requests());
    }

    @Test
    public void selectedDeletionBatchesLargeSelectionsAndUpdatesProjectTotals() throws Exception {
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < 330; i++) {
            String id = "batch-" + i;
            ids.add(id);
            store.save(row(id, "Completed"));
        }
        store.save(row("survivor", "Completed"));
        assertEquals(330, store.clearRecords("default", ids).requests());
        assertEquals(1, store.count("default", ""));
        collect("default");
        try (var cursor =
                store.getReadableDatabase()
                        .rawQuery(
                                "SELECT request_count,total_bytes,next_sequence FROM projects WHERE id='default'",
                                null)) {
            assertTrue(cursor.moveToFirst());
            assertEquals(1, cursor.getInt(0));
            assertEquals(5, cursor.getInt(1));
            assertEquals(332, cursor.getInt(2));
        }
        assertEquals(2, Objects.requireNonNull(store.bodyDirectory().list()).length);
    }
}

package io.frankheat.gingersnap;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class HistoryClearPerformanceTest {
    private Context context;
    private HistoryStore store;
    private String name;

    @Before
    public void setup() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        name = "clear-benchmark-" + UUID.randomUUID() + ".db";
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

    private void seed(int count, int kib) throws Exception {
        var db = store.getWritableDatabase();
        String body = "image and response fixture ".repeat(1000).substring(0, kib * 1024);
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        // One bulk transaction avoids measuring individual commits while preparing the fixture.
        db.beginTransaction();
        try (var row =
                        db.compileStatement(
                                "INSERT INTO history(id,project_id,time,source,method,url,request_body,status,reason,response_body,state,duration,error,bytes,sequence,response_length,host,path,search_text) VALUES(?,'default',?,'Browser','GET',?,'',200,'OK',?,'Completed',1,'',?,?,?,'clear.example','/image.png','fixture')");
                var search =
                        db.compileStatement(
                                "INSERT INTO history_search(history_id,part,content) VALUES(?,3,?)")) {
            for (int i = 0; i < count; i++) {
                String id = "clear-row-" + i, file = "clear-body-" + i;
                Files.write(new File(store.bodyDirectory(), file).toPath(), bytes);
                row.bindString(1, id);
                row.bindLong(2, i);
                row.bindString(3, "https://clear.example/" + i + ".png");
                row.bindString(4, file);
                row.bindLong(5, bytes.length);
                row.bindLong(6, i + 1);
                row.bindLong(7, bytes.length);
                row.executeInsert();
                search.bindString(1, id);
                search.bindString(2, body);
                search.executeInsert();
            }
            db.execSQL(
                    "UPDATE projects SET request_count=?,total_bytes=?,next_sequence=? WHERE id='default'",
                    new Object[] {count, (long) count * bytes.length, count + 1});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    @Test
    public void clearingSixThousandResponsesReclaims150MiB() throws Exception {
        benchmark(6000, 25);
    }

    // Opt in with -e clear_rows 1000, 10000 or 50000. One file and one search row per response.
    @Test
    public void storageScaling() throws Exception {
        String rows = InstrumentationRegistry.getArguments().getString("clear_rows");
        Assume.assumeNotNull(rows);
        benchmark(Integer.parseInt(rows), 1);
    }

    private void benchmark(int count, int kib) throws Exception {
        seed(count, kib);
        long start = System.nanoTime();
        var cleared = store.clearRecords("default");
        long records = System.nanoTime() - start;
        assertEquals(count, cleared.requests());
        assertEquals(2L * count, cleared.work());
        assertEquals(0, store.count("default", ""));
        List<Long> batches = new ArrayList<>();
        long processed = 0;
        long storage = System.nanoTime();
        var plan = store.prepareCleanup("default");
        HistoryStore.CleanupBatch batch;
        do {
            long before = System.nanoTime();
            batch = store.cleanupClearedHistory(plan, HistoryStore.CLEANUP_BATCH_SIZE);
            batches.add(System.nanoTime() - before);
            processed += batch.processed();
        } while (batch.hasMore());
        long elapsed = System.nanoTime() - storage;
        assertEquals(cleared.work(), processed);
        assertTrue(store.pendingHistoryCleanup().isEmpty());
        assertEquals(
                0,
                android.database.DatabaseUtils.queryNumEntries(
                        store.getReadableDatabase(), "history_search"));
        assertEquals(0, Objects.requireNonNull(store.bodyDirectory().list()).length);
        Collections.sort(batches);
        HistoryScalePerformanceTest.report(
                String.format(
                        Locale.ROOT,
                        "HISTORY_CLEAR rows=%d kib=%d records_ms=%.2f storage_ms=%.2f batches=%d p95_ms=%.2f",
                        count,
                        kib,
                        records / 1e6,
                        elapsed / 1e6,
                        batches.size(),
                        batches.get((batches.size() * 95 - 1) / 100) / 1e6));
    }
}

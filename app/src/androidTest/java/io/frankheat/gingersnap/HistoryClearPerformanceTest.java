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

    private void seed(int count) throws Exception {
        var db = store.getWritableDatabase();
        String body = "image and response fixture ".repeat(1000).substring(0, 25 * 1024);
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        // One bulk transaction avoids measuring 6000 fsync calls while preparing the fixture.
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
        seed(6000);
        long start = System.nanoTime();
        var cleared = store.clearRecords("default");
        long records = (System.nanoTime() - start) / 1_000_000;
        assertEquals(6000, cleared.requests());
        assertEquals(12000, cleared.work());
        assertEquals(0, store.count("default", ""));
        int batches = 0;
        while (store.cleanupClearedHistory("default", 128).remaining() > 0) batches++;
        long elapsed = (System.nanoTime() - start) / 1_000_000;
        assertTrue(batches > 40);
        android.util.Log.i(
                "GingersnapClearBench",
                "clear 6000 / 150 MiB: records=" + records + " ms, total=" + elapsed + " ms");
        System.out.println("Clear benchmark: " + elapsed + " ms");
        assertEquals(0, store.count("default", ""));
        assertEquals(0, Objects.requireNonNull(store.bodyDirectory().list()).length);
    }
}

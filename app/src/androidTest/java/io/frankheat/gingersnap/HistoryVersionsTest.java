package io.frankheat.gingersnap;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.*;
import java.net.URI;
import java.nio.file.*;
import java.util.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.Exchange;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class HistoryVersionsTest {
    private Context context;
    private HistoryStore store;
    private String name;

    @Before
    public void setup() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        name = "versions-" + UUID.randomUUID() + ".db";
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

    private Request request(String path, byte value) {
        return new Request(
                "POST",
                URI.create("https://example.test/" + path),
                List.of(new Header("Content-Type", "application/octet-stream")),
                new byte[] {0, value, (byte) 255});
    }

    private Response response(int status, byte value) {
        return new Response(
                status,
                "Test",
                List.of(new Header("Content-Type", "application/octet-stream")),
                MessageBody.of(new byte[] {0, value, (byte) 255}),
                Protocol.HTTP_2,
                List.of(new Header("X-Trailer", "saved")));
    }

    private Exchange row() {
        return new Exchange(
                        "modified",
                        1,
                        "Browser",
                        request("modified", (byte) 2),
                        response(201, (byte) 4),
                        "Completed",
                        1,
                        "")
                .originals(request("original", (byte) 1), response(200, (byte) 3));
    }

    @Test
    public void versionsSurviveReopenAndSubsequentDeliveryUpdates() throws Exception {
        Exchange modified = row();
        store.save(modified);
        store.save(
                new Exchange(
                        modified.id(),
                        1,
                        "Browser",
                        modified.request(),
                        modified.response(),
                        "Client disconnected",
                        2,
                        "Browser stream closed"));
        store.close();
        store = new HistoryStore(context, name);
        Exchange restored = store.get("default", modified.id());
        assertEquals("/modified", restored.request().uri().getPath());
        assertEquals("/original", restored.originalRequest().uri().getPath());
        assertArrayEquals(new byte[] {0, 1, (byte) 255}, restored.originalRequest().body());
        assertArrayEquals(new byte[] {0, 3, (byte) 255}, restored.originalResponse().body());
        assertEquals(200, restored.originalResponse().status());
        assertEquals(201, restored.response().status());
        assertEquals(Protocol.HTTP_2, restored.originalResponse().protocol());
        assertEquals(
                List.of(new Header("X-Trailer", "saved")), restored.originalResponse().trailers());
        assertEquals(1, store.count("default", ""));
        assertEquals(1, restored.sequenceNumber());
    }

    @Test
    public void originalsRemainImmutableAndCleanupRetainsBothVersions() throws Exception {
        store.save(row());
        store.save(row().originals(request("different", (byte) 9), response(202, (byte) 9)));
        store.cleanupBodies();
        Exchange restored = store.get("default", "modified");
        assertEquals("/original", restored.originalRequest().uri().getPath());
        assertEquals(200, restored.originalResponse().status());
        assertArrayEquals(new byte[] {0, 1, (byte) 255}, restored.originalRequest().body());
        assertArrayEquals(new byte[] {0, 2, (byte) 255}, restored.request().body());
        assertArrayEquals(new byte[] {0, 3, (byte) 255}, restored.originalResponse().body());
    }

    @Test
    public void clearingHistoryReclaimsOriginalBodiesAndKeepsOtherProjects() throws Exception {
        store.save(row());
        String other = store.createProject("Other").id();
        store.save(
                other,
                new Exchange(
                        "other",
                        2,
                        "Browser",
                        request("other", (byte) 8),
                        null,
                        "Completed",
                        1,
                        ""));
        store.clear("default");
        assertNull(store.find("default", "modified"));
        assertNotNull(store.get(other, "other"));
        assertEquals(1, Objects.requireNonNull(store.bodyDirectory().list()).length);
    }

    @Test
    public void upgradingVersionThirteenPreservesCapturesAndAddsVersionStorage() throws Exception {
        Exchange plain =
                new Exchange(
                        "plain",
                        1,
                        "Browser",
                        request("plain", (byte) 1),
                        response(200, (byte) 2),
                        "Completed",
                        1,
                        "");
        store.save(plain);
        var db = store.getWritableDatabase();
        String schema;
        try (var cursor =
                db.rawQuery(
                        "SELECT sql FROM sqlite_master WHERE type='table' AND name='history'",
                        null)) {
            assertTrue(cursor.moveToFirst());
            schema = cursor.getString(0);
        }
        List<String> columns = new ArrayList<>(), objects = new ArrayList<>();
        try (var cursor = db.rawQuery("PRAGMA table_info(history)", null)) {
            while (cursor.moveToNext())
                if (!cursor.getString(1).startsWith("original_")) columns.add(cursor.getString(1));
        }
        try (var cursor =
                db.rawQuery(
                        "SELECT sql FROM sqlite_master WHERE tbl_name='history' AND type IN ('index','trigger') AND sql IS NOT NULL AND name NOT LIKE 'history_original_%'",
                        null)) {
            while (cursor.moveToNext()) objects.add(cursor.getString(0));
        }
        schema =
                schema.replaceAll(",\\s*original_(request|response)_(head|body) TEXT", "")
                        .replace("CREATE TABLE history", "CREATE TABLE history_v13");
        db.execSQL(schema);
        String list = String.join(",", columns);
        db.execSQL("INSERT INTO history_v13(" + list + ") SELECT " + list + " FROM history");
        db.execSQL("DROP TABLE history");
        db.execSQL("ALTER TABLE history_v13 RENAME TO history");
        for (String sql : objects) db.execSQL(sql);
        db.setVersion(13);
        store.close();
        store = new HistoryStore(context, name);
        assertArrayEquals(
                new byte[] {0, 1, (byte) 255}, store.get("default", "plain").request().body());
        assertNull(store.get("default", "plain").originalRequest());
        assertEquals(1, store.count("default", ""));
        store.save(row());
        assertNotNull(store.get("default", "modified").originalResponse());
    }

    @Test
    public void oldRowsAndIntruderResultsHaveNoInventedOriginals() throws Exception {
        Exchange plain =
                new Exchange(
                        "plain",
                        1,
                        "Browser",
                        request("plain", (byte) 1),
                        response(200, (byte) 2),
                        "Completed",
                        1,
                        "");
        store.save(plain);
        assertNull(store.get("default", "plain").originalRequest());
        assertNull(store.get("default", "plain").originalResponse());
        IntruderStore intruder = new IntruderStore(store);
        intruder.result("run", 1, plain, List.of(), List.of());
        Exchange result = intruder.exchange("default", "run", 1);
        assertNull(result.originalRequest());
        assertNull(result.originalResponse());
    }
}

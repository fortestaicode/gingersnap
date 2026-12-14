package io.frankheat.gingersnap;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.File;
import java.nio.file.Files;
import java.util.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class DownloadRecoveryTest {
    private Context context;
    private DownloadStore store;
    private String database;
    private File directory;

    @Before
    public void setup() throws Exception {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        database = "download-recovery-" + UUID.randomUUID() + ".db";
        directory =
                Files.createTempDirectory(context.getCacheDir().toPath(), "download-recovery-")
                        .toFile();
        store = new DownloadStore(context, database);
    }

    @After
    public void cleanup() throws Exception {
        store.close();
        context.deleteDatabase(database);
        try (var paths = Files.walk(directory.toPath())) {
            for (var path : paths.sorted(Comparator.reverseOrder()).toList())
                Files.deleteIfExists(path);
        }
    }

    private String record(String state) {
        String id = UUID.randomUUID().toString();
        store.create(
                new DownloadStore.Item(
                        id,
                        "https://example.test/file",
                        "file.bin",
                        "application/octet-stream",
                        state,
                        2,
                        -1,
                        123,
                        "previous error",
                        "project",
                        "exchange"));
        return id;
    }

    private void reopen() {
        store.close();
        store = new DownloadStore(context, database);
        store.recover(directory);
    }

    @Test
    public void finalFileSurvivesDeathBeforeCompletionWasCommitted() throws Exception {
        String id = record("Saving");
        byte[] bytes = {1, 2, 3, 4, 5};
        Files.write(new File(directory, id + ".download").toPath(), bytes);
        reopen();
        var item = store.get(id);
        assertEquals("Completed", item.state());
        assertEquals(bytes.length, item.received());
        assertEquals(bytes.length, item.total());
        assertEquals("", item.error());
        assertEquals("exchange", item.exchange());
        assertEquals("project", item.project());
        assertArrayEquals(
                bytes, Files.readAllBytes(new File(directory, id + ".download").toPath()));
        reopen();
        assertEquals(item, store.get(id));
    }

    @Test
    public void partialFileCannotBecomeACompletedDownload() throws Exception {
        String id = record("Downloading");
        Files.write(new File(directory, id + ".part").toPath(), new byte[] {1, 2});
        reopen();
        var item = store.get(id);
        assertEquals("Interrupted", item.state());
        assertEquals(2, item.received());
        assertEquals(-1, item.total());
        assertFalse(item.error().isEmpty());
    }

    @Test
    public void emptyFinalFilesAreValidAndTerminalStatesArePreserved() throws Exception {
        String empty = record("Saving"), canceled = record("Canceled"), failed = record("Failed");
        for (String id : List.of(empty, canceled, failed))
            Files.write(new File(directory, id + ".download").toPath(), new byte[0]);
        reopen();
        assertEquals("Completed", store.get(empty).state());
        assertEquals(0, store.get(empty).received());
        assertEquals(0, store.get(empty).total());
        assertEquals("Canceled", store.get(canceled).state());
        assertEquals("Failed", store.get(failed).state());
    }
}

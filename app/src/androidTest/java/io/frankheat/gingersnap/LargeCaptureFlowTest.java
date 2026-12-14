package io.frankheat.gingersnap;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class LargeCaptureFlowTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();

    @Test
    public void largeHistoryAndRepeaterBodiesSurviveReopenAndHistoryClear() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Session session = Session.get(context);
        long size = 12L * 1024 * 1024 + 31;
        String owner = session.projectId();
        try (var origin = new LargeResponseFixture(size, false, false)) {
            var result =
                    session.engine.replay(
                            new Request("GET", uri(origin.url()), List.of(), new byte[0]));
            assertEquals(result.error(), "Completed", result.state());
            session.flush().get(30, TimeUnit.SECONDS);
            var saved = session.exchange(owner, result.id()).get(20, TimeUnit.SECONDS);
            assertEquals(size, saved.responseBytes());
            assertTrue(saved.response().content().onDisk());
            byte[] expected = LargeResponseFixture.expected(size);
            try (InputStream input = saved.response().content().open()) {
                assertArrayEquals(expected, LargeResponseFixture.hash(input));
            }
            HistoryStore store = new HistoryStore(context);
            String tab = UUID.randomUUID().toString();
            try {
                store.saveRepeaterResponse(owner, tab, saved.response());
                Response restored = store.repeaterResponse(owner, tab);
                assertEquals(size, restored.content().length());
                try (InputStream input = restored.content().open()) {
                    assertArrayEquals(expected, LargeResponseFixture.hash(input));
                }
                store.saveRepeaterResponse(
                        owner, tab, new Response(200, "OK", List.of(), new byte[] {1}));
                try (InputStream input = restored.content().open()) {
                    assertArrayEquals(
                            "Replacing a saved response must not invalidate an open viewer",
                            expected,
                            LargeResponseFixture.hash(input));
                }
                store.saveRepeaterResponse(owner, tab, null);
            } finally {
                store.close();
            }
            session.clearHistory().get(30, TimeUnit.SECONDS);
            try (InputStream input = saved.response().content().open()) {
                assertArrayEquals(
                        "History cleanup must not invalidate an open capture",
                        expected,
                        LargeResponseFixture.hash(input));
            }
        }
    }

    @Test
    public void largeDownloadSavesCompleteBytesWithoutTheOldSizeLimit() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        DownloadController downloads = DownloadController.get(context);
        long size = 12L * 1024 * 1024 + 19;
        try (var origin = new LargeResponseFixture(size, false, false)) {
            String id =
                    downloads.start(
                            new DownloadController.Info(
                                    origin.url(),
                                    "Gingersnap fixture",
                                    "attachment; filename=large.bin",
                                    "application/octet-stream",
                                    size,
                                    ""));
            try {
                long end = System.currentTimeMillis() + 30000;
                DownloadStore.Item item;
                do {
                    item = downloads.store.get(id);
                    if (item != null && !item.active()) break;
                    Thread.sleep(50);
                } while (System.currentTimeMillis() < end);
                assertNotNull(item);
                assertEquals(item.error(), "Completed", item.state());
                assertEquals(size, downloads.file(id).length());
                try (InputStream input = new FileInputStream(downloads.file(id))) {
                    assertArrayEquals(
                            LargeResponseFixture.expected(size), LargeResponseFixture.hash(input));
                }
            } finally {
                downloads.delete(id);
            }
        }
    }
}

package io.frankheat.gingersnap;

import android.content.Context;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class DownloadRetryProjectTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();
    private Session session;
    private DownloadController controller;
    private ActivityScenario<MainActivity> scenario;
    private ServerSocket origin;
    private ExecutorService server;
    private String source, active, marker;

    private Context context() {
        return InstrumentationRegistry.getInstrumentation().getTargetContext();
    }

    @Before
    public void setup() throws Exception {
        session = Session.get(context());
        active = session.projectId();
        source = session.createProject("Retry source fixture").get(10, TimeUnit.SECONDS).id();
        controller = DownloadController.get(context());
        origin = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
        marker = "http://127.0.0.1:" + origin.getLocalPort() + "/retry-" + UUID.randomUUID();
        server = Executors.newSingleThreadExecutor();
        server.submit(
                () -> {
                    while (!origin.isClosed())
                        try (Socket socket = origin.accept()) {
                            socket.setSoTimeout(5000);
                            var reader =
                                    new BufferedReader(
                                            new InputStreamReader(
                                                    socket.getInputStream(),
                                                    StandardCharsets.US_ASCII));
                            String line;
                            while ((line = reader.readLine()) != null && !line.isEmpty()) {}
                            socket.getOutputStream()
                                    .write(
                                            "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: 5\r\nConnection: close\r\n\r\nowned"
                                                    .getBytes(StandardCharsets.US_ASCII));
                        } catch (IOException ignored) {
                        }
                });
        scenario = ActivityScenario.launch(MainActivity.class);
    }

    @After
    public void cleanup() throws Exception {
        if (scenario != null) scenario.close();
        if (origin != null) origin.close();
        if (server != null) server.shutdownNow();
        if (controller != null)
            for (var item : controller.store.list())
                if (item.url().equals(marker)) controller.delete(item.id());
        if (source != null) session.deleteProject(source).get(10, TimeUnit.SECONDS);
    }

    private String failed(String owner) {
        String id = UUID.randomUUID().toString();
        controller.store.create(
                new DownloadStore.Item(
                        id,
                        marker,
                        "fixture.bin",
                        "application/octet-stream",
                        "Failed",
                        0,
                        -1,
                        System.currentTimeMillis(),
                        "Fixture failure",
                        owner,
                        ""));
        return id;
    }

    private DownloadStore.Item retryAndWait(String id) throws Exception {
        scenario.onActivity(a -> controller.retry(id));
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < until) {
            var items =
                    controller.store.list().stream()
                            .filter(item -> item.url().equals(marker) && !item.id().equals(id))
                            .toList();
            if (!items.isEmpty() && !items.get(0).active() && controller.activeCount() == 0)
                return items.get(0);
            Thread.sleep(30);
        }
        throw new AssertionError("Retry did not complete");
    }

    @Test
    public void retryKeepsTheSourceProjectWhileAnotherProjectStaysOpen() throws Exception {
        String original = failed(source);
        var replacement = retryAndWait(original);
        assertEquals("Completed", replacement.state());
        assertEquals(source, replacement.project());
        assertEquals(active, session.projectId());
        assertNull(controller.store.get(original));
        session.flush().get(10, TimeUnit.SECONDS);
        assertEquals(
                200,
                session.exchange(source, replacement.exchange())
                        .get(10, TimeUnit.SECONDS)
                        .response()
                        .status());
    }

    @Test
    public void retryWithinTheSameProjectStillCompletes() throws Exception {
        String original = failed(active);
        var replacement = retryAndWait(original);
        assertEquals("Completed", replacement.state());
        assertEquals(active, replacement.project());
    }

    @Test
    public void retryFromTheProjectHomeKeepsTheOriginalOwner() throws Exception {
        String original = failed(source);
        session.closeProject().get(10, TimeUnit.SECONDS);
        var replacement = retryAndWait(original);
        assertEquals("Completed", replacement.state());
        assertEquals(source, replacement.project());
        assertEquals("", session.projectId());
    }

    @Test
    public void deletedProjectCannotSilentlyFallBackToTheCurrentProject() throws Exception {
        String original = failed(source);
        session.deleteProject(source).get(10, TimeUnit.SECONDS);
        var error = new AtomicReference<Exception>();
        scenario.onActivity(
                a -> {
                    try {
                        controller.retry(original);
                    } catch (Exception expected) {
                        error.set(expected);
                    }
                });
        assertNotNull(error.get());
        assertEquals(
                context().getString(R.string.download_project_missing), error.get().getMessage());
        assertNotNull(controller.store.get(original));
        assertEquals(
                1,
                controller.store.list().stream().filter(item -> item.url().equals(marker)).count());
        assertEquals(active, session.projectId());
    }
}

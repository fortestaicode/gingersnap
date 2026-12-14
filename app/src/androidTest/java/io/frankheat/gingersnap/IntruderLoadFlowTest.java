package io.frankheat.gingersnap;

import android.os.*;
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
import java.util.concurrent.atomic.*;
import java.util.function.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.IntruderSpec.*;
import static org.junit.Assert.*;

/** Real run workers, SQLite and native UI against a loopback origin with controlled failures. */
@RunWith(AndroidJUnit4.class)
public class IntruderLoadFlowTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private Session session;
    private String owner;
    private HistoryStore history;
    private IntruderStore store;
    private NetworkTimeouts timeouts;

    @Before
    public void open() {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        session = Session.get(context);
        owner = session.projectId();
        history = new HistoryStore(context);
        store = new IntruderStore(history);
        timeouts = NetworkTimeouts.tools;
    }

    @After
    public void close() throws Exception {
        NetworkTimeouts.tools = timeouts;
        session.intruder.stopProject(owner);
        session.flush().get(15, TimeUnit.SECONDS);
        history.close();
    }

    private void await(BooleanSupplier ready) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(90);
        while (!ready.getAsBoolean() && System.nanoTime() < end) Thread.sleep(25);
        assertTrue("Intruder did not settle: " + session.error, ready.getAsBoolean());
    }

    private IntruderStore.Run latest(String tab) throws Exception {
        return session.intruder.runs(owner, tab).get(10, TimeUnit.SECONDS).get(0);
    }

    private IntruderSpec spec(Origin origin, int count, int workers) {
        var spec =
                IntruderSpec.from(
                        new Request(
                                "GET",
                                URI.create(origin.url() + "/item/seed"),
                                List.of(),
                                new byte[0]));
        return spec.draft(spec.url(), spec.template().replace("/item/seed ", "/item/§seed§ "))
                .payload(
                        0,
                        new Payload(
                                Kind.NUMBERS,
                                "",
                                "",
                                "0",
                                Integer.toString(count - 1),
                                "1",
                                1,
                                0,
                                List.of()))
                .extractors(List.of(new Extractor("Token", "token=(\\d+)", 1, true, false, null)))
                .settings(workers, 0, false);
    }

    private long count(String project) {
        try (var rows =
                history.getReadableDatabase()
                        .rawQuery(
                                "SELECT COUNT(*) FROM history WHERE project_id=? AND source='Intruder'",
                                new String[] {project})) {
            rows.moveToFirst();
            return rows.getLong(0);
        }
    }

    private void report(String value) {
        var status = new Bundle();
        status.putString("stream", value + "\n");
        InstrumentationRegistry.getInstrumentation().sendStatus(2, status);
    }

    private static long heap() {
        var runtime = Runtime.getRuntime();
        return runtime.totalMemory() - runtime.freeMemory();
    }

    private static final class Origin implements AutoCloseable {
        final ServerSocket server = new ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"));
        final ExecutorService workers = Executors.newCachedThreadPool();
        final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
        final ConcurrentMap<Integer, Integer> seen = new ConcurrentHashMap<>();
        final AtomicInteger unexpected = new AtomicInteger();
        volatile boolean faults;
        volatile int streamFrom = Integer.MAX_VALUE, stall = -1;

        Origin(boolean faults) throws IOException {
            this.faults = faults;
            workers.submit(
                    () -> {
                        while (!server.isClosed())
                            try {
                                Socket socket = server.accept();
                                sockets.add(socket);
                                workers.submit(() -> serve(socket));
                            } catch (IOException closed) {
                                break;
                            }
                    });
        }

        String url() {
            return "http://127.0.0.1:" + server.getLocalPort();
        }

        static int status(int id) {
            return id % 11 == 0 ? 429 : id % 13 == 0 ? 301 : 200;
        }

        private void serve(Socket socket) {
            try (socket) {
                socket.setSoTimeout(15000);
                InputStream input = new BufferedInputStream(socket.getInputStream());
                OutputStream output = socket.getOutputStream();
                while (!socket.isClosed()) {
                    var head = readHead(input);
                    readBody(input, head.headers(), false);
                    String target = head.line().split(" ")[1];
                    if (!target.startsWith("/item/")) {
                        unexpected.incrementAndGet();
                        break;
                    }
                    int id = Integer.parseInt(target.substring("/item/".length()));
                    seen.merge(id, 1, Integer::sum);
                    if (faults && id % 97 == 0) {
                        socket.setSoLinger(true, 0);
                        break;
                    }
                    if (id == stall) {
                        Thread.sleep(8000);
                        break;
                    }
                    if (id >= streamFrom) {
                        output.write(
                                "HTTP/1.1 200 OK\r\nContent-Length: 100000000\r\n\r\n"
                                        .getBytes(StandardCharsets.US_ASCII));
                        while (!Thread.currentThread().isInterrupted()) {
                            output.write(new byte[1024]);
                            output.flush();
                            Thread.sleep(20);
                        }
                        break;
                    }
                    byte[] body = ("token=" + id + ";done").getBytes(StandardCharsets.UTF_8);
                    int status = faults ? status(id) : 200;
                    output.write(
                            ("HTTP/1.1 "
                                            + status
                                            + " Fixture\r\nContent-Type: text/plain\r\nContent-Length: "
                                            + body.length
                                            + "\r\nConnection: keep-alive\r\n"
                                            + (status == 301
                                                    ? "Location: /unexpected-follow\r\n"
                                                    : "")
                                            + "\r\n")
                                    .getBytes(StandardCharsets.US_ASCII));
                    output.write(body);
                    output.flush();
                }
            } catch (Exception ignored) {
            } finally {
                sockets.remove(socket);
            }
        }

        public void close() throws IOException {
            server.close();
            for (Socket socket : sockets) socket.close();
            workers.shutdownNow();
        }
    }

    @Test
    public void threeThousandPayloadsKeepResultsHistoryAndTheUiConsistent() throws Exception {
        final int total = 3000;
        try (var origin = new Origin(true)) {
            var input = spec(origin, total, 8);
            var tab = session.intruder.create(owner, input).get(10, TimeUnit.SECONDS);
            List<Long> delays = Collections.synchronizedList(new ArrayList<>());
            var handler = new Handler(Looper.getMainLooper());
            var monitor = Executors.newSingleThreadScheduledExecutor();
            try (var activity = ActivityScenario.launch(MainActivity.class)) {
                activity.onActivity(
                        a -> {
                            ((com.google.android.material.bottomnavigation.BottomNavigationView)
                                            a.findViewById(R.id.navigation))
                                    .setSelectedItemId(R.id.nav_tools);
                            var tabs =
                                    (com.google.android.material.tabs.TabLayout)
                                            a.findViewById(R.id.tool_tabs);
                            for (int i = 0; i < tabs.getTabCount(); i++)
                                if (tabs.getTabAt(i).getTag() == ToolLayout.Tool.INTRUDER)
                                    tabs.getTabAt(i).select();
                        });
                await(
                        () -> {
                            var ready = new AtomicBoolean();
                            activity.onActivity(
                                    a ->
                                            ready.set(
                                                    a.findViewById(R.id.intruder_run).isShown()
                                                            && a.findViewById(R.id.intruder_run)
                                                                    .isEnabled()
                                                            && ((android.widget.EditText)
                                                                            a.findViewById(
                                                                                    R.id
                                                                                            .intruder_raw))
                                                                    .getText()
                                                                    .toString()
                                                                    .contains("/item/§seed§")));
                            return ready.get();
                        });
                Runtime.getRuntime().gc();
                Thread.sleep(100);
                long beforeHeap = heap(), started = System.nanoTime();
                monitor.scheduleAtFixedRate(
                        () -> {
                            long posted = SystemClock.uptimeMillis();
                            handler.post(() -> delays.add(SystemClock.uptimeMillis() - posted));
                        },
                        0,
                        25,
                        TimeUnit.MILLISECONDS);
                activity.onActivity(a -> a.findViewById(R.id.intruder_run).performClick());
                await(
                        () -> {
                            try {
                                return latest(tab.id()).state().equals("Completed");
                            } catch (Exception missing) {
                                return false;
                            }
                        });
                var run = latest(tab.id());
                long duration = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
                assertEquals(total, run.completed());
                assertEquals((total - 1) / 97 + 1, run.errors());
                assertEquals(total, origin.seen.size());
                assertTrue(origin.seen.values().stream().allMatch(n -> n == 1));
                assertEquals(
                        "Redirects must remain individual results", 0, origin.unexpected.get());
                long pageStart = System.nanoTime();
                var page =
                        session.intruder
                                .page(owner, run.id(), IntruderStore.Sort.ID, true, "", 100, null)
                                .get(10, TimeUnit.SECONDS);
                long pageMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - pageStart);
                assertEquals(100, page.rows().size());
                assertTrue(page.more());
                assertEquals(total, page.total());
                try (var rows =
                        history.getReadableDatabase()
                                .rawQuery(
                                        "SELECT r.ordinal,r.payloads,r.extracts,r.path,r.status,r.state,h.project_id,h.id AS history_id FROM intruder_results r LEFT JOIN history h ON h.id=r.id WHERE r.run_id=? ORDER BY r.ordinal",
                                        new String[] {run.id()})) {
                    int expected = 0;
                    while (rows.moveToNext()) {
                        assertEquals(expected + 1, rows.getLong(0));
                        assertEquals(
                                IntruderCodec.strings(List.of(Integer.toString(expected))),
                                rows.getString(1));
                        assertEquals("/item/" + expected, rows.getString(3));
                        assertEquals(owner, rows.getString(6));
                        assertFalse(rows.isNull(7));
                        if (expected % 97 == 0) {
                            assertTrue(rows.isNull(4));
                            assertEquals("Error", rows.getString(5));
                            assertEquals("[\"\"]", rows.getString(2));
                        } else {
                            assertEquals(Origin.status(expected), rows.getInt(4));
                            assertEquals("Completed", rows.getString(5));
                            assertEquals(
                                    IntruderCodec.strings(List.of(Integer.toString(expected))),
                                    rows.getString(2));
                        }
                        expected++;
                    }
                    assertEquals(total, expected);
                }
                assertEquals(total, count(owner));
                var search =
                        session.intruder
                                .page(
                                        owner,
                                        run.id(),
                                        IntruderStore.Sort.ID,
                                        true,
                                        "1499",
                                        100,
                                        null)
                                .get(10, TimeUnit.SECONDS);
                assertEquals(1, search.total());
                assertEquals(1500, search.rows().get(0).ordinal());
                var saved = session.intruder.exchange(owner, run.id(), 2).get(10, TimeUnit.SECONDS);
                assertEquals(
                        "token=1;done",
                        new String(saved.response().body(), StandardCharsets.UTF_8));
                assertEquals(
                        saved.id(),
                        session.exchange(owner, saved.id()).get(10, TimeUnit.SECONDS).id());
                activity.onActivity(
                        a -> {
                            var results =
                                    (androidx.recyclerview.widget.RecyclerView)
                                            a.findViewById(R.id.intruder_results);
                            assertTrue(
                                    "Only the initial result window should be bound; actual="
                                            + results.getAdapter().getItemCount(),
                                    results.getAdapter().getItemCount() <= 100);
                            assertTrue(results.getChildCount() < 40);
                        });
                activity.onActivity(
                        a ->
                                ((androidx.recyclerview.widget.RecyclerView)
                                                a.findViewById(R.id.intruder_results))
                                        .scrollToPosition(85));
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                activity.onActivity(
                        a ->
                                ((androidx.recyclerview.widget.RecyclerView)
                                                a.findViewById(R.id.intruder_results))
                                        .scrollBy(0, 1000));
                await(
                        () -> {
                            var loaded = new AtomicBoolean();
                            activity.onActivity(
                                    a ->
                                            loaded.set(
                                                    ((androidx.recyclerview.widget.RecyclerView)
                                                                            a.findViewById(
                                                                                    R.id
                                                                                            .intruder_results))
                                                                    .getAdapter()
                                                                    .getItemCount()
                                                            == 200));
                            return loaded.get();
                        });
                monitor.shutdownNow();
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                Runtime.getRuntime().gc();
                Thread.sleep(150);
                long delta = heap() - beforeHeap;
                List<Long> ordered;
                synchronized (delays) {
                    ordered = new ArrayList<>(delays);
                }
                Collections.sort(ordered);
                assertFalse(ordered.isEmpty());
                long p95 = ordered.get((ordered.size() - 1) * 95 / 100),
                        max = ordered.get(ordered.size() - 1);
                report(
                        "Intruder 3000: "
                                + duration
                                + " ms; first 100 rows "
                                + pageMs
                                + " ms; main queue p95="
                                + p95
                                + " ms, max="
                                + max
                                + " ms; retained Java heap delta="
                                + delta);
                assertTrue("UI queue stalled under load", p95 < 500);
                assertTrue("Run retained unbounded message data", delta < 32L * 1024 * 1024);
            } finally {
                monitor.shutdownNow();
                handler.removeCallbacksAndMessages(null);
            }
        }
    }

    @Test
    public void stopAndProjectSwitchCloseInflightChannelsAndKeepResultsWithTheirOwner()
            throws Exception {
        String other =
                session.createProject("Intruder switch audit " + UUID.randomUUID())
                        .get(10, TimeUnit.SECONDS)
                        .id();
        try (var origin = new Origin(false)) {
            origin.streamFrom = 4;
            var input = spec(origin, 5000, 1);
            var tab = session.intruder.create(owner, input).get();
            var run = session.intruder.start(owner, tab.id(), input).get();
            await(() -> origin.seen.containsKey(4));
            long stopped = System.nanoTime();
            session.intruder.stop(run.id());
            await(() -> origin.sockets.isEmpty());
            long releaseMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - stopped);
            await(
                    () -> {
                        try {
                            return latest(tab.id()).state().equals("Stopped");
                        } catch (Exception e) {
                            return false;
                        }
                    });
            assertEquals(4, latest(tab.id()).completed());
            assertEquals(4, count(owner));
            int sent = origin.seen.size();
            Thread.sleep(150);
            assertEquals(sent, origin.seen.size());
            report("Intruder stop: channels released in " + releaseMs + " ms");
            origin.seen.clear();
            var running =
                    session.intruder.start(owner, tab.id(), input.settings(4, 0, false)).get();
            await(() -> origin.seen.containsKey(4));
            session.openProject(other).get(10, TimeUnit.SECONDS);
            await(() -> origin.sockets.isEmpty());
            assertFalse(session.intruder.active(running.id()));
            session.flush().get(10, TimeUnit.SECONDS);
            assertEquals(0, count(other));
            assertEquals("Stopped", store.run(owner, running.id()).state());
            assertEquals(
                    store.run(owner, running.id()).completed(),
                    store.page(owner, running.id(), IntruderStore.Sort.ID, true, "", 100, null)
                            .total());
            session.openProject(owner).get(10, TimeUnit.SECONDS);
            assertEquals(
                    input.template(), session.intruder.draft(owner, tab.id()).get().template());
        } finally {
            if (!session.projectId().equals(owner))
                session.openProject(owner).get(10, TimeUnit.SECONDS);
            session.deleteProject(other).get(10, TimeUnit.SECONDS);
        }
    }

    @Test
    public void anUpstreamTimeoutBecomesOneResultWithoutStoppingOrRepeatingTheRun()
            throws Exception {
        NetworkTimeouts.tools = new NetworkTimeouts(5, 5);
        try (var origin = new Origin(false)) {
            origin.stall = 3;
            var input = spec(origin, 12, 4);
            var tab = session.intruder.create(owner, input).get();
            var run = session.intruder.start(owner, tab.id(), input).get();
            await(
                    () -> {
                        try {
                            return latest(tab.id()).state().equals("Completed");
                        } catch (Exception e) {
                            return false;
                        }
                    });
            assertEquals(12, latest(tab.id()).completed());
            assertEquals(1, latest(tab.id()).errors());
            assertEquals(12, origin.seen.size());
            assertTrue(origin.seen.values().stream().allMatch(n -> n == 1));
            assertEquals(12, count(owner));
            var timeout = session.intruder.exchange(owner, run.id(), 4).get();
            assertEquals("Error", timeout.state());
            assertNull(timeout.response());
            assertTrue(timeout.error().toLowerCase(Locale.ROOT).contains("timeout"));
        }
    }
}

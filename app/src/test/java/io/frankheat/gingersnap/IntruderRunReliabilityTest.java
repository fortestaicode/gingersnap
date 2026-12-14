package io.frankheat.gingersnap;

import org.junit.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.IntruderSpec.*;
import static org.junit.Assert.*;

public class IntruderRunReliabilityTest {
    private static IntruderSpec spec(String url, int workers) {
        return new IntruderSpec(
                url,
                "GET /§x§ HTTP/1.1\nHost: localhost\n\n",
                null,
                Strategy.ALL,
                List.of(Payload.defaults().withFile("words")),
                List.of(),
                workers,
                0,
                true);
    }

    private static IntruderPlan plan(IntruderSpec spec, AtomicInteger closed) throws Exception {
        return new IntruderPlan(
                spec,
                id ->
                        new IntruderPlan.Values() {
                            public long size() {
                                return 1;
                            }

                            public String get(long at) {
                                return "one";
                            }

                            public void close() {
                                closed.incrementAndGet();
                            }
                        });
    }

    private static IntruderRun.Sink sink(CompletableFuture<Void> done) {
        return new IntruderRun.Sink() {
            public void state(String state) {
                if (state.equals("Completed")) done.complete(null);
            }

            public void failed(String error) {
                done.completeExceptionally(new IOException(error));
            }

            public void result(
                    long ordinal,
                    ProxyEngine.Exchange exchange,
                    List<String> payloads,
                    List<String> extracts) {}
        };
    }

    private static void await(java.util.function.BooleanSupplier ready) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        while (!ready.getAsBoolean() && System.nanoTime() < end) Thread.sleep(10);
        assertTrue(ready.getAsBoolean());
    }

    @Test
    public void stoppingBeforeWorkerSubmissionNeverStartsWorkOrRejectsTheStartCall()
            throws Exception {
        AtomicInteger closed = new AtomicInteger();
        var run =
                new IntruderRun(
                        plan(spec("http://127.0.0.1:1/", 8), closed),
                        new Semaphore(8),
                        sink(new CompletableFuture<>()));
        run.stop();
        run.start();
        assertEquals("Stopped", run.state());
        assertEquals(1, closed.get());
    }

    @Test
    public void stoppingWaitingWorkersClosesTheWordlistExactlyOnce() throws Exception {
        AtomicInteger closed = new AtomicInteger();
        var run =
                new IntruderRun(
                        plan(spec("http://127.0.0.1:1/", 8), closed),
                        new Semaphore(0),
                        sink(new CompletableFuture<>()));
        run.start();
        Thread.sleep(80);
        run.stop();
        await(() -> closed.get() > 0);
        Thread.sleep(100);
        assertEquals("Wordlists must have one cleanup owner", 1, closed.get());
    }

    @Test
    public void aCompletedRunCannotBeTurnedIntoStoppedByLateCancellation() throws Exception {
        AtomicInteger closed = new AtomicInteger();
        CompletableFuture<Void> done = new CompletableFuture<>();
        ExecutorService server = Executors.newSingleThreadExecutor();
        try (ServerSocket origin = new ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))) {
            var serving =
                    server.submit(
                            () -> {
                                try (Socket socket = origin.accept()) {
                                    readHead(socket.getInputStream());
                                    writeResponse(
                                            socket.getOutputStream(),
                                            new Response(200, "OK", List.of(), new byte[] {42}),
                                            false);
                                }
                                return null;
                            });
            var run =
                    new IntruderRun(
                            plan(
                                    spec("http://127.0.0.1:" + origin.getLocalPort() + "/", 1),
                                    closed),
                            new Semaphore(8),
                            sink(done));
            try {
                run.start();
                done.get(5, TimeUnit.SECONDS);
                run.stop();
                assertEquals("Completed", run.state());
                await(() -> closed.get() > 0);
                assertEquals(1, closed.get());
                serving.get(2, TimeUnit.SECONDS);
            } finally {
                run.stop();
            }
        } finally {
            server.shutdownNow();
        }
    }

    @Test
    public void oversizedMultiPositionPayloadIsRejectedBeforeAllocatingTheExpandedRequest()
            throws Exception {
        Object bean =
                Class.forName("java.lang.management.ManagementFactory")
                        .getMethod("getThreadMXBean")
                        .invoke(null);
        Class<?> metrics = Class.forName("com.sun.management.ThreadMXBean");
        Assume.assumeTrue(metrics.isInstance(bean));
        Assume.assumeTrue(
                (Boolean) metrics.getMethod("isThreadAllocatedMemorySupported").invoke(bean));
        metrics.getMethod("setThreadAllocatedMemoryEnabled", boolean.class).invoke(bean, true);
        var allocatedBytes = metrics.getMethod("getThreadAllocatedBytes", long.class);
        String payload = "a".repeat(RequestDraft.EDIT_LIMIT), positions = "§x§".repeat(16);
        var input =
                new IntruderSpec(
                        "http://example.test/",
                        "POST / HTTP/1.1\nHost: example.test\n\n" + positions,
                        null,
                        Strategy.ALL,
                        List.of(
                                new Payload(
                                        Kind.LIST, payload, "", "1", "1", "1", 1, 1, List.of())),
                        List.of(),
                        8,
                        0,
                        true);
        try (var plan = new IntruderPlan(input, id -> null)) {
            long before = (Long) allocatedBytes.invoke(bean, Thread.currentThread().getId());
            assertThrows(IllegalArgumentException.class, () -> plan.candidate(0));
            long allocated =
                    (Long) allocatedBytes.invoke(bean, Thread.currentThread().getId()) - before;
            System.out.println(
                    "Rejected multiposition payload allocation: " + allocated + " bytes");
            assertTrue(
                    "Rejected request allocated " + allocated + " bytes before enforcing its limit",
                    allocated < 2L * 1024 * 1024);
        }
    }

    @Test
    public void largeFileWordlistsKeepMatrixCombinationsLazy() throws Exception {
        File file = File.createTempFile("intruder-large-words-", ".txt");
        try {
            try (var writer = java.nio.file.Files.newBufferedWriter(file.toPath())) {
                for (int i = 0; i < 200000; i++) {
                    writer.write("item" + i);
                    writer.newLine();
                }
            }
            var payload = Payload.defaults().withFile("large");
            var input =
                    new IntruderSpec(
                            "http://example.test/",
                            "GET /§a§/§b§ HTTP/1.1\nHost: example.test\n\n",
                            null,
                            Strategy.MATRIX,
                            List.of(payload, payload),
                            List.of(),
                            8,
                            0,
                            false);
            AtomicInteger reads = new AtomicInteger();
            try (var plan =
                    new IntruderPlan(
                            input,
                            id -> {
                                var words = new IntruderWordlist(file);
                                return new IntruderPlan.Values() {
                                    public long size() {
                                        return words.size();
                                    }

                                    public String get(long at) throws IOException {
                                        reads.incrementAndGet();
                                        return words.get(at);
                                    }

                                    public void close() throws IOException {
                                        words.close();
                                    }
                                };
                            })) {
                assertEquals(40000000000L, plan.total);
                assertTrue(plan.candidate(0).raw().contains("/item0/item0"));
                assertTrue(plan.candidate(plan.total - 1).raw().contains("/item199999/item199999"));
                assertEquals("Only requested payload lines should be read", 4, reads.get());
            }
        } finally {
            file.delete();
        }
    }
}

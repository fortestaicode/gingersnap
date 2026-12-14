package io.frankheat.gingersnap;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;

public class NetworkTimeoutBehaviorTest {
    private NetworkTimeouts proxy, tools;

    @Before
    public void save() {
        proxy = NetworkTimeouts.proxy;
        tools = NetworkTimeouts.tools;
    }

    @After
    public void restore() {
        NetworkTimeouts.proxy = proxy;
        NetworkTimeouts.tools = tools;
    }

    private Request request(int port) {
        return new Request(
                "GET", URI.create("http://127.0.0.1:" + port + "/"), List.of(), new byte[0]);
    }

    @Test(timeout = 18000)
    public void backpressuredHttp2StreamDoesNotTimeoutOrBlockSiblingStreams() throws Exception {
        NetworkTimeouts.proxy = new NetworkTimeouts(5, 5);
        byte[] bytes = new byte[512 * 1024];
        new Random(81).nextBytes(bytes);
        CountDownLatch paused = new CountDownLatch(1);
        CompletableFuture<Void> delivered = new CompletableFuture<>();
        java.util.concurrent.atomic.AtomicInteger received =
                new java.util.concurrent.atomic.AtomicInteger();
        ExecutorService client = Executors.newSingleThreadExecutor();
        try (Http2Fixture origin =
                        new Http2Fixture(
                                null,
                                (context, request) ->
                                        Http2Fixture.reply(
                                                context,
                                                request.uri().equals("/slow")
                                                        ? bytes
                                                        : new byte[] {42}));
                HttpTransport transport = new HttpTransport()) {
            HttpTransport.ResponseStream sink =
                    new HttpTransport.ResponseStream() {
                        public boolean started() {
                            return true;
                        }

                        public CompletableFuture<Void> start(Response head) {
                            return CompletableFuture.completedFuture(null);
                        }

                        public CompletableFuture<Void> content(
                                byte[] value, List<Header> trailers, boolean last) {
                            if (received.addAndGet(value.length) >= 64 * 1024) paused.countDown();
                            return delivered;
                        }
                    };
            Request slow =
                    new Request(
                            "GET",
                            URI.create("http://127.0.0.1:" + origin.port() + "/slow"),
                            List.of(),
                            new byte[0],
                            Protocol.HTTP_2);
            Future<Response> result =
                    client.submit(() -> transport.executeStreaming(slow, true, sink));
            assertTrue(paused.await(4, TimeUnit.SECONDS));
            assertArrayEquals(
                    new byte[] {42},
                    transport
                            .execute(
                                    new Request(
                                            "GET",
                                            URI.create(
                                                    "http://127.0.0.1:" + origin.port() + "/fast"),
                                            List.of(),
                                            new byte[0],
                                            Protocol.HTTP_2))
                            .body());
            Thread.sleep(6200);
            if (result.isDone()) result.get();
            assertFalse(result.isDone());
            assertEquals(1, origin.connections.get());
            delivered.complete(null);
            assertArrayEquals(bytes, result.get(5, TimeUnit.SECONDS).body());
        } finally {
            delivered.complete(null);
            client.shutdownNow();
        }
    }

    @Test(timeout = 20000)
    public void downstreamBackpressureDoesNotConsumeTheUpstreamReadBudget() throws Exception {
        backpressure(true);
    }

    @Test(timeout = 22000)
    public void upstreamStallAfterBackpressureStillTimesOutAndKeepsPartialBytes() throws Exception {
        backpressure(false);
    }

    private void backpressure(boolean completes) throws Exception {
        NetworkTimeouts.proxy = new NetworkTimeouts(5, 5);
        byte[] body = new byte[128 * 1024];
        new Random(92).nextBytes(body);
        CountDownLatch paused = new CountDownLatch(1), resume = new CountDownLatch(1);
        CompletableFuture<Void> delivered = new CompletableFuture<>();
        java.util.concurrent.atomic.AtomicInteger received =
                new java.util.concurrent.atomic.AtomicInteger();
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try (ServerSocket server = new ServerSocket(0, 2, InetAddress.getLoopbackAddress());
                HttpTransport transport = new HttpTransport()) {
            Future<?> origin =
                    workers.submit(
                            () -> {
                                try (Socket socket = server.accept()) {
                                    readHead(socket.getInputStream());
                                    var out = socket.getOutputStream();
                                    out.write(
                                            ("HTTP/1.1 200 OK\r\nContent-Length: "
                                                            + body.length
                                                            + "\r\nConnection: close\r\n\r\n")
                                                    .getBytes());
                                    out.write(body, 0, 64 * 1024);
                                    out.flush();
                                    if (!resume.await(12, TimeUnit.SECONDS))
                                        throw new IOException("Test did not release origin");
                                    if (completes) {
                                        Thread.sleep(2000);
                                        out.write(body, 64 * 1024, 64 * 1024);
                                        out.flush();
                                    } else socket.getInputStream().read();
                                } catch (Exception error) {
                                    throw new RuntimeException(error);
                                }
                            });
            HttpTransport.ResponseStream sink =
                    new HttpTransport.ResponseStream() {
                        public boolean started() {
                            return true;
                        }

                        public CompletableFuture<Void> start(Response head) {
                            return CompletableFuture.completedFuture(null);
                        }

                        public CompletableFuture<Void> content(
                                byte[] bytes, List<Header> trailers, boolean last) {
                            if (received.addAndGet(bytes.length) >= 64 * 1024) paused.countDown();
                            return delivered;
                        }
                    };
            Future<Response> result =
                    workers.submit(
                            () ->
                                    transport.executeStreaming(
                                            request(server.getLocalPort()), true, sink));
            assertTrue(paused.await(4, TimeUnit.SECONDS));
            Thread.sleep(6200);
            if (result.isDone()) result.get();
            assertFalse(
                    "Locally paused reads were mistaken for upstream inactivity", result.isDone());
            long resumed = System.nanoTime();
            delivered.complete(null);
            resume.countDown();
            if (completes) assertArrayEquals(body, result.get(6, TimeUnit.SECONDS).body());
            else
                try {
                    result.get(8, TimeUnit.SECONDS);
                    fail("Inactive upstream was not timed out after resuming reads");
                } catch (ExecutionException expected) {
                    Response partial = HttpTransport.partialResponse(expected);
                    assertNotNull(partial);
                    assertEquals(200, partial.status());
                    assertArrayEquals(Arrays.copyOf(body, 64 * 1024), partial.body());
                    assertTrue(
                            "Paused time was charged to the resumed read budget",
                            TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - resumed) >= 4500);
                }
            origin.get(2, TimeUnit.SECONDS);
        } finally {
            delivered.complete(null);
            resume.countDown();
            workers.shutdownNow();
        }
    }

    @Test(timeout = 15000)
    public void readTimeoutIsInactivityNotTotalDuration() throws Exception {
        NetworkTimeouts.tools = new NetworkTimeouts(5, 5);
        try (ServerSocket server = new ServerSocket(0, 2, InetAddress.getLoopbackAddress());
                HttpTransport transport = new HttpTransport()) {
            ExecutorService io = Executors.newSingleThreadExecutor();
            try {
                Future<?> serving =
                        io.submit(
                                () -> {
                                    try (Socket socket = server.accept()) {
                                        readHead(socket.getInputStream());
                                        var out = socket.getOutputStream();
                                        out.write(
                                                "HTTP/1.1 200 OK\r\nContent-Length: 8\r\nConnection: close\r\n\r\n"
                                                        .getBytes());
                                        out.flush();
                                        for (int n = 0; n < 8; n++) {
                                            out.write('a');
                                            out.flush();
                                            Thread.sleep(850);
                                        }
                                    } catch (Exception e) {
                                        throw new RuntimeException(e);
                                    }
                                });
                assertEquals(
                        8, transport.execute(request(server.getLocalPort())).content().length());
                serving.get(2, TimeUnit.SECONDS);
            } finally {
                io.shutdownNow();
            }
        }
    }

    @Test(timeout = 15000)
    public void toolsReadTimeoutExpiresAndDoesNotChangeProxyProfile() throws Exception {
        NetworkTimeouts.tools = new NetworkTimeouts(5, 5);
        NetworkTimeouts.proxy = new NetworkTimeouts(20, 30);
        try (ServerSocket server = new ServerSocket(0, 2, InetAddress.getLoopbackAddress());
                HttpTransport transport = new HttpTransport()) {
            ExecutorService io = Executors.newSingleThreadExecutor();
            try {
                Future<?> serving =
                        io.submit(
                                () -> {
                                    try (Socket socket = server.accept()) {
                                        readHead(socket.getInputStream());
                                        Thread.sleep(10000);
                                    } catch (Exception ignored) {
                                    }
                                });
                long start = System.nanoTime();
                try {
                    transport.execute(request(server.getLocalPort()));
                    fail("Inactive upstream was not timed out");
                } catch (IOException expected) {
                    assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) >= 4000);
                }
                assertEquals(30, NetworkTimeouts.current(false).read());
                serving.cancel(true);
            } finally {
                io.shutdownNow();
            }
        }
    }

    @Test(timeout = 12000)
    public void connectionBudgetIncludesDnsAndCancelsTheLookup() throws Exception {
        NetworkTimeouts.tools = new NetworkTimeouts(5, 30);
        CountDownLatch canceled = new CountDownLatch(1);
        try (HttpTransport transport =
                new HttpTransport(
                        javax.net.ssl.SSLContext.getDefault(),
                        host -> {
                            try {
                                Thread.sleep(20000);
                            } catch (InterruptedException e) {
                                canceled.countDown();
                                Thread.currentThread().interrupt();
                            }
                            throw new UnknownHostException(host);
                        })) {
            try {
                transport.execute(
                        new Request(
                                "GET",
                                URI.create("http://timeout.invalid/"),
                                List.of(),
                                new byte[0]));
                fail();
            } catch (IOException expected) {
            }
            assertTrue(canceled.await(2, TimeUnit.SECONDS));
        }
    }
}

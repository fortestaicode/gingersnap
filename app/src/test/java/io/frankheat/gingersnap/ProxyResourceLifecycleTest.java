package io.frankheat.gingersnap;

import org.junit.Test;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import static io.frankheat.gingersnap.HttpCodec.*;
import static org.junit.Assert.*;

/** Real sockets, no public network: abandoning a live page must release its event stream. */
public class ProxyResourceLifecycleTest {
    private static void await(BooleanSupplier ready) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        while (!ready.getAsBoolean() && System.nanoTime() < end) Thread.sleep(10);
        assertTrue("Resource was not released", ready.getAsBoolean());
    }

    private static final class Origin implements AutoCloseable {
        final ServerSocket listener = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        final ExecutorService workers = Executors.newCachedThreadPool();
        final Set<Socket> active = ConcurrentHashMap.newKeySet();
        final CountDownLatch accepted = new CountDownLatch(1), released = new CountDownLatch(1);
        final boolean events;
        final CountDownLatch headReady;
        final CountDownLatch finish = new CountDownLatch(1);

        Origin(boolean events) throws IOException {
            this(events, false);
        }

        Origin(boolean events, boolean delayHead) throws IOException {
            this.events = events;
            headReady = new CountDownLatch(delayHead ? 1 : 0);
            workers.submit(
                    () -> {
                        try {
                            Socket socket = listener.accept();
                            active.add(socket);
                            try (socket) {
                                readHead(socket.getInputStream());
                                accepted.countDown();
                                if (!headReady.await(8, TimeUnit.SECONDS)) return;
                                OutputStream out = socket.getOutputStream();
                                out.write(
                                        ("HTTP/1.1 200 OK\r\nContent-Type: "
                                                        + (events
                                                                ? "Text/Event-Stream; charset=utf-8"
                                                                : "application/octet-stream")
                                                        + "\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n")
                                                .getBytes(StandardCharsets.US_ASCII));
                                out.flush();
                                chunk(out, "data: first\n\n".getBytes(StandardCharsets.UTF_8));
                                if (events) {
                                    while (!Thread.currentThread().isInterrupted()) {
                                        chunk(
                                                out,
                                                "data: heartbeat\n\n"
                                                        .getBytes(StandardCharsets.UTF_8));
                                        Thread.sleep(20);
                                    }
                                } else {
                                    finish.await(8, TimeUnit.SECONDS);
                                    chunk(out, "last bytes".getBytes(StandardCharsets.UTF_8));
                                    out.write("0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                                    out.flush();
                                }
                            } finally {
                                active.remove(socket);
                                released.countDown();
                            }
                        } catch (Exception ignored) {
                        }
                    });
        }

        private void chunk(OutputStream out, byte[] data) throws IOException {
            out.write(
                    (Integer.toHexString(data.length) + "\r\n")
                            .getBytes(StandardCharsets.US_ASCII));
            out.write(data);
            out.write('\r');
            out.write('\n');
            out.flush();
        }

        public void close() throws IOException {
            headReady.countDown();
            finish.countDown();
            listener.close();
            for (Socket socket : active) socket.close();
            workers.shutdownNow();
        }
    }

    private ProxyEngine proxy(List<ProxyEngine.Exchange> events) throws Exception {
        var proxy =
                new ProxyEngine(
                        null,
                        new ProxyEngine.Listener() {
                            public void exchange(ProxyEngine.Exchange value) {
                                events.add(value);
                            }

                            public void changed() {}

                            public void error(String message) {}
                        });
        proxy.start(0);
        return proxy;
    }

    private Socket browser(ProxyEngine proxy, Origin origin) throws Exception {
        Socket browser = new Socket("127.0.0.1", proxy.port());
        browser.setSoTimeout(5000);
        browser.getOutputStream()
                .write(
                        ("GET http://127.0.0.1:"
                                        + origin.listener.getLocalPort()
                                        + "/stream HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
                                .getBytes(StandardCharsets.US_ASCII));
        browser.getOutputStream().flush();
        assertTrue(readHead(browser.getInputStream()).line().contains("200"));
        assertTrue(browser.getInputStream().read() >= 0);
        return browser;
    }

    @Test(timeout = 15000)
    public void closingBrowserStopsAnEndlessEventStreamAndRetainsItsCapturedPrefix()
            throws Exception {
        List<ProxyEngine.Exchange> events = new CopyOnWriteArrayList<>();
        var proxy = proxy(events);
        try (var origin = new Origin(true)) {
            try (Socket browser = browser(proxy, origin)) {
                assertTrue(origin.accepted.await(2, TimeUnit.SECONDS));
                Thread.sleep(100);
                browser.setSoLinger(true, 0);
            }
            assertTrue(
                    "Upstream kept sending events after the browser closed",
                    origin.released.await(3, TimeUnit.SECONDS));
            await(() -> events.stream().anyMatch(e -> e.response() != null));
            var captured =
                    events.stream()
                            .filter(e -> e.response() != null)
                            .reduce((a, b) -> b)
                            .orElseThrow();
            assertEquals("Client disconnected", captured.state());
            assertTrue(
                    new String(captured.response().body(), StandardCharsets.UTF_8)
                            .contains("data: first"));
        } finally {
            proxy.close();
        }
    }

    @Test(timeout = 15000)
    public void closingBrowserStillRetainsAnOrdinaryFiniteDownload() throws Exception {
        List<ProxyEngine.Exchange> events = new CopyOnWriteArrayList<>();
        var proxy = proxy(events);
        try (var origin = new Origin(false)) {
            try (Socket browser = browser(proxy, origin)) {
                browser.setSoLinger(true, 0);
            }
            Thread.sleep(100);
            assertEquals(
                    "A download capture must survive the browser handoff",
                    1,
                    origin.released.getCount());
            origin.finish.countDown();
            await(() -> events.stream().anyMatch(e -> e.response() != null));
            var captured =
                    events.stream()
                            .filter(e -> e.response() != null)
                            .reduce((a, b) -> b)
                            .orElseThrow();
            assertEquals(
                    "data: first\n\nlast bytes",
                    new String(captured.response().body(), StandardCharsets.UTF_8));
        } finally {
            proxy.close();
        }
    }

    @Test(timeout = 15000)
    public void browserClosingBeforeEventHeadersStillCancelsTheLateStream() throws Exception {
        List<ProxyEngine.Exchange> events = new CopyOnWriteArrayList<>();
        var proxy = proxy(events);
        try (var origin = new Origin(true, true)) {
            try (Socket browser = new Socket("127.0.0.1", proxy.port())) {
                browser.getOutputStream()
                        .write(
                                ("GET http://127.0.0.1:"
                                                + origin.listener.getLocalPort()
                                                + "/late HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
                                        .getBytes(StandardCharsets.US_ASCII));
                browser.getOutputStream().flush();
                assertTrue(origin.accepted.await(3, TimeUnit.SECONDS));
                browser.setSoLinger(true, 0);
            }
            Thread.sleep(100);
            origin.headReady.countDown();
            assertTrue(
                    "An already closed browser retained the late stream",
                    origin.released.await(3, TimeUnit.SECONDS));
            await(() -> events.stream().anyMatch(e -> e.response() != null));
            assertTrue(
                    events.stream()
                            .anyMatch(
                                    e ->
                                            e.state().equals("Client disconnected")
                                                    && e.response() != null));
        } finally {
            proxy.close();
        }
    }

    @Test(timeout = 30000)
    public void repeatedAbandonedStreamsDoNotExhaustProxyCapacity() throws Exception {
        List<ProxyEngine.Exchange> events = new CopyOnWriteArrayList<>();
        var proxy = proxy(events);
        try {
            for (int i = 0; i < 24; i++)
                try (var origin = new Origin(true)) {
                    try (Socket browser = browser(proxy, origin)) {
                        browser.setSoLinger(true, 0);
                    }
                    assertTrue(
                            "Abandoned stream " + i + " still occupied capacity",
                            origin.released.await(2, TimeUnit.SECONDS));
                }
        } finally {
            proxy.close();
        }
    }

    @Test(timeout = 30000)
    public void stoppingAndRestartingDuringStreamsReleasesOldUpstreamConnections()
            throws Exception {
        List<ProxyEngine.Exchange> events = new CopyOnWriteArrayList<>();
        var proxy = proxy(events);
        try {
            for (int i = 0; i < 8; i++) {
                try (var origin = new Origin(true);
                        Socket browser = browser(proxy, origin)) {
                    proxy.stop();
                    assertTrue(
                            "Stopping left the origin connected",
                            origin.released.await(2, TimeUnit.SECONDS));
                    assertFalse(proxy.running());
                }
                proxy.start(0);
                assertTrue(proxy.running());
            }
        } finally {
            proxy.close();
        }
    }

    @Test(timeout = 15000)
    public void cancelingHttp2CapturePreservesItsPrefixAndLeavesSiblingStreamsUsable()
            throws Exception {
        var ready = new CountDownLatch(1);
        var released = new CountDownLatch(1);
        var cancellation =
                new java.util.concurrent.atomic.AtomicReference<
                        java.util.function.Consumer<IOException>>();
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try (var origin =
                        new Http2Fixture(
                                null,
                                (context, request) -> {
                                    if (request.uri().equals("/fast")) {
                                        Http2Fixture.reply(context, new byte[] {42});
                                        return;
                                    }
                                    context.channel()
                                            .closeFuture()
                                            .addListener(f -> released.countDown());
                                    var head =
                                            new io.netty.handler.codec.http.DefaultHttpResponse(
                                                    io.netty.handler.codec.http.HttpVersion
                                                            .HTTP_1_1,
                                                    io.netty.handler.codec.http.HttpResponseStatus
                                                            .OK);
                                    head.headers().set("content-type", "text/event-stream");
                                    context.write(head);
                                    context.writeAndFlush(
                                            new io.netty.handler.codec.http.DefaultHttpContent(
                                                    io.netty.buffer.Unpooled.wrappedBuffer(
                                                            new byte[512 * 1024])));
                                });
                var transport = new HttpTransport()) {
            var stream =
                    new HttpTransport.ResponseStream() {
                        int received;

                        public boolean started() {
                            return true;
                        }

                        public void onCancellation(
                                java.util.function.Consumer<IOException> cancel) {
                            cancellation.set(cancel);
                        }

                        public CompletableFuture<Void> start(Response head) {
                            return CompletableFuture.completedFuture(null);
                        }

                        public CompletableFuture<Void> content(
                                byte[] bytes, List<Header> trailers, boolean last) {
                            received += bytes.length;
                            if (received == 512 * 1024) ready.countDown();
                            return CompletableFuture.completedFuture(null);
                        }
                    };
            var request =
                    new Request(
                            "GET",
                            uri("http://127.0.0.1:" + origin.port() + "/events"),
                            List.of(),
                            new byte[0],
                            Protocol.HTTP_2);
            Future<Response> response =
                    worker.submit(() -> transport.executeStreaming(request, true, stream));
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            cancellation.get().accept(new EOFException("Test page closed"));
            try {
                response.get(3, TimeUnit.SECONDS);
                fail("Canceled stream completed normally");
            } catch (ExecutionException expected) {
                assertEquals(
                        512 * 1024, HttpTransport.partialResponse(expected).content().length());
            }
            assertTrue(released.await(3, TimeUnit.SECONDS));
            assertArrayEquals(
                    new byte[] {42},
                    transport
                            .execute(
                                    new Request(
                                            "GET",
                                            uri("http://127.0.0.1:" + origin.port() + "/fast"),
                                            List.of(),
                                            new byte[0],
                                            Protocol.HTTP_2))
                            .body());
            assertEquals(
                    "Canceling a stream must not close the shared connection",
                    1,
                    origin.connections.get());
        } finally {
            worker.shutdownNow();
        }
    }
}

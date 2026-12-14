package io.frankheat.gingersnap;

import org.junit.Test;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.GZIPOutputStream;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.*;
import static io.frankheat.gingersnap.MatchReplace.*;
import static io.frankheat.gingersnap.MatchReplaceTest.rule;

/** Real HTTP peers verify what is sent, what is intercepted, and what History receives. */
public class ModificationPipelineTest {
    private ProxyEngine engine(List<Exchange> events) throws Exception {
        var engine =
                new ProxyEngine(
                        null,
                        new Listener() {
                            public void exchange(Exchange e) {
                                events.add(e);
                            }

                            public void changed() {}

                            public void error(String e) {}
                        });
        engine.start(0);
        return engine;
    }

    private Pending pending(ProxyEngine engine, boolean response) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < until) {
            var found =
                    engine.pending().stream()
                            .filter(p -> p.responseStage() == response)
                            .findFirst();
            if (found.isPresent()) return found.get();
            Thread.sleep(10);
        }
        throw new AssertionError("Missing intercept");
    }

    private Exchange terminal(List<Exchange> events) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < until) {
            var found =
                    events.stream()
                            .filter(
                                    e ->
                                            Set.of("Completed", "Error", "Client disconnected")
                                                    .contains(e.state()))
                            .reduce((a, b) -> b);
            if (found.isPresent()) return found.get();
            Thread.sleep(10);
        }
        throw new AssertionError("Missing final capture");
    }

    private Socket browser(ProxyEngine engine, int port, byte[] body, List<Header> headers)
            throws Exception {
        var socket = new Socket("127.0.0.1", engine.port());
        socket.setSoTimeout(8000);
        var out = socket.getOutputStream();
        out.write(
                ("POST http://127.0.0.1:"
                                + port
                                + "/api HTTP/1.1\r\nHost: 127.0.0.1:"
                                + port
                                + "\r\nContent-Length: "
                                + body.length
                                + "\r\n")
                        .getBytes(StandardCharsets.US_ASCII));
        for (var h : headers)
            out.write((h.name() + ": " + h.value() + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
        out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
        return socket;
    }

    private static byte[] gzip(String text) throws Exception {
        var out = new ByteArrayOutputStream();
        try (var zip = new GZIPOutputStream(out)) {
            zip.write(text.getBytes(StandardCharsets.UTF_8));
        }
        return out.toByteArray();
    }

    @Test(timeout = 15000)
    public void orderedRulesThenManualEditsPreserveEarliestOriginalAndExactWireBytes()
            throws Exception {
        List<Exchange> events = new CopyOnWriteArrayList<>();
        var engine = engine(events);
        var executor = Executors.newSingleThreadExecutor();
        byte[] original = gzip("{\"value\":\"first\"}");
        List<Header> headers =
                List.of(
                        new Header("Content-Type", "application/json"),
                        new Header("Content-Encoding", "gzip"),
                        new Header("X-Requested-With", "io.frankheat.gingersnap"),
                        new Header("X-Duplicate", "one"),
                        new Header("X-Duplicate", "two"));
        engine.setMatchReplace(
                new MatchReplace(
                        List.of(
                                privacyHeaderRule(),
                                rule(
                                        Operation.REPLACE,
                                        Location.BODY,
                                        Field.VALUE,
                                        "",
                                        "first",
                                        "second"),
                                rule(
                                        Operation.REPLACE,
                                        Location.BODY,
                                        Field.VALUE,
                                        "",
                                        "second",
                                        "third")),
                        ScopeRules.EMPTY));
        engine.setInterceptionPolicy(new InterceptPolicy(true, true, ""));
        engine.setIntercept(true);
        try (var server = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))) {
            var upstream =
                    executor.submit(
                            () -> {
                                try (var socket = server.accept()) {
                                    socket.setSoTimeout(8000);
                                    Head head = readHead(socket.getInputStream());
                                    byte[] wire =
                                            readBody(
                                                    socket.getInputStream(), head.headers(), false);
                                    assertEquals(
                                            "{\"value\":\"manual\"}",
                                            new String(wire, StandardCharsets.UTF_8));
                                    assertEquals(
                                            Integer.toString(wire.length),
                                            header(head.headers(), "Content-Length"));
                                    assertEquals("", header(head.headers(), "Content-Encoding"));
                                    assertEquals("", header(head.headers(), "Transfer-Encoding"));
                                    assertEquals("", header(head.headers(), "X-Requested-With"));
                                    assertEquals(
                                            2,
                                            head.headers().stream()
                                                    .filter(
                                                            h ->
                                                                    h.name()
                                                                            .equalsIgnoreCase(
                                                                                    "X-Duplicate"))
                                                    .count());
                                    writeResponse(
                                            socket.getOutputStream(),
                                            new Response(
                                                    200,
                                                    "OK",
                                                    List.of(
                                                            new Header(
                                                                    "Content-Type",
                                                                    "application/json"),
                                                            new Header("Content-Encoding", "gzip"),
                                                            new Header("Set-Cookie", "a=1"),
                                                            new Header("Set-Cookie", "b=2")),
                                                    original),
                                            false);
                                }
                                return null;
                            });
            try (var client = browser(engine, server.getLocalPort(), original, headers)) {
                Pending request = pending(engine, false);
                assertArrayEquals(original, request.exchange().originalRequest().body());
                assertEquals(
                        "{\"value\":\"third\"}",
                        new String(request.exchange().request().body(), StandardCharsets.UTF_8));
                Request transformed = request.exchange().request();
                String raw =
                        RequestDraft.display(transformed, HttpMessageDocument.Mode.RAW)
                                .replace("third", "manual");
                assertTrue(
                        engine.decide(
                                request.key(),
                                RequestDraft.resolve(
                                        transformed,
                                        transformed.uri().toString(),
                                        raw,
                                        HttpMessageDocument.Mode.RAW)));
                Pending response = pending(engine, true);
                assertArrayEquals(original, response.exchange().originalResponse().body());
                Response transformedResponse = response.exchange().response();
                assertEquals(
                        "{\"value\":\"third\"}",
                        new String(transformedResponse.body(), StandardCharsets.UTF_8));
                assertTrue(
                        engine.decideResponse(
                                response.key(),
                                ResponseDraft.resolve(
                                        transformedResponse,
                                        ResponseDraft.display(
                                                        transformedResponse,
                                                        HttpMessageDocument.Mode.RAW)
                                                .replace("third", "manual"),
                                        HttpMessageDocument.Mode.RAW,
                                        false)));
                Head delivered = readHead(client.getInputStream());
                byte[] body = readBody(client.getInputStream(), delivered.headers(), true);
                assertEquals("{\"value\":\"manual\"}", new String(body, StandardCharsets.UTF_8));
                assertEquals(
                        2,
                        delivered.headers().stream()
                                .filter(h -> h.name().equalsIgnoreCase("Set-Cookie"))
                                .count());
                assertEquals(
                        Integer.toString(body.length),
                        header(delivered.headers(), "Content-Length"));
                Exchange saved = terminal(events);
                assertArrayEquals(original, saved.originalRequest().body());
                assertArrayEquals(original, saved.originalResponse().body());
                assertArrayEquals(body, saved.response().body());
                assertArrayEquals(body, saved.request().body());
                assertFalse(saved.quietRequest());
                assertFalse(saved.quietResponse());
            }
            upstream.get(5, TimeUnit.SECONDS);
        } finally {
            engine.close();
            executor.shutdownNow();
        }
    }

    @Test(timeout = 15000)
    public void truncatedStreamHistoryRetainsHeadersActuallyDeliveredAndTheirOriginal()
            throws Exception {
        for (boolean highlight : new boolean[] {true, false})
            for (boolean buffered : new boolean[] {false, true}) {
                List<Exchange> events = new CopyOnWriteArrayList<>();
                var engine = engine(events);
                var executor = Executors.newSingleThreadExecutor();
                Rule base =
                        rule(
                                Operation.SET_HEADER,
                                Location.HEADERS,
                                Field.VALUE,
                                "X-Test",
                                "",
                                "changed");
                Rule edit =
                        new Rule(
                                base.id(),
                                base.name(),
                                true,
                                base.tools(),
                                Direction.RESPONSE,
                                base.location(),
                                base.field(),
                                base.operation(),
                                base.headerName(),
                                base.match(),
                                base.replacement(),
                                true,
                                false,
                                highlight);
                engine.setMatchReplace(
                        new MatchReplace(
                                buffered
                                        ? List.of(
                                                edit,
                                                rule(
                                                        Operation.REPLACE,
                                                        Location.BODY,
                                                        Field.VALUE,
                                                        "",
                                                        "partial",
                                                        "must-not-replace"))
                                        : List.of(edit),
                                ScopeRules.EMPTY));
                try (var server = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))) {
                    var upstream =
                            executor.submit(
                                    () -> {
                                        try (var socket = server.accept()) {
                                            Head request = readHead(socket.getInputStream());
                                            readBody(
                                                    socket.getInputStream(),
                                                    request.headers(),
                                                    false);
                                            socket.getOutputStream()
                                                    .write(
                                                            "HTTP/1.1 200 OK\r\nContent-Length: 100\r\nX-Test: original\r\nContent-Type: text/plain\r\n\r\npartial"
                                                                    .getBytes(
                                                                            StandardCharsets
                                                                                    .US_ASCII));
                                            socket.getOutputStream().flush();
                                            if (buffered) Thread.sleep(1250);
                                        }
                                        return null;
                                    });
                    try (var client =
                            browser(engine, server.getLocalPort(), new byte[0], List.of())) {
                        Head delivered = readHead(client.getInputStream());
                        assertEquals("changed", header(delivered.headers(), "X-Test"));
                        Exchange saved = terminal(events);
                        assertEquals("Error", saved.state());
                        assertNotNull(saved.response());
                        assertEquals("changed", header(saved.response().headers(), "X-Test"));
                        assertNotNull(saved.originalResponse());
                        assertEquals(
                                "original", header(saved.originalResponse().headers(), "X-Test"));
                        assertEquals(!highlight, saved.quietResponse());
                        assertArrayEquals(
                                "partial".getBytes(StandardCharsets.US_ASCII),
                                saved.response().body());
                        assertArrayEquals(saved.originalResponse().body(), saved.response().body());
                        if (buffered)
                            assertTrue(saved.error(), saved.error().contains("body rule skipped"));
                    }
                    upstream.get(5, TimeUnit.SECONDS);
                } finally {
                    engine.close();
                    executor.shutdownNow();
                }
            }
    }

    @Test
    public void binaryBodiesAndDuplicateHeadersSurviveRulesAndBothProtocolSerializers()
            throws Exception {
        byte[] binary = new byte[4096];
        new Random(47).nextBytes(binary);
        var rules =
                new MatchReplace(
                        List.of(
                                rule(
                                        Operation.SET_HEADER,
                                        Location.HEADERS,
                                        Field.VALUE,
                                        "X-Test",
                                        "",
                                        "changed"),
                                rule(
                                        Operation.REPLACE,
                                        Location.BODY,
                                        Field.VALUE,
                                        "",
                                        "a",
                                        "long replacement")),
                        ScopeRules.EMPTY);
        for (Protocol source : Protocol.values())
            for (Protocol destination : Protocol.values())
                for (Tool tool : Tool.values()) {
                    List<Header> headers =
                            List.of(
                                    new Header("Host", "virtual.example"),
                                    new Header("Content-Type", "application/octet-stream"),
                                    new Header("Content-Length", "1"),
                                    new Header("Content-Length", "999"),
                                    new Header("Transfer-Encoding", "chunked"),
                                    new Header("Connection", "X-Hop"),
                                    new Header("X-Hop", "private"),
                                    new Header("X-Duplicate", "one"),
                                    new Header("X-Duplicate", "two"));
                    Request original =
                            new Request(
                                    "POST",
                                    URI.create("http://example.com/api"),
                                    headers,
                                    binary,
                                    source);
                    var edit = rules.request(tool, original);
                    assertTrue(edit.note().contains("body rule skipped"));
                    assertSame(original.content(), edit.value().content());
                    Request normalized = NettyMessages.normalized(edit.value(), destination);
                    assertArrayEquals(binary, normalized.body());
                    assertEquals(destination, normalized.protocol());
                    assertEquals("4096", header(normalized.headers(), "Content-Length"));
                    assertEquals(
                            1,
                            normalized.headers().stream()
                                    .filter(h -> h.name().equalsIgnoreCase("Content-Length"))
                                    .count());
                    assertEquals("", header(normalized.headers(), "Transfer-Encoding"));
                    assertEquals("", header(normalized.headers(), "X-Hop"));
                    assertEquals(
                            2,
                            normalized.headers().stream()
                                    .filter(h -> h.name().equalsIgnoreCase("X-Duplicate"))
                                    .count());
                    assertTrue(
                            MessageVersions.same(
                                    normalized, NettyMessages.normalized(normalized, destination)));
                    var wire = NettyMessages.outbound(edit.value(), destination);
                    try {
                        byte[] bytes = new byte[wire.content().readableBytes()];
                        wire.content().getBytes(0, bytes);
                        assertArrayEquals(binary, bytes);
                        assertEquals("changed", wire.headers().get("X-Test"));
                    } finally {
                        wire.release();
                    }
                    assertArrayEquals(binary, original.body());
                    assertEquals(headers, original.headers());
                }
    }

    @Test(timeout = 15000)
    public void stoppingProxyAfterHeaderDeliveryPreservesTheModifiedPartialCapture()
            throws Exception {
        List<Exchange> events = new CopyOnWriteArrayList<>();
        var engine = engine(events);
        var executor = Executors.newSingleThreadExecutor();
        engine.setMatchReplace(
                new MatchReplace(
                        List.of(
                                rule(
                                        Operation.SET_HEADER,
                                        Location.HEADERS,
                                        Field.VALUE,
                                        "X-Test",
                                        "",
                                        "changed")),
                        ScopeRules.EMPTY));
        try (var server = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))) {
            var upstream =
                    executor.submit(
                            () -> {
                                try (var socket = server.accept()) {
                                    socket.setSoTimeout(8000);
                                    Head request = readHead(socket.getInputStream());
                                    readBody(socket.getInputStream(), request.headers(), false);
                                    socket.getOutputStream()
                                            .write(
                                                    "HTTP/1.1 200 OK\r\nContent-Length: 100000000\r\nX-Test: original\r\n\r\npartial"
                                                            .getBytes(StandardCharsets.US_ASCII));
                                    socket.getOutputStream().flush();
                                    while (socket.getInputStream().read() != -1) {}
                                }
                                return null;
                            });
            try (var client = browser(engine, server.getLocalPort(), new byte[0], List.of())) {
                assertEquals(
                        "changed", header(readHead(client.getInputStream()).headers(), "X-Test"));
                assertArrayEquals(
                        "partial".getBytes(StandardCharsets.US_ASCII),
                        client.getInputStream().readNBytes(7));
                engine.stop();
                Exchange saved = terminal(events);
                assertNotNull("Stopping discarded the captured response", saved.response());
                assertNotNull(saved.originalResponse());
                assertEquals("changed", header(saved.response().headers(), "X-Test"));
                assertEquals("original", header(saved.originalResponse().headers(), "X-Test"));
                assertArrayEquals(
                        "partial".getBytes(StandardCharsets.US_ASCII), saved.response().body());
                assertTrue(saved.error().contains("Proxy stopped"));
            }
            upstream.get(5, TimeUnit.SECONDS);
        } finally {
            engine.close();
            executor.shutdownNow();
        }
    }

    @Test(timeout = 15000)
    public void interruptedHttp2CallKeepsPartialBytesWithoutClosingSiblingConnection()
            throws Exception {
        byte[] prefix = "partial".getBytes(StandardCharsets.US_ASCII);
        var received = new CountDownLatch(1);
        var finished = new CountDownLatch(1);
        var error = new java.util.concurrent.atomic.AtomicReference<IOException>();
        var interrupted = new java.util.concurrent.atomic.AtomicBoolean();
        try (var origin =
                        new Http2Fixture(
                                null,
                                (ctx, request) -> {
                                    if (request.uri().equals("/slow")) {
                                        var head =
                                                new io.netty.handler.codec.http.DefaultHttpResponse(
                                                        io.netty.handler.codec.http.HttpVersion
                                                                .HTTP_1_1,
                                                        io.netty.handler.codec.http
                                                                .HttpResponseStatus.OK);
                                        head.headers().set("content-length", "100000000");
                                        ctx.write(head);
                                        ctx.writeAndFlush(
                                                new io.netty.handler.codec.http.DefaultHttpContent(
                                                        io.netty.buffer.Unpooled.wrappedBuffer(
                                                                prefix)));
                                    } else
                                        Http2Fixture.reply(
                                                ctx, "sibling".getBytes(StandardCharsets.US_ASCII));
                                });
                var transport = new HttpTransport()) {
            Request slow =
                    new Request(
                            "GET",
                            URI.create("http://127.0.0.1:" + origin.port() + "/slow"),
                            List.of(),
                            new byte[0],
                            Protocol.HTTP_2);
            Thread worker =
                    new Thread(
                            () -> {
                                try {
                                    transport.executeStreaming(
                                            slow,
                                            false,
                                            new HttpTransport.ResponseStream() {
                                                public boolean started() {
                                                    return true;
                                                }

                                                public CompletableFuture<Void> start(
                                                        Response head) {
                                                    return CompletableFuture.completedFuture(null);
                                                }

                                                public CompletableFuture<Void> content(
                                                        byte[] bytes,
                                                        List<Header> trailers,
                                                        boolean last) {
                                                    if (bytes.length > 0) received.countDown();
                                                    return CompletableFuture.completedFuture(null);
                                                }
                                            });
                                } catch (IOException failed) {
                                    error.set(failed);
                                } finally {
                                    interrupted.set(Thread.currentThread().isInterrupted());
                                    finished.countDown();
                                }
                            },
                            "audit-interrupted-h2");
            worker.start();
            try {
                assertTrue(received.await(5, TimeUnit.SECONDS));
                worker.interrupt();
                assertTrue(finished.await(3, TimeUnit.SECONDS));
                assertTrue(interrupted.get());
                assertNotNull(error.get());
                Response partial = HttpTransport.partialResponse(error.get());
                assertNotNull(partial);
                assertArrayEquals(prefix, partial.body());
                Response sibling =
                        transport.execute(
                                new Request(
                                        "GET",
                                        URI.create("http://127.0.0.1:" + origin.port() + "/fast"),
                                        List.of(),
                                        new byte[0],
                                        Protocol.HTTP_2));
                assertArrayEquals("sibling".getBytes(StandardCharsets.US_ASCII), sibling.body());
                assertEquals(1, origin.connections.get());
            } finally {
                worker.interrupt();
                worker.join(3000);
            }
        }
    }
}

package io.frankheat.gingersnap;

import org.junit.*;
import javax.net.ssl.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.*;

/** curl/nghttp2 is an independent HTTP/2 client, rather than our own transport in a loop. */
public class Http2ProxyTest {
    private static CertificateAuthority ca;
    private static SSLContext trusted;
    private static Path pem;
    private final BlockingQueue<Exchange> events = new LinkedBlockingQueue<>();
    private ProxyEngine proxy;
    private final List<AutoCloseable> resources = new ArrayList<>();

    @BeforeClass
    public static void certificates() throws Exception {
        Assume.assumeTrue(
                "curl reference client required", Files.isExecutable(Path.of("/usr/bin/curl")));
        ca = new CertificateAuthority(Files.createTempDirectory("h2-proxy-ca").toFile());
        pem = Files.createTempFile("h2-proxy-ca", ".pem");
        Files.write(
                pem,
                ("-----BEGIN CERTIFICATE-----\n"
                                + Base64.getMimeEncoder(64, new byte[] {10})
                                        .encodeToString(ca.encoded())
                                + "\n-----END CERTIFICATE-----\n")
                        .getBytes(StandardCharsets.US_ASCII));
        KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
        store.load(null);
        store.setCertificateEntry(
                "ca",
                java.security.cert.CertificateFactory.getInstance("X.509")
                        .generateCertificate(new ByteArrayInputStream(ca.encoded())));
        TrustManagerFactory trust =
                TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(store);
        trusted = TlsSupport.context(null, trust.getTrustManagers());
    }

    @Before
    public void start() throws Exception {
        proxy =
                new ProxyEngine(
                        ca,
                        new Listener() {
                            public void exchange(Exchange value) {
                                events.add(value);
                            }

                            public void changed() {}

                            public void error(String error) {}
                        },
                        new HttpTransport(trusted));
        proxy.start(0);
    }

    @After
    public void close() throws Exception {
        proxy.close();
        Collections.reverse(resources);
        for (AutoCloseable resource : resources) resource.close();
    }

    private Http2Fixture origin() throws Exception {
        Http2Fixture fixture =
                new Http2Fixture(
                        ca.context("localhost"),
                        (ctx, request) ->
                                Http2Fixture.reply(
                                        ctx, "hello h2".getBytes(StandardCharsets.UTF_8)));
        resources.add(fixture);
        return fixture;
    }

    private Process curl(String url, String protocol, String... extra) throws Exception {
        List<String> args =
                new ArrayList<>(
                        List.of(
                                "/usr/bin/curl",
                                "--silent",
                                "--show-error",
                                "--include",
                                protocol,
                                "--noproxy",
                                "",
                                "--proxy",
                                "http://127.0.0.1:" + proxy.port(),
                                "--cacert",
                                pem.toString(),
                                "--max-time",
                                "8",
                                "--write-out",
                                "\n%{http_version}"));
        args.addAll(List.of(extra));
        args.add(url);
        return new ProcessBuilder(args).redirectErrorStream(true).start();
    }

    private String finish(Process process) throws Exception {
        assertTrue(process.waitFor(10, TimeUnit.SECONDS));
        String value = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(value, 0, process.exitValue());
        return value;
    }

    private Exchange completed() throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < until) {
            Exchange value = events.poll(1, TimeUnit.SECONDS);
            if (value != null
                    && (value.state().equals("Completed")
                            || value.state().equals("Error")
                            || value.state().equals("Dropped"))) return value;
        }
        throw new AssertionError("Missing capture");
    }

    private Pending pending() throws Exception {
        for (int i = 0; i < 100; i++) {
            if (!proxy.pending().isEmpty()) return proxy.pending().get(0);
            Thread.sleep(20);
        }
        throw new AssertionError("Missing intercepted stream");
    }

    @Test
    public void matchReplaceEditsHttp2BodiesAndKeepsOriginalCapture() throws Exception {
        Http2Fixture fixture =
                new Http2Fixture(
                        ca.context("localhost"),
                        (ctx, request) -> {
                            io.netty.handler.codec.http.DefaultFullHttpResponse response =
                                    new io.netty.handler.codec.http.DefaultFullHttpResponse(
                                            io.netty.handler.codec.http.HttpVersion.HTTP_1_1,
                                            io.netty.handler.codec.http.HttpResponseStatus.OK,
                                            io.netty.buffer.Unpooled.wrappedBuffer(
                                                    "original".getBytes(StandardCharsets.UTF_8)));
                            response.headers()
                                    .set("content-type", "text/plain")
                                    .set("content-length", 8);
                            ctx.writeAndFlush(response);
                        });
        resources.add(fixture);
        proxy.setMatchReplace(
                MatchReplaceTest.rules(
                        MatchReplaceTest.rule(
                                MatchReplace.Operation.REPLACE,
                                MatchReplace.Location.BODY,
                                MatchReplace.Field.VALUE,
                                "",
                                "original",
                                "modified response")));
        String wire = finish(curl("https://localhost:" + fixture.port() + "/", "--http2"));
        assertTrue(wire, wire.contains("modified response"));
        Exchange saved = completed();
        assertEquals(Protocol.HTTP_2, saved.response().protocol());
        assertEquals(
                "original", new String(saved.originalResponse().body(), StandardCharsets.UTF_8));
    }

    @Test
    public void tlsConnectCarriesRealHttp2InBothDirectionsWithTrailers() throws Exception {
        Http2Fixture fixture = origin();
        String value =
                finish(curl("https://localhost:" + fixture.port() + "/a%2Fb?q=1", "--http2"));
        assertTrue(value, value.endsWith("\n2"));
        assertTrue(value, value.contains("hello h2"));
        assertTrue(value, value.contains("x-checksum: kept"));
        Exchange capture = completed();
        assertEquals(capture.error(), "Completed", capture.state());
        assertEquals(Protocol.HTTP_2, capture.request().protocol());
        assertEquals(Protocol.HTTP_2, capture.response().protocol());
        assertEquals("kept", header(capture.response().trailers(), "x-checksum"));
        assertEquals("/a%2Fb?q=1", target(capture.request().uri()));
    }

    @Test
    public void browserHttp1IsTranslatedToHttp2Upstream() throws Exception {
        Http2Fixture fixture = origin();
        String value = finish(curl("https://localhost:" + fixture.port() + "/", "--http1.1"));
        assertTrue(value, value.endsWith("\n1.1"));
        assertEquals(Protocol.HTTP_2, completed().response().protocol());
    }

    @Test
    public void browserHttp2IsTranslatedToHttp1WhenOriginDoesNotNegotiateH2() throws Exception {
        try (SSLServerSocket origin =
                (SSLServerSocket)
                        ca.context("localhost")
                                .getServerSocketFactory()
                                .createServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            CompletableFuture<Void> served =
                    CompletableFuture.runAsync(
                            () -> {
                                try (SSLSocket socket = (SSLSocket) origin.accept()) {
                                    socket.setSoTimeout(5000);
                                    readHead(socket.getInputStream());
                                    writeResponse(
                                            socket.getOutputStream(),
                                            new Response(
                                                    200,
                                                    "OK",
                                                    List.of(),
                                                    "http1 origin".getBytes()),
                                            false);
                                } catch (Exception e) {
                                    throw new CompletionException(e);
                                }
                            });
            String value =
                    finish(curl("https://localhost:" + origin.getLocalPort() + "/", "--http2"));
            assertTrue(value, value.endsWith("\n2"));
            assertTrue(value, value.contains("http1 origin"));
            Exchange capture = completed();
            assertEquals(Protocol.HTTP_1_1, capture.request().protocol());
            assertEquals(Protocol.HTTP_1_1, capture.response().protocol());
            served.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    public void responseInterceptionEditsHttp2WithoutLosingTrailers() throws Exception {
        Http2Fixture fixture = origin();
        proxy.setInterceptionPolicy(new InterceptPolicy(false, true, ""));
        proxy.setIntercept(true);
        Process client = curl("https://localhost:" + fixture.port() + "/response", "--http2");
        Pending waiting = pending();
        assertTrue(waiting.responseStage());
        assertEquals(Protocol.HTTP_2, waiting.exchange().response().protocol());
        String pretty =
                ResponseDraft.display(
                        waiting.exchange().response(), HttpMessageDocument.Mode.PRETTY);
        Response edited =
                ResponseDraft.resolve(
                        waiting.exchange().response(),
                        pretty.replace("HTTP/2 200", "HTTP/2 202").replace("hello h2", "edited h2"),
                        HttpMessageDocument.Mode.PRETTY,
                        false);
        assertTrue(proxy.decideResponse(waiting.key(), edited));
        String wire = finish(client);
        assertTrue(wire, wire.contains("HTTP/2 202"));
        assertTrue(wire, wire.contains("edited h2"));
        assertTrue(wire, wire.contains("x-checksum: kept"));
        assertTrue(wire, wire.endsWith("\n2"));
        assertEquals(202, completed().response().status());
    }

    @Test
    public void interceptCanEditAndForwardAnHttp2Request() throws Exception {
        Http2Fixture fixture = origin();
        proxy.setIntercept(true);
        Process curl = curl("https://localhost:" + fixture.port() + "/before", "--http2");
        Pending pending = pending();
        assertEquals(Protocol.HTTP_2, pending.exchange().request().protocol());
        Request edited =
                edit(
                        "https://localhost:" + fixture.port() + "/after?edited=1",
                        "POST /after?edited=1 HTTP/2\nHost: ignored\nContent-Type: text/plain\n\nedited body");
        assertTrue(proxy.decide(pending.exchange().id(), edited));
        String value = finish(curl);
        assertTrue(value, value.endsWith("\n2"));
        Exchange capture = completed();
        assertEquals("POST", capture.request().method());
        assertEquals("/after?edited=1", target(capture.request().uri()));
        assertArrayEquals("edited body".getBytes(), capture.request().body());
        assertEquals(Protocol.HTTP_2, capture.response().protocol());
    }

    @Test
    public void droppingAndResettingAnInterceptedStreamDoesNotLeaveItPending() throws Exception {
        Http2Fixture fixture = origin();
        proxy.setIntercept(true);
        Process dropped = curl("https://localhost:" + fixture.port() + "/drop", "--http2");
        Pending pending = pending();
        assertTrue(proxy.decide(pending.exchange().id(), null));
        assertTrue(finish(dropped).contains("Request dropped"));
        Exchange local = completed();
        assertEquals("Dropped", local.state());
        assertEquals(Protocol.HTTP_2, local.response().protocol());
        assertEquals(0, fixture.requests.size());
        Process cancelled =
                curl(
                        "https://localhost:" + fixture.port() + "/cancel",
                        "--http2",
                        "--max-time",
                        "0.5");
        pending();
        assertTrue(cancelled.waitFor(3, TimeUnit.SECONDS));
        for (int i = 0; i < 100 && !proxy.pending().isEmpty(); i++) Thread.sleep(20);
        assertTrue(proxy.pending().isEmpty());
        proxy.setIntercept(false);
        assertTrue(
                finish(curl("https://localhost:" + fixture.port() + "/works", "--http2"))
                        .contains("hello h2"));
    }

    @Test
    public void cleartextProxyAcceptsBothPriorKnowledgeAndHttp2Upgrade() throws Exception {
        try (Http2Fixture fixture =
                new Http2Fixture(
                        null, (ctx, request) -> Http2Fixture.reply(ctx, "h2c".getBytes()))) {
            for (String flag : List.of("--http2-prior-knowledge", "--http2")) {
                Process curl =
                        new ProcessBuilder(
                                        "/usr/bin/curl",
                                        "--silent",
                                        "--show-error",
                                        "--noproxy",
                                        "*",
                                        flag,
                                        "--max-time",
                                        "5",
                                        "-H",
                                        "Host: localhost:" + fixture.port(),
                                        "--write-out",
                                        "\n%{http_version}",
                                        "http://127.0.0.1:" + proxy.port() + "/cleartext")
                                .redirectErrorStream(true)
                                .start();
                String value = finish(curl);
                assertTrue(flag + ": " + value, value.endsWith("\n2"));
                assertTrue(value, value.contains("h2c"));
                assertEquals(Protocol.HTTP_2, completed().response().protocol());
            }
        }
    }

    @Test
    public void http2HeadersAndDataReachBrowserBeforeEndStream() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        Http2Fixture fixture =
                new Http2Fixture(
                        ca.context("localhost"),
                        (ctx, request) -> {
                            var head =
                                    new io.netty.handler.codec.http.DefaultHttpResponse(
                                            io.netty.handler.codec.http.HttpVersion.HTTP_1_1,
                                            io.netty.handler.codec.http.HttpResponseStatus.OK);
                            head.headers().set("content-type", "text/plain");
                            ctx.write(head);
                            ctx.writeAndFlush(
                                    new io.netty.handler.codec.http.DefaultHttpContent(
                                            io.netty.buffer.Unpooled.wrappedBuffer(
                                                    "early-h2"
                                                            .getBytes(StandardCharsets.US_ASCII))));
                            CompletableFuture.runAsync(
                                    () -> {
                                        try {
                                            if (release.await(6, TimeUnit.SECONDS))
                                                ctx.executor()
                                                        .execute(
                                                                () -> {
                                                                    var last =
                                                                            new io.netty.handler
                                                                                    .codec.http
                                                                                    .DefaultLastHttpContent(
                                                                                    io.netty.buffer
                                                                                            .Unpooled
                                                                                            .wrappedBuffer(
                                                                                                    "-last"
                                                                                                            .getBytes(
                                                                                                                    StandardCharsets
                                                                                                                            .US_ASCII)));
                                                                    last.trailingHeaders()
                                                                            .set(
                                                                                    "x-checksum",
                                                                                    "kept");
                                                                    ctx.writeAndFlush(last);
                                                                });
                                        } catch (InterruptedException e) {
                                            Thread.currentThread().interrupt();
                                        }
                                    });
                        });
        resources.add(fixture);
        Process process =
                curl(
                        "https://localhost:" + fixture.port() + "/progressive",
                        "--http2",
                        "--no-buffer");
        try {
            Future<String> early =
                    CompletableFuture.supplyAsync(
                            () -> {
                                try {
                                    StringBuilder text = new StringBuilder();
                                    int value;
                                    while ((value = process.getInputStream().read()) >= 0) {
                                        text.append((char) value);
                                        if (text.toString().contains("early-h2"))
                                            return text.toString();
                                    }
                                    return text.toString();
                                } catch (IOException e) {
                                    throw new CompletionException(e);
                                }
                            });
            assertTrue(early.get(4, TimeUnit.SECONDS).contains("early-h2"));
            assertFalse(events.stream().anyMatch(x -> x.state().equals("Completed")));
            release.countDown();
            String rest = finish(process);
            assertTrue(rest, rest.contains("-last"));
            Exchange capture = completed();
            assertEquals(Protocol.HTTP_2, capture.response().protocol());
            assertEquals(
                    "early-h2-last",
                    new String(capture.response().body(), StandardCharsets.US_ASCII));
            assertEquals("kept", header(capture.response().trailers(), "x-checksum"));
        } finally {
            release.countDown();
            process.destroyForcibly();
        }
    }
}

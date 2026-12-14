package io.frankheat.gingersnap;

import org.junit.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;

public class Http2TransportTest {
    private static CertificateAuthority ca;
    private static SSLContext trusted;
    private static TrustManager[] fixtureTrust;
    private final List<AutoCloseable> resources = new ArrayList<>();

    @BeforeClass
    public static void tls() throws Exception {
        ca = new CertificateAuthority(Files.createTempDirectory("h2-ca").toFile());
        KeyStore keys = KeyStore.getInstance(KeyStore.getDefaultType());
        keys.load(null);
        keys.setCertificateEntry(
                "fixture",
                java.security.cert.CertificateFactory.getInstance("X.509")
                        .generateCertificate(new ByteArrayInputStream(ca.encoded())));
        TrustManagerFactory factory =
                TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(keys);
        fixtureTrust = factory.getTrustManagers();
        trusted = TlsSupport.context(null, fixtureTrust);
    }

    @After
    public void close() throws Exception {
        Collections.reverse(resources);
        for (AutoCloseable value : resources) value.close();
    }

    private HttpTransport transport() {
        HttpTransport t = new HttpTransport(trusted);
        resources.add(t);
        return t;
    }

    @Test
    public void largeHttp2ResponseSpillsToDiskAndKeepsTrailers() throws Exception {
        byte[] bytes = new byte[12 * 1024 * 1024 + 5];
        new Random(77).nextBytes(bytes);
        Http2Fixture fixture = origin(false, (ctx, request) -> Http2Fixture.reply(ctx, bytes));
        Response response =
                transport()
                        .execute(
                                new Request(
                                        "GET",
                                        uri("http://localhost:" + fixture.port() + "/large"),
                                        List.of(),
                                        new byte[0],
                                        Protocol.HTTP_2));
        assertEquals(bytes.length, response.content().length());
        assertTrue(response.content().onDisk());
        assertEquals("kept", header(response.trailers(), "x-checksum"));
        try (InputStream input = response.content().open()) {
            assertArrayEquals(
                    java.security.MessageDigest.getInstance("SHA-256").digest(bytes),
                    LargeResponseFixture.hash(input));
        }
    }

    @Test
    public void bodylessLargeRepresentationMetadataIsAcceptedOverHttp2() throws Exception {
        Http2Fixture fixture =
                origin(
                        false,
                        (ctx, request) -> {
                            var response =
                                    new io.netty.handler.codec.http.DefaultFullHttpResponse(
                                            io.netty.handler.codec.http.HttpVersion.HTTP_1_1,
                                            request.uri().equals("/cached")
                                                    ? io.netty.handler.codec.http.HttpResponseStatus
                                                            .NOT_MODIFIED
                                                    : io.netty.handler.codec.http.HttpResponseStatus
                                                            .OK);
                            response.headers().set("content-length", "10000000");
                            ctx.writeAndFlush(response);
                        });
        HttpTransport transport = transport();
        for (String method : List.of("HEAD", "GET")) {
            Response response =
                    transport.execute(
                            new Request(
                                    method,
                                    uri(
                                            "http://localhost:"
                                                    + fixture.port()
                                                    + (method.equals("HEAD")
                                                            ? "/head"
                                                            : "/cached")),
                                    List.of(),
                                    new byte[0],
                                    Protocol.HTTP_2));
            assertEquals(method.equals("HEAD") ? 200 : 304, response.status());
            assertEquals("10000000", header(response.headers(), "Content-Length"));
            assertEquals(0, response.body().length);
        }
        assertEquals(1, fixture.connections.get());
    }

    @Test
    public void goAwayRetriesOnlyTheStreamTheServerExplicitlyDidNotProcess() throws Exception {
        var refused = new java.util.concurrent.atomic.AtomicBoolean();
        Http2Fixture fixture =
                origin(
                        false,
                        (ctx, request) -> {
                            if (request.uri().equals("/retry")
                                    && refused.compareAndSet(false, true)) {
                                var parent = ctx.channel().parent();
                                var codec =
                                        parent.pipeline()
                                                .get(
                                                        io.netty.handler.codec.http2.Http2FrameCodec
                                                                .class);
                                var context = parent.pipeline().context(codec);
                                codec.encoder()
                                        .writeGoAway(
                                                context,
                                                1,
                                                0,
                                                io.netty.buffer.Unpooled.EMPTY_BUFFER,
                                                context.newPromise());
                                context.flush();
                            } else
                                Http2Fixture.reply(ctx, "ok".getBytes(StandardCharsets.US_ASCII));
                        });
        HttpTransport transport = transport();
        String base = "http://localhost:" + fixture.port();
        assertEquals(
                200,
                transport
                        .execute(
                                new Request(
                                        "GET",
                                        uri(base + "/prime"),
                                        List.of(),
                                        new byte[0],
                                        Protocol.HTTP_2))
                        .status());
        ExecutorService client = Executors.newSingleThreadExecutor();
        try {
            assertEquals(
                    200,
                    client.submit(
                                    () ->
                                            transport.execute(
                                                    new Request(
                                                            "POST",
                                                            uri(base + "/retry"),
                                                            List.of(),
                                                            new byte[] {1},
                                                            Protocol.HTTP_2)))
                            .get(4, TimeUnit.SECONDS)
                            .status());
            assertEquals(2, fixture.connections.get());
        } finally {
            client.shutdownNow();
        }
    }

    @Test
    public void
            resetAfterResponseHeadersPreservesBytesWithoutRetryingPostOrClosingTheSharedConnection()
                    throws Exception {
        var fixture =
                origin(
                        false,
                        (ctx, request) -> {
                            if (request.uri().equals("/cut")) {
                                var head =
                                        new io.netty.handler.codec.http.DefaultHttpResponse(
                                                io.netty.handler.codec.http.HttpVersion.HTTP_1_1,
                                                io.netty.handler.codec.http.HttpResponseStatus.OK);
                                head.headers().set("content-type", "text/plain");
                                ctx.write(head);
                                ctx.writeAndFlush(
                                                new io.netty.handler.codec.http.DefaultHttpContent(
                                                        io.netty.buffer.Unpooled.copiedBuffer(
                                                                "part", StandardCharsets.US_ASCII)))
                                        .addListener(
                                                ignored ->
                                                        ctx.writeAndFlush(
                                                                new io.netty.handler.codec.http2
                                                                        .DefaultHttp2ResetFrame(
                                                                        io.netty.handler.codec.http2
                                                                                .Http2Error
                                                                                .REFUSED_STREAM)));
                            } else
                                Http2Fixture.reply(
                                        ctx, "healthy".getBytes(StandardCharsets.US_ASCII));
                        });
        HttpTransport transport = transport();
        Request request =
                new Request(
                        "POST",
                        uri("http://localhost:" + fixture.port() + "/cut"),
                        List.of(),
                        "body".getBytes(StandardCharsets.US_ASCII),
                        Protocol.HTTP_2);
        try {
            transport.execute(request);
            fail("Reset response must remain an error");
        } catch (IOException error) {
            Response partial = HttpTransport.partialResponse(error);
            assertNotNull(error.toString(), partial);
            assertEquals(200, partial.status());
            assertArrayEquals("part".getBytes(StandardCharsets.US_ASCII), partial.body());
            assertEquals(Protocol.HTTP_2, partial.protocol());
        }
        assertEquals(
                1, fixture.requests.stream().filter(item -> item.uri().equals("/cut")).count());
        assertArrayEquals(
                "healthy".getBytes(StandardCharsets.US_ASCII),
                transport
                        .execute(
                                new Request(
                                        "GET",
                                        uri("http://localhost:" + fixture.port() + "/healthy"),
                                        List.of(),
                                        new byte[0],
                                        Protocol.HTTP_2))
                        .body());
        assertEquals(1, fixture.connections.get());
    }

    @Test
    @SuppressWarnings("unchecked")
    public void failedPublishedReservationDoesNotPoisonLaterRequests() throws Exception {
        Http2Fixture fixture =
                origin(
                        false,
                        (ctx, request) ->
                                Http2Fixture.reply(
                                        ctx, "recovered".getBytes(StandardCharsets.UTF_8)));
        HttpTransport transport = transport();
        Class<?> keyType = Class.forName(HttpTransport.class.getName() + "$Key"),
                modeType = Class.forName(HttpTransport.class.getName() + "$Mode");
        Object mode =
                Arrays.stream(modeType.getEnumConstants())
                        .filter(v -> v.toString().equals("HTTP2"))
                        .findFirst()
                        .orElseThrow();
        var constructor =
                keyType.getDeclaredConstructor(String.class, int.class, boolean.class, modeType);
        constructor.setAccessible(true);
        Object key = constructor.newInstance("localhost", fixture.port(), false, mode);
        var member = HttpTransport.class.getDeclaredField("pool");
        member.setAccessible(true);
        // Reproduce the state where failure completes just before computeIfAbsent publishes its
        // future.
        ((Map<Object, Object>) member.get(transport))
                .put(
                        key,
                        CompletableFuture.failedFuture(
                                new IOException("Transient lookup failure")));
        Request request = request(fixture, false, "/recovered", new byte[0]);
        try {
            transport.execute(request);
            fail("The first reservation should fail");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("Transient lookup failure"));
        }
        assertEquals(
                "recovered", new String(transport.execute(request).body(), StandardCharsets.UTF_8));
        assertEquals(1, fixture.requests.size());
    }

    private Http2Fixture origin(boolean secure, Http2Fixture.Reply reply) throws Exception {
        Http2Fixture f = new Http2Fixture(secure ? ca.context("localhost") : null, reply);
        resources.add(f);
        return f;
    }

    private Request request(Http2Fixture fixture, boolean secure, String path, byte[] body)
            throws Exception {
        return new Request(
                "POST",
                uri((secure ? "https" : "http") + "://localhost:" + fixture.port() + path),
                List.of(
                        new Header("X-Mixed-Case", "value"),
                        new Header("X-Duplicate", "one"),
                        new Header("X-Duplicate", "two"),
                        new Header("Connection", "X-Hop"),
                        new Header("X-Hop", "remove")),
                body,
                Protocol.HTTP_2,
                List.of(new Header("x-request-trailer", "yes")));
    }

    @Test
    public void downloadProgressTracksActualHttp2BytesAndCancelLeavesConnectionUsable()
            throws Exception {
        byte[] body = new byte[128 * 1024];
        new Random(9).nextBytes(body);
        Http2Fixture fixture = origin(true, (ctx, request) -> Http2Fixture.reply(ctx, body));
        HttpTransport t = transport();
        java.util.concurrent.atomic.AtomicLong received =
                new java.util.concurrent.atomic.AtomicLong();
        java.util.concurrent.atomic.AtomicInteger updates =
                new java.util.concurrent.atomic.AtomicInteger();
        Response response =
                t.executeDownload(
                        request(fixture, true, "/download", new byte[0]),
                        (bytes, total) -> {
                            received.set(bytes);
                            updates.incrementAndGet();
                        });
        assertArrayEquals(body, response.body());
        assertEquals(body.length, received.get());
        assertTrue(updates.get() > 1);
        try {
            t.executeDownload(
                    request(fixture, true, "/cancel", new byte[0]),
                    (bytes, total) -> {
                        if (bytes > 0) throw new IOException("Canceled fixture");
                    });
            fail("Expected cancellation");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("Canceled fixture"));
        }
        assertArrayEquals(
                body, t.executeAutomatic(request(fixture, true, "/after", new byte[0])).body());
    }

    @Test
    public void tlsAlpnSendsActualHttp2AndKeepsBinaryBodyDuplicatesAndTrailers() throws Exception {
        Http2Fixture f =
                origin(
                        true,
                        (ctx, request) ->
                                Http2Fixture.reply(ctx, new byte[] {0, 1, 2, (byte) 255}));
        try (HttpTransport t = transport()) {
            Response response =
                    t.execute(request(f, true, "/a%2Fb?q=one%20two", new byte[] {0, 7, 8}));
            assertEquals(Protocol.HTTP_2, response.protocol());
            assertEquals("", header(response.headers(), "Transfer-Encoding"));
            assertArrayEquals(new byte[] {0, 1, 2, (byte) 255}, response.body());
            assertEquals(
                    2,
                    response.headers().stream()
                            .filter(h -> h.name().equalsIgnoreCase("set-cookie"))
                            .count());
            assertEquals("kept", header(response.trailers(), "x-checksum"));
            var sent = f.requests.poll(2, TimeUnit.SECONDS);
            assertNotNull(sent);
            try {
                assertEquals("/a%2Fb?q=one%20two", sent.uri());
                assertEquals("value", sent.headers().get("x-mixed-case"));
                assertEquals(List.of("one", "two"), sent.headers().getAll("x-duplicate"));
                assertNull(sent.headers().get("x-hop"));
                assertNull(sent.headers().get("connection"));
                assertEquals("yes", sent.trailingHeaders().get("x-request-trailer"));
                assertEquals(3, sent.content().readableBytes());
            } finally {
                sent.release();
            }
        }
    }

    @Test
    public void cleartextPriorKnowledgeAndLargeFlowControlledBodies() throws Exception {
        byte[] body = new byte[512 * 1024];
        new Random(42).nextBytes(body);
        Http2Fixture f = origin(false, (ctx, request) -> Http2Fixture.reply(ctx, body));
        Response response = transport().execute(request(f, false, "/large", body));
        assertEquals(Protocol.HTTP_2, response.protocol());
        assertArrayEquals(body, response.body());
        var sent = f.requests.poll(2, TimeUnit.SECONDS);
        assertNotNull(sent);
        try {
            byte[] got = new byte[sent.content().readableBytes()];
            sent.content().readBytes(got);
            assertArrayEquals(body, got);
        } finally {
            sent.release();
        }
    }

    @Test
    public void concurrentStreamsShareAConnectionAndAWaitingStreamDoesNotBlockOthers()
            throws Exception {
        CountDownLatch slowStarted = new CountDownLatch(1), release = new CountDownLatch(1);
        Http2Fixture f =
                origin(
                        true,
                        (ctx, request) -> {
                            if (request.uri().equals("/slow")) {
                                slowStarted.countDown();
                                CompletableFuture.runAsync(
                                        () -> {
                                            try {
                                                release.await(5, TimeUnit.SECONDS);
                                                ctx.executor()
                                                        .execute(
                                                                () ->
                                                                        Http2Fixture.reply(
                                                                                ctx,
                                                                                "slow".getBytes()));
                                            } catch (Exception ignored) {
                                            }
                                        });
                            } else Http2Fixture.reply(ctx, "fast".getBytes());
                        });
        HttpTransport t = transport();
        ExecutorService clients = Executors.newFixedThreadPool(8);
        try {
            Future<Response> slow =
                    clients.submit(() -> t.execute(request(f, true, "/slow", new byte[0])));
            assertTrue(slowStarted.await(3, TimeUnit.SECONDS));
            List<Future<Response>> fast = new ArrayList<>();
            for (int i = 0; i < 7; i++)
                fast.add(clients.submit(() -> t.execute(request(f, true, "/fast", new byte[0]))));
            for (var future : fast)
                assertEquals("fast", new String(future.get(4, TimeUnit.SECONDS).body()));
            assertFalse(slow.isDone());
            assertEquals(1, f.connections.get());
            release.countDown();
            assertEquals("slow", new String(slow.get(3, TimeUnit.SECONDS).body()));
        } finally {
            release.countDown();
            clients.shutdownNow();
        }
    }

    @Test
    public void http2IsNeverSilentlyDowngradedToHttp1AndNoRequestIsSent() throws Exception {
        try (SSLServerSocket server =
                (SSLServerSocket)
                        ca.context("localhost")
                                .getServerSocketFactory()
                                .createServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Future<Integer> bytes =
                    CompletableFuture.supplyAsync(
                            () -> {
                                try (SSLSocket socket = (SSLSocket) server.accept()) {
                                    socket.setSoTimeout(3000);
                                    socket.startHandshake();
                                    return socket.getInputStream().read();
                                } catch (Exception e) {
                                    return -1;
                                }
                            });
            try {
                transport()
                        .execute(
                                new Request(
                                        "GET",
                                        uri("https://localhost:" + server.getLocalPort() + "/"),
                                        List.of(),
                                        new byte[0],
                                        Protocol.HTTP_2));
                fail("HTTP/2 was silently downgraded");
            } catch (IOException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("HTTP/2"));
            }
            assertEquals(Integer.valueOf(-1), bytes.get(4, TimeUnit.SECONDS));
        }
    }

    @Test
    public void http2GetCanCarryABodyAndResponseProtocolIsVisibleInPreview() throws Exception {
        Http2Fixture f =
                origin(false, (ctx, request) -> Http2Fixture.reply(ctx, "hello".getBytes()));
        Response response =
                transport()
                        .execute(
                                new Request(
                                        "GET",
                                        uri("http://localhost:" + f.port() + "/"),
                                        List.of(),
                                        "body".getBytes(),
                                        Protocol.HTTP_2));
        assertTrue(response.preview().startsWith("HTTP/2 200\n"));
        var sent = f.requests.poll(2, TimeUnit.SECONDS);
        assertNotNull(sent);
        try {
            assertEquals("GET", sent.method().name());
            assertEquals("body", sent.content().toString(StandardCharsets.UTF_8));
        } finally {
            sent.release();
        }
    }

    @Test
    public void goAwayRetiresTheConnectionWithoutLosingTheResponse() throws Exception {
        Http2Fixture f =
                origin(
                        true,
                        (ctx, request) -> {
                            Http2Fixture.reply(ctx, "ok".getBytes());
                            ctx.channel()
                                    .parent()
                                    .writeAndFlush(
                                            new io.netty.handler.codec.http2
                                                    .DefaultHttp2GoAwayFrame(
                                                    io.netty.handler.codec.http2.Http2Error
                                                            .NO_ERROR));
                        });
        HttpTransport t = transport();
        assertEquals(200, t.execute(request(f, true, "/one", new byte[0])).status());
        Thread.sleep(100);
        assertEquals(200, t.execute(request(f, true, "/two", new byte[0])).status());
        assertEquals(2, f.connections.get());
    }

    @Test
    public void resetOnlyFailsItsOwnStreamAndConnectionCanStillBeUsed() throws Exception {
        Http2Fixture f =
                origin(
                        true,
                        (ctx, request) -> {
                            if (request.uri().equals("/reset")) ctx.close();
                            else Http2Fixture.reply(ctx, "alive".getBytes());
                        });
        HttpTransport t = transport();
        try {
            t.execute(request(f, true, "/reset", new byte[0]));
            fail("Stream reset ignored");
        } catch (IOException expected) {
        }
        assertEquals(
                "alive", new String(t.execute(request(f, true, "/alive", new byte[0])).body()));
        assertEquals(1, f.connections.get());
    }

    @Test
    public void failedIpv6AddressFallsBackBeforeSendingTheRequest() throws Exception {
        InetAddress ipv6 = InetAddress.getByName("::1");
        InetAddress ipv4 = InetAddress.getByName("127.0.0.1");
        SSLContext server = ca.context("localhost");
        for (int attempt = 1; ; attempt++) {
            try (Http2Fixture origin =
                            new Http2Fixture(
                                    server,
                                    (ctx, request) -> Http2Fixture.reply(ctx, "once".getBytes()));
                    Socket reservation = new Socket()) {
                // An ephemeral IPv4 port can already have an unrelated listener on ::1.
                // Bind without listening so the IPv6 connection is refused throughout the test.
                try {
                    reservation.bind(new InetSocketAddress(ipv6, origin.port()));
                } catch (BindException occupied) {
                    if (attempt >= 5) throw occupied;
                    continue;
                }
                try (HttpTransport transport =
                        new HttpTransport(trusted, host -> new InetAddress[] {ipv6, ipv4})) {
                    Request post = request(origin, true, "/once", new byte[] {1, 2, 3});
                    assertArrayEquals("once".getBytes(), transport.execute(post).body());
                    assertEquals(1, origin.connections.get());
                    assertEquals(1, origin.requests.size());
                    return;
                }
            }
        }
    }

    private static SSLContext compatibilityContext(TrustManager[] trust) throws Exception {
        SSLContext context =
                SSLContext.getInstance(
                        "TLS",
                        new org.bouncycastle.jsse.provider.BouncyCastleJsseProvider(
                                new org.bouncycastle.jce.provider.BouncyCastleProvider()));
        context.init(null, trust, null);
        return context;
    }

    @Test
    public void compatibilityTlsRejectsUntrustedIssuer() throws Exception {
        TrustManagerFactory system =
                TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        system.init((KeyStore) null);
        assertRejectedBeforeRequest(system.getTrustManagers(), "localhost");
    }

    @Test
    public void compatibilityTlsRejectsWrongHostForTrustedIssuer() throws Exception {
        assertRejectedBeforeRequest(fixtureTrust, "127.0.0.1");
    }

    private void assertRejectedBeforeRequest(TrustManager[] trust, String host) throws Exception {
        Http2Fixture f = origin(true, (ctx, request) -> Http2Fixture.reply(ctx, new byte[0]));
        Request request =
                new Request(
                        "GET",
                        uri("https://" + host + ":" + f.port() + "/"),
                        List.of(),
                        new byte[0],
                        Protocol.HTTP_2);
        try (HttpTransport transport = new HttpTransport(compatibilityContext(trust))) {
            IOException error = assertThrows(IOException.class, () -> transport.execute(request));
            Throwable cause = error;
            while (cause.getCause() != null
                    && !(cause instanceof java.security.cert.CertificateException))
                cause = cause.getCause();
            assertTrue(error.toString(), cause instanceof java.security.cert.CertificateException);
            assertTrue(f.requests.isEmpty());
        }
    }

    @Test
    public void compatibilityTlsProviderNegotiatesRealHttp2() throws Exception {
        SSLContext compatibility = compatibilityContext(fixtureTrust);
        Http2Fixture f =
                origin(true, (ctx, request) -> Http2Fixture.reply(ctx, "compatibility".getBytes()));
        try (HttpTransport t = new HttpTransport(compatibility)) {
            Response response = t.execute(request(f, true, "/", new byte[0]));
            assertEquals(Protocol.HTTP_2, response.protocol());
            assertEquals("compatibility", new String(response.body()));
        }
    }

    @Test
    public void closingTransportDrainsRequestsAlreadySentAndRejectsNewRequests() throws Exception {
        CountDownLatch received = new CountDownLatch(1), release = new CountDownLatch(1);
        Http2Fixture f =
                origin(
                        true,
                        (ctx, request) -> {
                            received.countDown();
                            CompletableFuture.runAsync(
                                    () -> {
                                        try {
                                            release.await(3, TimeUnit.SECONDS);
                                            ctx.executor()
                                                    .execute(
                                                            () ->
                                                                    Http2Fixture.reply(
                                                                            ctx,
                                                                            "kept".getBytes()));
                                        } catch (Exception ignored) {
                                        }
                                    });
                        });
        HttpTransport t = transport();
        CompletableFuture<Response> running =
                CompletableFuture.supplyAsync(
                        () -> {
                            try {
                                return t.execute(request(f, true, "/late", new byte[0]));
                            } catch (Exception e) {
                                throw new CompletionException(e);
                            }
                        });
        assertTrue(received.await(3, TimeUnit.SECONDS));
        t.close();
        release.countDown();
        assertEquals("kept", new String(running.get(3, TimeUnit.SECONDS).body()));
        try {
            t.execute(request(f, true, "/new", new byte[0]));
            fail("Closed transport accepted a new request");
        } catch (IOException expected) {
        }
    }

    @Test
    public void onlyExplicitlyUnprocessedStreamsAreRetriedOnce() throws Exception {
        java.util.concurrent.atomic.AtomicInteger received =
                new java.util.concurrent.atomic.AtomicInteger();
        Http2Fixture f =
                origin(
                        true,
                        (ctx, request) -> {
                            if (received.incrementAndGet() == 1)
                                ctx.writeAndFlush(
                                        new io.netty.handler.codec.http2.DefaultHttp2ResetFrame(
                                                io.netty.handler.codec.http2.Http2Error
                                                        .REFUSED_STREAM));
                            else Http2Fixture.reply(ctx, "retried safely".getBytes());
                        });
        assertEquals(
                "retried safely",
                new String(
                        transport()
                                .execute(request(f, true, "/post", new byte[] {1, 2, 3}))
                                .body()));
        assertEquals(2, received.get());
    }

    @Test
    public void compatibilityTlsServerAlsoNegotiatesActualHttp2() throws Exception {
        io.netty.handler.ssl.util.SelfSignedCertificate certificate =
                new io.netty.handler.ssl.util.SelfSignedCertificate("localhost");
        try {
            KeyStore keys = KeyStore.getInstance(KeyStore.getDefaultType());
            keys.load(null);
            char[] password = "fixture".toCharArray();
            keys.setKeyEntry(
                    "server",
                    certificate.key(),
                    password,
                    new java.security.cert.Certificate[] {certificate.cert()});
            KeyManagerFactory managers =
                    KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            managers.init(keys, password);
            SSLContext server =
                    SSLContext.getInstance(
                            "TLS",
                            new org.bouncycastle.jsse.provider.BouncyCastleJsseProvider(
                                    new org.bouncycastle.jce.provider.BouncyCastleProvider()));
            server.init(managers.getKeyManagers(), null, null);
            KeyStore roots = KeyStore.getInstance(KeyStore.getDefaultType());
            roots.load(null);
            roots.setCertificateEntry("fixture", certificate.cert());
            TrustManagerFactory trust =
                    TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trust.init(roots);
            try (Http2Fixture f =
                            new Http2Fixture(
                                    server,
                                    (ctx, request) ->
                                            Http2Fixture.reply(
                                                    ctx, "compatibility server".getBytes()));
                    HttpTransport t =
                            new HttpTransport(TlsSupport.context(null, trust.getTrustManagers()))) {
                Response response = t.execute(request(f, true, "/", new byte[0]));
                assertEquals(Protocol.HTTP_2, response.protocol());
                assertEquals("compatibility server", new String(response.body()));
            }
        } finally {
            certificate.delete();
        }
    }

    @Test
    public void downstreamProxyServerKeepsHttp2TrailersOnTheWire() throws Exception {
        try (ProxyServer server =
                new ProxyServer(
                        ca,
                        (request, delivery) ->
                                delivery.send(
                                        new Response(
                                                200,
                                                "",
                                                List.of(new Header("content-type", "text/plain")),
                                                "trailer body".getBytes(),
                                                Protocol.HTTP_2,
                                                List.of(new Header("x-proxy-trailer", "kept")))),
                        error -> {})) {
            server.start(0);
            Response response =
                    transport()
                            .execute(
                                    new Request(
                                            "GET",
                                            uri("http://127.0.0.1:" + server.port() + "/"),
                                            List.of(),
                                            new byte[0],
                                            Protocol.HTTP_2));
            assertEquals("kept", header(response.trailers(), "x-proxy-trailer"));
        }
    }

    @Test
    public void streamingBackpressureIsBoundedPerHttp2StreamAndDoesNotBlockOthers()
            throws Exception {
        byte[] body = new byte[2 * 1024 * 1024];
        new Random(31).nextBytes(body);
        Http2Fixture fixture =
                origin(
                        true,
                        (ctx, request) ->
                                Http2Fixture.reply(
                                        ctx,
                                        request.uri().equals("/slow")
                                                ? body
                                                : "other-stream"
                                                        .getBytes(StandardCharsets.US_ASCII)));
        HttpTransport transport = transport();
        CompletableFuture<Void> writes = new CompletableFuture<>();
        java.util.concurrent.atomic.AtomicInteger received =
                new java.util.concurrent.atomic.AtomicInteger();
        HttpTransport.ResponseStream sink =
                new HttpTransport.ResponseStream() {
                    boolean started;

                    public boolean started() {
                        return started;
                    }

                    public CompletableFuture<Void> start(Response head) {
                        started = true;
                        return CompletableFuture.completedFuture(null);
                    }

                    public CompletableFuture<Void> content(
                            byte[] bytes, List<Header> trailers, boolean last) {
                        received.addAndGet(bytes.length);
                        return writes;
                    }
                };
        Request slow = request(fixture, true, "/slow", new byte[0]);
        CompletableFuture<Response> running =
                CompletableFuture.supplyAsync(
                        () -> {
                            try {
                                return transport.executeStreaming(slow, false, sink);
                            } catch (IOException e) {
                                throw new CompletionException(e);
                            }
                        });
        try {
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (received.get() < 64 * 1024 && System.nanoTime() < end) Thread.sleep(10);
            assertTrue("No streamed data", received.get() >= 64 * 1024);
            Thread.sleep(150);
            assertTrue("Read-ahead: " + received.get(), received.get() < 512 * 1024);
            assertFalse(running.isDone());
            Request other = request(fixture, true, "/other", new byte[0]);
            CompletableFuture<Response> independent =
                    CompletableFuture.supplyAsync(
                            () -> {
                                try {
                                    return transport.execute(other);
                                } catch (IOException e) {
                                    throw new CompletionException(e);
                                }
                            });
            assertEquals(
                    "other-stream",
                    new String(
                            independent.get(5, TimeUnit.SECONDS).body(),
                            StandardCharsets.US_ASCII));
            assertFalse(running.isDone());
            writes.complete(null);
            Response saved = running.get(6, TimeUnit.SECONDS);
            assertArrayEquals(body, saved.body());
            assertEquals("kept", header(saved.trailers(), "x-checksum"));
            assertEquals(1, fixture.connections.get());
        } finally {
            writes.complete(null);
        }
    }
}

package io.frankheat.gingersnap;

import org.junit.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.security.cert.*;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.*;

/** Actual socket tests: no mocked transport or permissive TLS verifier. */
public class ProxyEngineTest {
    private static CertificateAuthority ca;
    private static SSLSocketFactory trusted;
    private static SSLContext trustedContext;
    private final List<ProxyEngine> engines = new ArrayList<>();
    private final List<ServerSocket> servers = new ArrayList<>();
    private final ExecutorService clients = Executors.newCachedThreadPool();
    private final BlockingQueue<Exchange> events = new LinkedBlockingQueue<>();
    private final BlockingQueue<String> errors = new LinkedBlockingQueue<>();

    @BeforeClass
    public static void certificates() throws Exception {
        ca = new CertificateAuthority(Files.createTempDirectory("gingersnap-test-ca").toFile());
        KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
        store.load(null);
        store.setCertificateEntry(
                "gingersnap",
                CertificateFactory.getInstance("X.509")
                        .generateCertificate(new ByteArrayInputStream(ca.encoded())));
        TrustManagerFactory managers =
                TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        managers.init(store);
        SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(null, managers.getTrustManagers(), null);
        trusted = tls.getSocketFactory();
        trustedContext = tls;
    }

    @After
    public void cleanup() throws Exception {
        for (ProxyEngine engine : engines) engine.close();
        for (ServerSocket server : servers) server.close();
        clients.shutdownNow();
    }

    private ProxyEngine proxy(HttpTransport transport) throws Exception {
        ProxyEngine engine =
                new ProxyEngine(
                        ca,
                        new Listener() {
                            public void exchange(Exchange x) {
                                events.add(x);
                            }

                            public void changed() {}

                            public void error(String e) {
                                errors.add(e);
                            }
                        },
                        transport);
        engines.add(engine);
        engine.start(0);
        return engine;
    }

    private ServerSocket upstream(boolean tls) throws Exception {
        ServerSocket server =
                tls
                        ? ca.context("localhost")
                                .getServerSocketFactory()
                                .createServerSocket(0, 10, InetAddress.getLoopbackAddress())
                        : new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
        servers.add(server);
        return server;
    }

    private Future<Request> respond(ServerSocket server, String body) {
        return clients.submit(
                () -> {
                    try (Socket socket = server.accept()) {
                        socket.setSoTimeout(5000);
                        InputStream in = new BufferedInputStream(socket.getInputStream());
                        Head head = readHead(in);
                        Request request = request(head, readBody(in, head.headers(), false), null);
                        writeResponse(
                                socket.getOutputStream(),
                                new Response(
                                        200,
                                        "OK",
                                        List.of(
                                                new Header("Content-Type", "text/plain"),
                                                new Header("Set-Cookie", "a=1"),
                                                new Header("Set-Cookie", "b=2")),
                                        body.getBytes(StandardCharsets.UTF_8)),
                                false);
                        return request;
                    }
                });
    }

    private String fetch(ProxyEngine proxy, String url, boolean tls) throws Exception {
        try (Socket tcp = new Socket("127.0.0.1", proxy.port())) {
            tcp.setSoTimeout(8000);
            Socket socket = tcp;
            URI uri = uri(url);
            if (tls) {
                tcp.getOutputStream()
                        .write(
                                ("CONNECT "
                                                + host(uri)
                                                + " HTTP/1.1\r\nHost: "
                                                + host(uri)
                                                + "\r\n\r\n")
                                        .getBytes(StandardCharsets.US_ASCII));
                tcp.getOutputStream().flush();
                assertTrue(readHead(tcp.getInputStream()).line().contains("200"));
                SSLSocket ssl =
                        (SSLSocket) trusted.createSocket(tcp, uri.getHost(), uri.getPort(), false);
                SSLParameters p = ssl.getSSLParameters();
                p.setEndpointIdentificationAlgorithm("HTTPS");
                ssl.setSSLParameters(p);
                ssl.startHandshake();
                socket = ssl;
            }
            try (Socket stream = socket) {
                stream.getOutputStream()
                        .write(
                                ("GET "
                                                + (tls ? target(uri) : url)
                                                + " HTTP/1.1\r\nHost: "
                                                + host(uri)
                                                + "\r\nConnection: close\r\n\r\n")
                                        .getBytes(StandardCharsets.US_ASCII));
                stream.getOutputStream().flush();
                return new String(stream.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            }
        }
    }

    @Test
    public void interceptionNumbersStayStableAfterForwardingAndAnEmptyQueue() throws Exception {
        ProxyEngine engine = proxy(new HttpTransport());
        engine.setIntercept(true);
        ServerSocket origin = upstream(false);
        String base = "http://localhost:" + origin.getLocalPort();
        Future<String> first = clients.submit(() -> fetch(engine, base + "/first", false));
        assertEquals(1, waitPending(engine).number());
        Future<String> second = clients.submit(() -> fetch(engine, base + "/second", false));
        awaitPendingCount(engine, 2);
        Future<String> third = clients.submit(() -> fetch(engine, base + "/third", false));
        awaitPendingCount(engine, 3);
        Pending middle = engine.pending().get(1);
        assertEquals(2, middle.number());
        Future<Request> delivered = respond(origin, "forwarded");
        assertTrue(engine.decide(middle.key(), middle.exchange().request()));
        assertTrue(second.get(5, TimeUnit.SECONDS).endsWith("forwarded"));
        delivered.get(5, TimeUnit.SECONDS);
        awaitPendingCount(engine, 2);
        assertEquals(List.of(1L, 3L), engine.pending().stream().map(Pending::number).toList());
        Future<String> fourth = clients.submit(() -> fetch(engine, base + "/fourth", false));
        awaitPendingCount(engine, 3);
        assertEquals(List.of(1L, 3L, 4L), engine.pending().stream().map(Pending::number).toList());
        for (Pending item : engine.pending()) engine.decide(item.key(), null);
        first.get(5, TimeUnit.SECONDS);
        third.get(5, TimeUnit.SECONDS);
        fourth.get(5, TimeUnit.SECONDS);
        awaitPendingCount(engine, 0);
        engine.setIntercept(false);
        engine.setIntercept(true);
        Future<String> fifth = clients.submit(() -> fetch(engine, base + "/fifth", false));
        Pending next = waitPending(engine);
        assertEquals(5, next.number());
        engine.decide(next.key(), null);
        fifth.get(5, TimeUnit.SECONDS);
    }

    private void awaitPendingCount(ProxyEngine engine, int size) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < end) {
            if (engine.pending().size() == size) return;
            Thread.sleep(10);
        }
        assertEquals(size, engine.pending().size());
    }

    private Pending waitPending(ProxyEngine engine) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < end) {
            if (!engine.pending().isEmpty()) return engine.pending().get(0);
            Thread.sleep(10);
        }
        fail("Nessuna richiesta intercettata. Errori: " + errors);
        return null;
    }

    @Test
    public void responseOnlyInterceptionPausesBeforeHeadersAndDeliversEdits() throws Exception {
        ServerSocket origin = upstream(false);
        Future<Request> seen = respond(origin, "original response");
        ProxyEngine engine = proxy(new HttpTransport());
        engine.setInterceptionPolicy(new InterceptPolicy(false, true, ""));
        engine.setIntercept(true);
        try (Socket client = new Socket("127.0.0.1", engine.port())) {
            client.setSoTimeout(250);
            String url = "http://localhost:" + origin.getLocalPort() + "/response";
            client.getOutputStream()
                    .write(
                            ("GET " + url + " HTTP/1.1\r\nHost: localhost\r\n\r\n")
                                    .getBytes(StandardCharsets.US_ASCII));
            Pending pending = waitPending(engine);
            assertTrue(pending.responseStage());
            assertEquals("/response", target(seen.get(5, TimeUnit.SECONDS).uri()));
            try {
                client.getInputStream().read();
                fail("Response headers must not reach the browser before Forward");
            } catch (SocketTimeoutException expected) {
            }
            String raw =
                    ResponseDraft.display(
                            pending.exchange().response(), HttpMessageDocument.Mode.RAW);
            Response edited =
                    ResponseDraft.resolve(
                            pending.exchange().response(),
                            raw.replace("200 OK", "201 Created")
                                    .replace("original response", "changed response"),
                            HttpMessageDocument.Mode.RAW,
                            false);
            assertTrue(engine.decideResponse(pending.key(), edited));
            client.setSoTimeout(5000);
            String wire =
                    new String(client.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(wire, wire.startsWith("HTTP/1.1 201 Created"));
            assertTrue(wire, wire.endsWith("changed response"));
            assertTrue(engine.pending().isEmpty());
            assertTrue(
                    events.stream()
                            .anyMatch(
                                    e ->
                                            e.id().equals(pending.exchange().id())
                                                    && e.state().equals("Completed")
                                                    && e.response().status() == 201));
        }
    }

    @Test
    public void requestAndResponseStagesShareAnExchangeButHaveDifferentQueueKeys()
            throws Exception {
        ServerSocket origin = upstream(false);
        respond(origin, "both stages");
        ProxyEngine engine = proxy(new HttpTransport());
        engine.setInterceptionPolicy(new InterceptPolicy(true, true, ""));
        engine.setIntercept(true);
        Future<String> client =
                clients.submit(
                        () ->
                                fetch(
                                        engine,
                                        "http://localhost:" + origin.getLocalPort() + "/both",
                                        false));
        Pending request = waitPending(engine);
        assertFalse(request.responseStage());
        engine.decide(request.key(), request.exchange().request());
        Pending response = null;
        for (int i = 0; i < 300; i++) {
            response =
                    engine.pending().stream()
                            .filter(Pending::responseStage)
                            .findFirst()
                            .orElse(null);
            if (response != null) break;
            Thread.sleep(10);
        }
        assertNotNull(response);
        assertEquals(request.exchange().id(), response.exchange().id());
        assertNotEquals(request.key(), response.key());
        assertFalse(engine.decide(response.key(), request.exchange().request()));
        engine.setIntercept(false);
        assertTrue(client.get(5, TimeUnit.SECONDS).endsWith("both stages"));
        assertTrue(engine.pending().isEmpty());
    }

    @Test
    public void disablingResponsePolicyReleasesOriginalAndDroppingKeepsCapture() throws Exception {
        ServerSocket origin = upstream(false);
        respond(origin, "untouched");
        ProxyEngine engine = proxy(new HttpTransport());
        engine.setInterceptionPolicy(new InterceptPolicy(false, true, ""));
        engine.setIntercept(true);
        Future<String> first =
                clients.submit(
                        () ->
                                fetch(
                                        engine,
                                        "http://localhost:" + origin.getLocalPort() + "/release",
                                        false));
        assertTrue(waitPending(engine).responseStage());
        engine.setInterceptionPolicy(InterceptPolicy.defaults());
        assertTrue(first.get(5, TimeUnit.SECONDS).endsWith("untouched"));
        respond(origin, "dropped upstream body");
        engine.setInterceptionPolicy(new InterceptPolicy(false, true, ""));
        Future<String> second =
                clients.submit(
                        () ->
                                fetch(
                                        engine,
                                        "http://localhost:"
                                                + origin.getLocalPort()
                                                + "/drop-response",
                                        false));
        Pending waiting = waitPending(engine);
        assertTrue(waiting.responseStage());
        assertTrue(engine.decideResponse(waiting.key(), null));
        assertTrue(second.get(5, TimeUnit.SECONDS).contains("Response dropped by Gingersnap"));
        assertTrue(
                events.stream()
                        .anyMatch(
                                e ->
                                        e.id().equals(waiting.exchange().id())
                                                && e.state().equals("Dropped")
                                                && new String(
                                                                e.response().body(),
                                                                StandardCharsets.UTF_8)
                                                        .equals("dropped upstream body")));
    }

    @Test
    public void disconnectingAResponsePendingClientReleasesTheQueueAndKeepsBody() throws Exception {
        ServerSocket origin = upstream(false);
        respond(origin, "captured before disconnect");
        ProxyEngine engine = proxy(new HttpTransport());
        engine.setInterceptionPolicy(new InterceptPolicy(false, true, ""));
        engine.setIntercept(true);
        Socket client = new Socket("127.0.0.1", engine.port());
        String url = "http://localhost:" + origin.getLocalPort() + "/disconnect-response";
        client.getOutputStream()
                .write(
                        ("GET " + url + " HTTP/1.1\r\nHost: localhost\r\n\r\n")
                                .getBytes(StandardCharsets.US_ASCII));
        Pending pending = waitPending(engine);
        assertTrue(pending.responseStage());
        client.setSoLinger(true, 0);
        client.close();
        for (int i = 0; i < 100 && !engine.pending().isEmpty(); i++) Thread.sleep(20);
        assertTrue(engine.pending().isEmpty());
        assertTrue(pending.responseDecision().isDone());
        for (int i = 0;
                i < 100
                        && !events.stream()
                                .anyMatch(
                                        e ->
                                                e.id().equals(pending.exchange().id())
                                                        && e.state().equals("Client disconnected"));
                i++) Thread.sleep(10);
        assertTrue(
                events.stream()
                        .anyMatch(
                                e ->
                                        e.id().equals(pending.exchange().id())
                                                && e.response() != null
                                                && e.state().equals("Client disconnected")));
    }

    @Test
    public void responseBufferExhaustionKeepsCaptureAndForwardReleasesBudget() throws Exception {
        ServerSocket origin = upstream(false);
        ProxyEngine engine = proxy(new HttpTransport());
        engine.setInterceptionPolicy(new InterceptPolicy(false, true, ""));
        engine.setIntercept(true);
        var field = ProxyEngine.class.getDeclaredField("responseBufferBytes");
        field.setAccessible(true);
        Semaphore budget = (Semaphore) field.get(engine);
        int capacity = budget.drainPermits();
        respond(origin, "retained on failure");
        String failed = fetch(engine, "http://localhost:" + origin.getLocalPort() + "/full", false);
        assertTrue(failed, failed.contains("Response interception buffer is full"));
        assertTrue(engine.pending().isEmpty());
        assertTrue(
                events.stream()
                        .anyMatch(
                                e ->
                                        e.state().equals("Error")
                                                && e.response() != null
                                                && new String(
                                                                e.response().body(),
                                                                StandardCharsets.UTF_8)
                                                        .equals("retained on failure")));
        budget.release(capacity);
        respond(origin, "after release");
        Future<String> client =
                clients.submit(
                        () ->
                                fetch(
                                        engine,
                                        "http://localhost:" + origin.getLocalPort() + "/available",
                                        false));
        Pending waiting = waitPending(engine);
        assertEquals(capacity - "after release".length(), budget.availablePermits());
        engine.decideResponse(waiting.key(), waiting.exchange().response());
        assertTrue(client.get(5, TimeUnit.SECONDS).endsWith("after release"));
        assertEquals(capacity, budget.availablePermits());
    }

    @Test
    public void matchReplaceRunsBeforeBothInterceptStagesAndManualForwardDoesNotReapply()
            throws Exception {
        var requestRule =
                MatchReplaceTest.rule(
                        MatchReplace.Operation.SET_HEADER,
                        MatchReplace.Location.HEADERS,
                        MatchReplace.Field.VALUE,
                        "X-Test",
                        "",
                        "automatic");
        var responseRule =
                MatchReplaceTest.rule(
                        MatchReplace.Operation.REPLACE,
                        MatchReplace.Location.BODY,
                        MatchReplace.Field.VALUE,
                        "",
                        "upstream",
                        "automatic");
        ProxyEngine engine = proxy(new HttpTransport());
        engine.setMatchReplace(MatchReplaceTest.rules(requestRule, responseRule));
        engine.setInterceptionPolicy(new InterceptPolicy(true, true, ""));
        engine.setIntercept(true);
        ServerSocket origin = upstream(false);
        Future<Request> seen = respond(origin, "upstream");
        Future<String> client =
                clients.submit(
                        () ->
                                fetch(
                                        engine,
                                        "http://localhost:" + origin.getLocalPort() + "/rules",
                                        false));
        Pending request = waitPending(engine);
        assertEquals("automatic", header(request.exchange().request().headers(), "X-Test"));
        assertNotNull(request.exchange().originalRequest());
        assertEquals("", header(request.exchange().originalRequest().headers(), "X-Test"));
        Request current = request.exchange().request();
        List<Header> headers = new ArrayList<>(current.headers());
        headers.removeIf(h -> h.name().equalsIgnoreCase("X-Test"));
        headers.add(new Header("X-Test", "manual"));
        engine.decide(
                request.key(),
                new Request(
                        current.method(),
                        current.uri(),
                        headers,
                        current.content(),
                        current.protocol(),
                        current.trailers()));
        assertEquals("manual", header(seen.get(5, TimeUnit.SECONDS).headers(), "X-Test"));
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        Pending reply = null;
        while (System.nanoTime() < until) {
            reply =
                    engine.pending().stream()
                            .filter(Pending::responseStage)
                            .findFirst()
                            .orElse(null);
            if (reply != null) break;
            Thread.sleep(10);
        }
        assertNotNull(reply);
        assertEquals(
                "automatic",
                new String(reply.exchange().response().body(), StandardCharsets.UTF_8));
        assertEquals(
                "upstream",
                new String(reply.exchange().originalResponse().body(), StandardCharsets.UTF_8));
        assertNotNull(reply.exchange().originalRequest());
        engine.decideResponse(reply.key(), reply.exchange().response());
        assertTrue(client.get(5, TimeUnit.SECONDS).endsWith("automatic"));
        assertTrue(
                events.stream()
                        .anyMatch(
                                e ->
                                        e.state().equals("Completed")
                                                && e.originalRequest() != null
                                                && e.originalResponse() != null));
    }

    @Test
    public void matchReplaceTransformsStreamingProxyAndRepeaterWithoutChangingDraft()
            throws Exception {
        ProxyEngine engine = proxy(new HttpTransport());
        engine.setMatchReplace(
                MatchReplaceTest.rules(
                        MatchReplaceTest.rule(
                                MatchReplace.Operation.REPLACE,
                                MatchReplace.Location.BODY,
                                MatchReplace.Field.VALUE,
                                "",
                                "upstream",
                                "changed")));
        ServerSocket origin = upstream(false);
        respond(origin, "upstream");
        assertTrue(
                fetch(engine, "http://localhost:" + origin.getLocalPort() + "/stream", false)
                        .endsWith("changed"));
        assertNotNull(terminal("Completed").originalResponse());
        respond(origin, "upstream");
        Request original =
                new Request(
                        "POST",
                        URI.create("http://localhost:" + origin.getLocalPort() + "/replay"),
                        List.of(new Header("Content-Type", "text/plain")),
                        "upstream".getBytes(StandardCharsets.UTF_8));
        Exchange replay = engine.replay(original);
        assertEquals("changed", new String(replay.request().body(), StandardCharsets.UTF_8));
        assertEquals("changed", new String(replay.response().body(), StandardCharsets.UTF_8));
        assertNotNull(replay.originalRequest());
        assertNotNull(replay.originalResponse());
        assertEquals("upstream", new String(original.body(), StandardCharsets.UTF_8));
    }

    private int freePort() throws Exception {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            return socket.getLocalPort();
        }
    }

    @Test
    public void closingConnectBeforeClientHelloIsNotAnError() throws Exception {
        ProxyEngine engine = proxy(new HttpTransport());
        try (Socket client = new Socket("127.0.0.1", engine.port())) {
            client.setSoTimeout(3000);
            client.getOutputStream()
                    .write(
                            "CONNECT localhost:443 HTTP/1.1\r\nHost: localhost:443\r\n\r\n"
                                    .getBytes(StandardCharsets.US_ASCII));
            assertTrue(readHead(client.getInputStream()).line().contains("200"));
        }
        assertNull(errors.poll(500, TimeUnit.MILLISECONDS));
    }

    @Test
    public void connectAndClientHelloInOneWriteStillReceiveATlsServerHello() throws Exception {
        ProxyEngine engine = proxy(new HttpTransport());
        SSLEngine client = trustedContext.createSSLEngine("localhost", 443);
        TlsSupport.configure(client, true, "http/1.1");
        client.beginHandshake();
        java.nio.ByteBuffer hello =
                java.nio.ByteBuffer.allocate(client.getSession().getPacketBufferSize());
        client.wrap(java.nio.ByteBuffer.allocate(0), hello);
        hello.flip();
        assertTrue(hello.hasRemaining());
        ByteArrayOutputStream packet = new ByteArrayOutputStream();
        packet.write(
                "CONNECT localhost:443 HTTP/1.1\r\nHost: localhost:443\r\n\r\n"
                        .getBytes(StandardCharsets.US_ASCII));
        byte[] bytes = new byte[hello.remaining()];
        hello.get(bytes);
        packet.write(bytes);
        try (Socket socket = new Socket("127.0.0.1", engine.port())) {
            socket.setSoTimeout(2000);
            socket.getOutputStream().write(packet.toByteArray());
            assertTrue(readHead(socket.getInputStream()).line().contains("200"));
            assertEquals("TLS handshake record", 22, socket.getInputStream().read());
        } finally {
            client.closeOutbound();
        }
    }

    @Test
    public void closingDuringHandshakeAfterTlsBytesIsNormalCancellation() throws Exception {
        ProxyEngine engine = proxy(new HttpTransport());
        try (Socket client = new Socket("127.0.0.1", engine.port())) {
            client.setSoTimeout(3000);
            client.getOutputStream()
                    .write(
                            "CONNECT localhost:443 HTTP/1.1\r\nHost: localhost:443\r\n\r\n"
                                    .getBytes(StandardCharsets.US_ASCII));
            assertTrue(readHead(client.getInputStream()).line().contains("200"));
            client.getOutputStream().write(new byte[] {22, 3, 3, 0, 100, 1});
        }
        assertNull(errors.poll(500, TimeUnit.MILLISECONDS));
    }

    @Test
    public void stoppingDuringHandshakeDoesNotReportAClientFailure() throws Exception {
        ProxyEngine engine = proxy(new HttpTransport());
        try (Socket client = new Socket("127.0.0.1", engine.port())) {
            client.setSoTimeout(3000);
            client.getOutputStream()
                    .write(
                            "CONNECT localhost:443 HTTP/1.1\r\nHost: localhost:443\r\n\r\n"
                                    .getBytes(StandardCharsets.US_ASCII));
            assertTrue(readHead(client.getInputStream()).line().contains("200"));
            client.getOutputStream().write(new byte[] {22, 3, 3, 0, 100, 1});
            engine.stop();
            assertEquals(-1, client.getInputStream().read());
        }
        assertNull(errors.poll(500, TimeUnit.MILLISECONDS));
    }

    @Test
    public void malformedTlsReportsTheDestinationWithoutExposingPayload() throws Exception {
        ProxyEngine engine = proxy(new HttpTransport());
        try (Socket client = new Socket("127.0.0.1", engine.port())) {
            client.setSoTimeout(3000);
            client.getOutputStream()
                    .write(
                            "CONNECT localhost:443 HTTP/1.1\r\nHost: localhost:443\r\n\r\n"
                                    .getBytes(StandardCharsets.US_ASCII));
            assertTrue(readHead(client.getInputStream()).line().contains("200"));
            client.getOutputStream()
                    .write(
                            "NOT-TLS /private-token HTTP/1.1\r\n\r\n"
                                    .getBytes(StandardCharsets.US_ASCII));
            assertEquals(
                    "TLS handshake (localhost:443): Client sent non-TLS data",
                    errors.poll(3, TimeUnit.SECONDS));
        }
    }

    @Test
    public void clientRejectingTheProxyCaStillReportsATlsFailure() throws Exception {
        ProxyEngine engine = proxy(new HttpTransport());
        try (Socket client = new Socket("127.0.0.1", engine.port())) {
            client.setSoTimeout(3000);
            client.getOutputStream()
                    .write(
                            "CONNECT localhost:443 HTTP/1.1\r\nHost: localhost:443\r\n\r\n"
                                    .getBytes(StandardCharsets.US_ASCII));
            assertTrue(readHead(client.getInputStream()).line().contains("200"));
            try (SSLSocket tls =
                    (SSLSocket)
                            ((SSLSocketFactory) SSLSocketFactory.getDefault())
                                    .createSocket(client, "localhost", 443, false)) {
                try {
                    tls.startHandshake();
                    fail("The generated CA must not be trusted by default");
                } catch (SSLException expected) {
                }
            }
        }
        String error = errors.poll(3, TimeUnit.SECONDS);
        assertNotNull(error);
        assertTrue(error, error.startsWith("TLS handshake (localhost:443): "));
        assertFalse(error, error.endsWith("null"));
    }

    @Test
    public void nullTlsMessagesHaveUsefulFallbacks() {
        assertEquals(
                "Client closed the connection during TLS negotiation",
                ProxyServer.tlsFailure(new java.nio.channels.ClosedChannelException()));
        assertEquals(
                "SSLHandshakeException", ProxyServer.tlsFailure(new SSLHandshakeException(null)));
        assertEquals("Handshake cancelled", ProxyServer.tlsFailure(null));
    }

    @Test
    public void changingPortPreservesInterceptedConnectionsAndAcceptsNewRequests()
            throws Exception {
        ServerSocket origin = upstream(false);
        Future<Request> first = respond(origin, "old-connection");
        ProxyEngine engine = proxy(new HttpTransport());
        engine.setIntercept(true);
        int old = engine.port();
        String url = "http://localhost:" + origin.getLocalPort() + "/retained";
        Future<String> client = clients.submit(() -> fetch(engine, url, false));
        Pending pending = waitPending(engine);
        int next = freePort();
        engine.start(next);
        assertEquals(next, engine.port());
        assertTrue(engine.running());
        assertTrue(engine.intercepting());
        assertEquals(pending.exchange().id(), engine.pending().get(0).exchange().id());
        assertTrue(engine.decide(pending.exchange().id(), pending.exchange().request()));
        assertTrue(client.get(8, TimeUnit.SECONDS).endsWith("old-connection"));
        assertEquals("/retained", target(first.get().uri()));
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", old), 500);
            fail("Previous listener must stop accepting connections");
        } catch (IOException expected) {
        }
        engine.setIntercept(false);
        Future<Request> second = respond(origin, "new-connection");
        assertTrue(
                fetch(engine, "http://localhost:" + origin.getLocalPort() + "/new", false)
                        .endsWith("new-connection"));
        assertEquals("/new", target(second.get().uri()));
    }

    @Test
    public void occupiedPortLeavesTheOriginalProxyRunning() throws Exception {
        ProxyEngine engine = proxy(new HttpTransport());
        int original = engine.port();
        try (ServerSocket occupied = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            try {
                engine.start(occupied.getLocalPort());
                fail("Port already bound");
            } catch (IOException expected) {
            }
        }
        assertEquals(original, engine.port());
        assertTrue(engine.running());
        ServerSocket origin = upstream(false);
        Future<Request> received = respond(origin, "still-running");
        assertTrue(
                fetch(engine, "http://localhost:" + origin.getLocalPort() + "/", false)
                        .endsWith("still-running"));
        received.get();
    }

    @Test
    public void stoppingAlsoClosesConnectionsRetainedFromThePreviousPort() throws Exception {
        ProxyEngine engine = proxy(new HttpTransport());
        engine.setIntercept(true);
        try (Socket client = new Socket("127.0.0.1", engine.port())) {
            client.setSoTimeout(3000);
            client.getOutputStream()
                    .write(
                            "GET http://example.test/ HTTP/1.1\r\nHost: example.test\r\n\r\n"
                                    .getBytes(StandardCharsets.US_ASCII));
            Pending pending = waitPending(engine);
            engine.start(freePort());
            engine.stop();
            assertEquals(-1, client.getInputStream().read());
            assertTrue(pending.decision().isDone());
            assertFalse(engine.running());
        }
    }

    @Test
    public void httpRoundTripRecordsHistoryAndCookies() throws Exception {
        ServerSocket server = upstream(false);
        Future<Request> received = respond(server, "hello");
        ProxyEngine engine = proxy(new HttpTransport());
        String response =
                fetch(engine, "http://localhost:" + server.getLocalPort() + "/a%2Fb?q=%2B", false);
        assertTrue(response.endsWith("hello"));
        assertTrue(response.contains("Set-Cookie: a=1"));
        assertTrue(response.contains("Set-Cookie: b=2"));
        assertEquals("/a%2Fb?q=%2B", target(received.get(5, TimeUnit.SECONDS).uri()));
        assertEquals(200, terminal("Completed").response().status());
    }

    @Test
    public void interceptEditsBeforeUpstreamReceivesRequest() throws Exception {
        ServerSocket server = upstream(false);
        Future<Request> received = respond(server, "edited");
        ProxyEngine engine = proxy(new HttpTransport());
        engine.setIntercept(true);
        String base = "http://localhost:" + server.getLocalPort();
        Future<String> response = clients.submit(() -> fetch(engine, base + "/original", false));
        Pending pending = waitPending(engine);
        assertFalse(received.isDone());
        Request modified =
                edit(
                        base + "/changed",
                        "POST /changed HTTP/1.1\nHost: localhost\nContent-Type: text/plain\n\npayload");
        assertTrue(engine.decide(pending.exchange().id(), modified));
        assertTrue(response.get(5, TimeUnit.SECONDS).endsWith("edited"));
        Request actual = received.get(5, TimeUnit.SECONDS);
        assertEquals("POST", actual.method());
        assertEquals("/changed", target(actual.uri()));
        assertArrayEquals("payload".getBytes(), actual.body());
    }

    @Test
    public void droppingNeverContactsUpstream() throws Exception {
        ServerSocket server = upstream(false);
        server.setSoTimeout(300);
        ProxyEngine engine = proxy(new HttpTransport());
        engine.setIntercept(true);
        Future<String> response =
                clients.submit(
                        () ->
                                fetch(
                                        engine,
                                        "http://localhost:" + server.getLocalPort() + "/drop",
                                        false));
        Pending pending = waitPending(engine);
        engine.decide(pending.exchange().id(), null);
        assertTrue(response.get(5, TimeUnit.SECONDS).startsWith("HTTP/1.1 403"));
        try {
            server.accept();
            fail("La richiesta scartata ha contattato il server");
        } catch (SocketTimeoutException expected) {
        }
    }

    @Test
    public void disablingInterceptReleasesPendingOriginal() throws Exception {
        ServerSocket server = upstream(false);
        Future<Request> received = respond(server, "released");
        ProxyEngine engine = proxy(new HttpTransport());
        engine.setIntercept(true);
        Future<String> response =
                clients.submit(
                        () ->
                                fetch(
                                        engine,
                                        "http://localhost:" + server.getLocalPort() + "/original",
                                        false));
        waitPending(engine);
        engine.setIntercept(false);
        assertTrue(response.get(5, TimeUnit.SECONDS).endsWith("released"));
        assertEquals("/original", target(received.get().uri()));
    }

    @Test
    public void hostScopeDoesNotPauseUnmatchedRequests() throws Exception {
        ServerSocket server = upstream(false);
        respond(server, "scope");
        ProxyEngine engine = proxy(new HttpTransport());
        engine.setScope("example.org");
        engine.setIntercept(true);
        assertTrue(
                fetch(engine, "http://localhost:" + server.getLocalPort() + "/", false)
                        .endsWith("scope"));
        assertTrue(engine.pending().isEmpty());
    }

    @Test
    public void connectMitmAndVerifiedUpstreamTlsWork() throws Exception {
        ServerSocket server = upstream(true);
        Future<Request> request = respond(server, "secure");
        ProxyEngine engine = proxy(new HttpTransport(trustedContext));
        assertTrue(
                fetch(engine, "https://localhost:" + server.getLocalPort() + "/tls", true)
                        .endsWith("secure"));
        assertEquals("/tls", target(request.get(5, TimeUnit.SECONDS).uri()));
    }

    @Test
    public void untrustedUpstreamIsRejected() throws Exception {
        ServerSocket server = upstream(true);
        respond(server, "must-not-arrive");
        ProxyEngine engine = proxy(new HttpTransport());
        String response =
                fetch(engine, "https://localhost:" + server.getLocalPort() + "/tls", true);
        assertTrue(response.startsWith("HTTP/1.1 502"));
        assertFalse(response.endsWith("must-not-arrive"));
    }

    @Test
    public void hostnameMismatchIsRejectedEvenForTrustedCa() throws Exception {
        // Server's certificate is for localhost, client requests the IP address.
        ServerSocket server = upstream(true);
        respond(server, "must-not-arrive");
        ProxyEngine engine = proxy(new HttpTransport(trustedContext));
        Exchange result =
                engine.replay(
                        new Request(
                                "GET",
                                uri("https://127.0.0.1:" + server.getLocalPort() + "/"),
                                List.of(),
                                new byte[0]));
        assertEquals("Error", result.state());
        assertNull(result.response());
    }

    @Test
    public void repeaterBypassesInterceptionAndRecordsItsSource() throws Exception {
        ServerSocket server = upstream(false);
        respond(server, "repeated");
        ProxyEngine engine = proxy(new HttpTransport());
        engine.setIntercept(true);
        Exchange result =
                engine.replay(
                        new Request(
                                "GET",
                                uri("http://localhost:" + server.getLocalPort() + "/"),
                                List.of(),
                                new byte[0]));
        assertEquals("Repeater", result.source());
        assertEquals(200, result.response().status());
        assertTrue(engine.pending().isEmpty());
    }

    @Test
    public void stoppingClosesPendingConnectionsAndListener() throws Exception {
        ProxyEngine engine = proxy(new HttpTransport());
        engine.setIntercept(true);
        Future<?> client =
                clients.submit(
                        () -> {
                            try {
                                fetch(engine, "http://localhost:1/", false);
                            } catch (Exception ignored) {
                            }
                        });
        Pending pending = waitPending(engine);
        engine.stop();
        client.get(5, TimeUnit.SECONDS);
        assertFalse(engine.running());
        assertTrue(pending.decision().isDone());
    }

    private void responseSurvivesBrowserReset(boolean secure) throws Exception {
        ServerSocket server = upstream(secure);
        CountDownLatch received = new CountDownLatch(1), release = new CountDownLatch(1);
        byte[] body = new byte[256 * 1024];
        Arrays.fill(body, (byte) 'R');
        Future<?> upstream =
                clients.submit(
                        () -> {
                            try (Socket socket = server.accept()) {
                                socket.setSoTimeout(8000);
                                Head head = readHead(socket.getInputStream());
                                assertTrue(head.line().startsWith("GET /cancel"));
                                received.countDown();
                                assertTrue(release.await(8, TimeUnit.SECONDS));
                                writeResponse(
                                        socket.getOutputStream(),
                                        new Response(
                                                200,
                                                "OK",
                                                List.of(new Header("X-Captured", "yes")),
                                                body),
                                        false);
                            }
                            return null;
                        });
        ProxyEngine engine =
                proxy(secure ? new HttpTransport(trustedContext) : new HttpTransport());
        Socket tcp = new Socket("127.0.0.1", engine.port());
        tcp.setSoTimeout(8000);
        Socket browser = tcp;
        String url =
                (secure ? "https" : "http") + "://localhost:" + server.getLocalPort() + "/cancel";
        if (secure) {
            URI uri = uri(url);
            tcp.getOutputStream()
                    .write(
                            ("CONNECT "
                                            + host(uri)
                                            + " HTTP/1.1\r\nHost: "
                                            + host(uri)
                                            + "\r\n\r\n")
                                    .getBytes(StandardCharsets.US_ASCII));
            tcp.getOutputStream().flush();
            readHead(tcp.getInputStream());
            SSLSocket ssl =
                    (SSLSocket) trusted.createSocket(tcp, uri.getHost(), uri.getPort(), false);
            ssl.startHandshake();
            browser = ssl;
        }
        browser.getOutputStream()
                .write(
                        ("GET "
                                        + (secure ? "/cancel" : url)
                                        + " HTTP/1.1\r\nHost: localhost\r\n\r\n")
                                .getBytes(StandardCharsets.US_ASCII));
        browser.getOutputStream().flush();
        assertTrue(received.await(8, TimeUnit.SECONDS));
        // A deterministic client-side reset while the server response is still pending.
        tcp.setSoLinger(true, 0);
        tcp.close();
        release.countDown();
        upstream.get(8, TimeUnit.SECONDS);
        Exchange disconnected = null;
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (System.nanoTime() < end) {
            Exchange x = events.poll(100, TimeUnit.MILLISECONDS);
            if (x != null && x.state().equals("Client disconnected")) {
                disconnected = x;
                break;
            }
        }
        assertNotNull("Expected downstream delivery failure", disconnected);
        assertEquals(200, disconnected.response().status());
        assertEquals("yes", header(disconnected.response().headers(), "X-Captured"));
        assertArrayEquals(body, disconnected.response().body());
        assertTrue(disconnected.error().contains("Response captured"));
        final String id = disconnected.id();
        assertFalse(events.stream().anyMatch(x -> x.id().equals(id) && x.state().equals("Error")));
    }

    @Test
    public void httpResponseIsKeptWhenBrowserResetsConnection() throws Exception {
        responseSurvivesBrowserReset(false);
    }

    @Test
    public void httpsResponseIsKeptWhenBrowserResetsTlsConnection() throws Exception {
        responseSurvivesBrowserReset(true);
    }

    @Test
    public void refusalToConnectUpstreamRemainsAnErrorWithoutAResponse() throws Exception {
        ServerSocket unused = upstream(false);
        int port = unused.getLocalPort();
        unused.close();
        ProxyEngine engine = proxy(new HttpTransport());
        Exchange result =
                engine.replay(
                        new Request(
                                "GET",
                                uri("http://127.0.0.1:" + port + "/unavailable"),
                                List.of(),
                                new byte[0]));
        assertEquals("Error", result.state());
        assertNull(result.response());
        assertTrue(result.error().startsWith("Upstream request failed:"));
    }

    @Test
    public void droppedRequestIsNotChangedToErrorWhenBrowserHasGone() throws Exception {
        ProxyEngine engine = proxy(new HttpTransport());
        engine.setIntercept(true);
        Socket client = new Socket("127.0.0.1", engine.port());
        client.getOutputStream()
                .write(
                        "GET http://localhost:1/drop HTTP/1.1\r\nHost: localhost\r\n\r\n"
                                .getBytes(StandardCharsets.US_ASCII));
        client.getOutputStream().flush();
        Pending pending = waitPending(engine);
        client.setSoLinger(true, 0);
        client.close();
        engine.decide(pending.exchange().id(), null);
        Exchange terminal = null;
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < end) {
            Exchange x = events.poll(100, TimeUnit.MILLISECONDS);
            if (x != null && x.state().equals("Dropped") && !x.error().isEmpty()) {
                terminal = x;
                break;
            }
        }
        assertNotNull(terminal);
        assertEquals(403, terminal.response().status());
        assertTrue(terminal.error().contains("browser connection closed"));
    }

    @Test
    public void caIsStableAcrossReloads() throws Exception {
        File dir = Files.createTempDirectory("gingersnap-ca-reload").toFile();
        CertificateAuthority first = new CertificateAuthority(dir),
                second = new CertificateAuthority(dir);
        assertArrayEquals(first.encoded(), second.encoded());
        assertEquals(first.fingerprint(), second.fingerprint());
    }

    private Exchange terminal(String state) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        while (System.nanoTime() < end) {
            Exchange value = events.poll(100, TimeUnit.MILLISECONDS);
            if (value != null && value.state().equals(state)) return value;
        }
        throw new AssertionError("Missing " + state + " exchange");
    }

    private Socket browser(ProxyEngine engine, ServerSocket server, String method)
            throws Exception {
        Socket socket = new Socket("127.0.0.1", engine.port());
        socket.setSoTimeout(3000);
        socket.getOutputStream()
                .write(
                        (method
                                        + " http://127.0.0.1:"
                                        + server.getLocalPort()
                                        + "/stream HTTP/1.1\r\nHost: localhost\r\n\r\n")
                                .getBytes(StandardCharsets.US_ASCII));
        socket.getOutputStream().flush();
        return socket;
    }

    @Test
    public void headersAndFirstBytesReachBrowserBeforeOriginFinishes() throws Exception {
        ServerSocket server = upstream(false);
        ProxyEngine engine = proxy(new HttpTransport());
        CountDownLatch release = new CountDownLatch(1);
        Future<?> served =
                clients.submit(
                        () -> {
                            try (Socket socket = server.accept()) {
                                readHead(socket.getInputStream());
                                socket.getOutputStream()
                                        .write(
                                                "HTTP/1.1 200 OK\r\nContent-Length: 10\r\nContent-Type: text/plain\r\n\r\nfirst-"
                                                        .getBytes(StandardCharsets.US_ASCII));
                                socket.getOutputStream().flush();
                                assertTrue(release.await(6, TimeUnit.SECONDS));
                                socket.getOutputStream()
                                        .write("last".getBytes(StandardCharsets.US_ASCII));
                                socket.getOutputStream().flush();
                            }
                            return null;
                        });
        try (Socket socket = browser(engine, server, "GET")) {
            assertTrue(readHead(socket.getInputStream()).line().contains("200"));
            assertEquals(
                    "first-",
                    new String(socket.getInputStream().readNBytes(6), StandardCharsets.US_ASCII));
            assertFalse(events.stream().anyMatch(x -> x.state().equals("Completed")));
            release.countDown();
            assertEquals(
                    "last",
                    new String(socket.getInputStream().readAllBytes(), StandardCharsets.US_ASCII));
            assertArrayEquals(
                    "first-last".getBytes(StandardCharsets.US_ASCII),
                    terminal("Completed").response().body());
        } finally {
            release.countDown();
        }
        served.get(6, TimeUnit.SECONDS);
    }

    @Test
    public void chunkedResponseIsForwardedProgressivelyAndRetainsTrailers() throws Exception {
        ServerSocket server = upstream(false);
        ProxyEngine engine = proxy(new HttpTransport());
        CountDownLatch release = new CountDownLatch(1);
        Future<?> served =
                clients.submit(
                        () -> {
                            try (Socket socket = server.accept()) {
                                readHead(socket.getInputStream());
                                socket.getOutputStream()
                                        .write(
                                                "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nTrailer: X-Checksum\r\n\r\n3\r\nabc\r\n"
                                                        .getBytes(StandardCharsets.US_ASCII));
                                socket.getOutputStream().flush();
                                assertTrue(release.await(6, TimeUnit.SECONDS));
                                socket.getOutputStream()
                                        .write(
                                                "3\r\ndef\r\n0\r\nX-Checksum: kept\r\n\r\n"
                                                        .getBytes(StandardCharsets.US_ASCII));
                                socket.getOutputStream().flush();
                            }
                            return null;
                        });
        try (Socket socket = browser(engine, server, "GET")) {
            Head head = readHead(socket.getInputStream());
            assertEquals("chunked", head.get("Transfer-Encoding"));
            assertEquals("3", line(socket.getInputStream()));
            assertEquals(
                    "abc",
                    new String(socket.getInputStream().readNBytes(3), StandardCharsets.US_ASCII));
            assertEquals("", line(socket.getInputStream()));
            release.countDown();
            String rest =
                    new String(socket.getInputStream().readAllBytes(), StandardCharsets.US_ASCII);
            assertTrue(rest, rest.contains("def"));
            assertTrue(rest, rest.toLowerCase().contains("x-checksum: kept"));
            Response response = terminal("Completed").response();
            assertArrayEquals("abcdef".getBytes(StandardCharsets.US_ASCII), response.body());
            assertEquals("kept", header(response.trailers(), "X-Checksum"));
        } finally {
            release.countDown();
        }
        served.get(6, TimeUnit.SECONDS);
    }

    @Test
    public void browserResetAfterFirstChunkStillKeepsEntireResponse() throws Exception {
        ServerSocket server = upstream(false);
        ProxyEngine engine = proxy(new HttpTransport());
        CountDownLatch release = new CountDownLatch(1);
        byte[] body = new byte[256 * 1024];
        new Random(27).nextBytes(body);
        Future<?> served =
                clients.submit(
                        () -> {
                            try (Socket socket = server.accept()) {
                                readHead(socket.getInputStream());
                                socket.getOutputStream()
                                        .write(
                                                ("HTTP/1.1 200 OK\r\nContent-Length: "
                                                                + body.length
                                                                + "\r\n\r\n")
                                                        .getBytes(StandardCharsets.US_ASCII));
                                socket.getOutputStream().write(body, 0, 1024);
                                socket.getOutputStream().flush();
                                assertTrue(release.await(6, TimeUnit.SECONDS));
                                socket.getOutputStream().write(body, 1024, body.length - 1024);
                                socket.getOutputStream().flush();
                            }
                            return null;
                        });
        try (Socket socket = browser(engine, server, "GET")) {
            readHead(socket.getInputStream());
            assertArrayEquals(Arrays.copyOf(body, 1024), socket.getInputStream().readNBytes(1024));
            socket.setSoLinger(true, 0);
        } finally {
            release.countDown();
        }
        served.get(6, TimeUnit.SECONDS);
        Exchange saved = terminal("Client disconnected");
        assertArrayEquals(body, saved.response().body());
        assertEquals(200, saved.response().status());
    }

    @Test
    public void truncatedUpstreamNeverAppendsASecondHttpResponseToPartialBody() throws Exception {
        ServerSocket server = upstream(false);
        ProxyEngine engine = proxy(new HttpTransport());
        CountDownLatch close = new CountDownLatch(1);
        Future<?> served =
                clients.submit(
                        () -> {
                            try (Socket socket = server.accept()) {
                                readHead(socket.getInputStream());
                                socket.getOutputStream()
                                        .write(
                                                "HTTP/1.1 200 OK\r\nContent-Length: 32\r\n\r\nshort"
                                                        .getBytes(StandardCharsets.US_ASCII));
                                socket.getOutputStream().flush();
                                assertTrue(close.await(6, TimeUnit.SECONDS));
                            }
                            return null;
                        });
        try (Socket socket = browser(engine, server, "GET")) {
            assertTrue(readHead(socket.getInputStream()).line().startsWith("HTTP/1.1 200"));
            assertEquals(
                    "short",
                    new String(socket.getInputStream().readNBytes(5), StandardCharsets.US_ASCII));
            close.countDown();
            assertEquals(
                    "",
                    new String(socket.getInputStream().readAllBytes(), StandardCharsets.US_ASCII));
            Exchange failed = terminal("Error");
            assertEquals(200, failed.response().status());
            assertArrayEquals(
                    "short".getBytes(StandardCharsets.US_ASCII), failed.response().body());
            assertTrue(failed.error(), failed.error().contains("5 of 32 body bytes"));
        } finally {
            close.countDown();
        }
        served.get(6, TimeUnit.SECONDS);
    }

    @Test
    public void repeaterKeepsChunkedPartialResponseAndDoesNotCallItComplete() throws Exception {
        ServerSocket server = upstream(false);
        ProxyEngine engine = proxy(new HttpTransport());
        Future<?> served =
                clients.submit(
                        () -> {
                            try (Socket socket = server.accept()) {
                                readHead(socket.getInputStream());
                                socket.getOutputStream()
                                        .write(
                                                "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nContent-Type: text/plain\r\n\r\n3\r\nabc\r\n"
                                                        .getBytes(StandardCharsets.US_ASCII));
                                socket.getOutputStream().flush();
                            }
                            return null;
                        });
        Exchange failed =
                engine.replay(
                        new Request(
                                "GET",
                                uri("http://127.0.0.1:" + server.getLocalPort() + "/cut"),
                                List.of(),
                                new byte[0]));
        served.get(5, TimeUnit.SECONDS);
        assertEquals("Error", failed.state());
        assertEquals(200, failed.response().status());
        assertArrayEquals("abc".getBytes(StandardCharsets.US_ASCII), failed.response().body());
        assertTrue(failed.error(), failed.error().contains("3 body bytes"));
        assertTrue(failed.error(), failed.error().contains("terminating chunk"));
    }

    @Test
    public void interceptedLargeResponseForwardsFromDiskAfterHeaderEditing() throws Exception {
        long size = 12L * 1024 * 1024 + 13;
        try (var origin = new LargeResponseFixture(size, false, false)) {
            ProxyEngine engine = proxy(new HttpTransport());
            engine.setInterceptionPolicy(new InterceptPolicy(false, true, ""));
            engine.setIntercept(true);
            Future<byte[]> client =
                    clients.submit(
                            () -> {
                                try (Socket socket = new Socket("127.0.0.1", engine.port())) {
                                    socket.setSoTimeout(10000);
                                    socket.getOutputStream()
                                            .write(
                                                    ("GET "
                                                                    + origin.url()
                                                                    + " HTTP/1.1\r\nHost: localhost\r\n\r\n")
                                                            .getBytes(StandardCharsets.US_ASCII));
                                    Head head = readHead(socket.getInputStream());
                                    assertTrue(head.line(), head.line().contains("201"));
                                    return LargeResponseFixture.hash(socket.getInputStream());
                                }
                            });
            Pending waiting = waitPending(engine);
            assertTrue(waiting.responseStage());
            Response response = waiting.exchange().response();
            assertEquals(size, response.content().length());
            assertTrue(response.content().onDisk());
            Response edited =
                    ResponseDraft.resolve(
                            response,
                            ResponseDraft.display(response, HttpMessageDocument.Mode.RAW)
                                    .replace("200 OK", "201 Created"),
                            HttpMessageDocument.Mode.RAW,
                            false);
            assertTrue(engine.decideResponse(waiting.key(), edited));
            assertArrayEquals(
                    LargeResponseFixture.expected(size), client.get(10, TimeUnit.SECONDS));
            assertEquals(size, terminal("Completed").responseBytes());
        }
    }

    @Test
    public void headAndNoContentResponsesEndWithoutInventingAResponseBody() throws Exception {
        for (boolean head : List.of(true, false)) {
            ServerSocket server = upstream(false);
            ProxyEngine engine = proxy(new HttpTransport());
            Future<?> served =
                    clients.submit(
                            () -> {
                                try (Socket socket = server.accept()) {
                                    readHead(socket.getInputStream());
                                    socket.getOutputStream()
                                            .write(
                                                    (head
                                                                    ? "HTTP/1.1 200 OK\r\nContent-Length: 1200\r\n\r\n"
                                                                    : "HTTP/1.1 204 No Content\r\n\r\n")
                                                            .getBytes(StandardCharsets.US_ASCII));
                                    socket.getOutputStream().flush();
                                }
                                return null;
                            });
            try (Socket socket = browser(engine, server, head ? "HEAD" : "GET")) {
                Head response = readHead(socket.getInputStream());
                if (head) assertEquals("1200", response.get("Content-Length"));
                else assertEquals("", response.get("Transfer-Encoding"));
                assertEquals(0, socket.getInputStream().readAllBytes().length);
                assertEquals(0, terminal("Completed").response().body().length);
            }
            served.get(6, TimeUnit.SECONDS);
        }
    }

    @Test
    public void slowDownstreamBoundsReadAheadInsteadOfQueuingTheWholeBody() throws Exception {
        ServerSocket server = upstream(false);
        byte[] body = new byte[2 * 1024 * 1024];
        new Random(29).nextBytes(body);
        CompletableFuture<Void> writes = new CompletableFuture<>();
        java.util.concurrent.atomic.AtomicInteger received =
                new java.util.concurrent.atomic.AtomicInteger();
        Future<?> served =
                clients.submit(
                        () -> {
                            try (Socket socket = server.accept()) {
                                readHead(socket.getInputStream());
                                writeResponse(
                                        socket.getOutputStream(),
                                        new Response(200, "OK", List.of(), body),
                                        false);
                            }
                            return null;
                        });
        try (HttpTransport transport = new HttpTransport()) {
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
            Future<Response> result =
                    clients.submit(
                            () ->
                                    transport.executeStreaming(
                                            new Request(
                                                    "GET",
                                                    uri(
                                                            "http://127.0.0.1:"
                                                                    + server.getLocalPort()
                                                                    + "/bounded"),
                                                    List.of(),
                                                    new byte[0]),
                                            true,
                                            sink));
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
            while (received.get() < 64 * 1024 && System.nanoTime() < end) Thread.sleep(10);
            assertTrue(received.get() >= 64 * 1024);
            Thread.sleep(150);
            assertTrue("Read-ahead: " + received.get(), received.get() < 512 * 1024);
            assertFalse(result.isDone());
            writes.complete(null);
            assertArrayEquals(body, result.get(6, TimeUnit.SECONDS).body());
        } finally {
            writes.complete(null);
        }
        served.get(6, TimeUnit.SECONDS);
    }

    @Test
    public void imageBurstBeyondOldQueueLimitCompletesWithoutCapacityErrors() throws Exception {
        ProxyEngine engine = proxy(new HttpTransport());
        ServerSocket origin = upstream(false);
        CountDownLatch release = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger received =
                new java.util.concurrent.atomic.AtomicInteger();
        clients.submit(
                () -> {
                    while (!origin.isClosed())
                        try {
                            Socket socket = origin.accept();
                            clients.submit(
                                    () -> {
                                        try (socket) {
                                            readHead(socket.getInputStream());
                                            received.incrementAndGet();
                                            release.await();
                                            writeResponse(
                                                    socket.getOutputStream(),
                                                    new Response(
                                                            200,
                                                            "OK",
                                                            List.of(
                                                                    new Header(
                                                                            "Content-Type",
                                                                            "image/png")),
                                                            new byte[] {(byte) 137, 80, 78, 71}),
                                                    false);
                                        }
                                        return null;
                                    });
                        } catch (IOException closed) {
                            break;
                        }
                    return null;
                });
        List<Socket> browsers = new ArrayList<>();
        try {
            for (int n = 0; n < 144; n++) {
                Socket socket = new Socket("127.0.0.1", engine.port());
                socket.setSoTimeout(15000);
                browsers.add(socket);
                socket.getOutputStream()
                        .write(
                                ("GET http://127.0.0.1:"
                                                + origin.getLocalPort()
                                                + "/image-"
                                                + n
                                                + ".png HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
                                        .getBytes(StandardCharsets.US_ASCII));
            }
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (events.size() < 144 && System.nanoTime() < end) Thread.sleep(10);
            assertEquals(144, events.stream().map(Exchange::id).distinct().count());
            assertTrue(received.get() <= 16);
            assertFalse(events.stream().anyMatch(x -> x.state().equals("Error")));
            release.countDown();
            for (Socket socket : browsers) {
                Head head = readHead(socket.getInputStream());
                assertTrue(head.line(), head.line().contains("200"));
                assertArrayEquals(
                        new byte[] {(byte) 137, 80, 78, 71},
                        readBody(socket.getInputStream(), head.headers(), false));
            }
            assertEquals(144, received.get());
        } finally {
            release.countDown();
            for (Socket socket : browsers) socket.close();
        }
    }

    @Test
    public void slowPersistenceBackpressuresWorkersWithoutBlockingBrowserDelivery()
            throws Exception {
        CompletableFuture<Void> storage = new CompletableFuture<>();
        java.util.concurrent.atomic.AtomicInteger received =
                new java.util.concurrent.atomic.AtomicInteger();
        ServerSocket server = upstream(false);
        clients.submit(
                () -> {
                    while (!server.isClosed())
                        try {
                            Socket socket = server.accept();
                            clients.submit(
                                    () -> {
                                        try (socket) {
                                            readHead(socket.getInputStream());
                                            received.incrementAndGet();
                                            writeResponse(
                                                    socket.getOutputStream(),
                                                    new Response(
                                                            200,
                                                            "OK",
                                                            List.of(),
                                                            "saved"
                                                                    .getBytes(
                                                                            StandardCharsets
                                                                                    .US_ASCII)),
                                                    false);
                                        }
                                        return null;
                                    });
                        } catch (IOException closed) {
                            break;
                        }
                    return null;
                });
        ProxyEngine engine =
                new ProxyEngine(
                        ca,
                        new Listener() {
                            public void exchange(Exchange x) {
                                events.add(x);
                            }

                            public void changed() {}

                            public void error(String text) {
                                errors.add(text);
                            }

                            public CompletableFuture<Void> persistenceBarrier() {
                                return storage;
                            }
                        },
                        new HttpTransport());
        engines.add(engine);
        engine.start(0);
        List<Future<String>> requests = new ArrayList<>();
        for (int n = 0; n < 24; n++)
            requests.add(
                    clients.submit(
                            () ->
                                    fetch(
                                            engine,
                                            "http://127.0.0.1:"
                                                    + server.getLocalPort()
                                                    + "/bounded",
                                            false)));
        try {
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (received.get() < 16 && System.nanoTime() < end) Thread.sleep(10);
            assertEquals(16, received.get());
            Thread.sleep(150);
            assertEquals(16, received.get());
            assertTrue(requests.stream().anyMatch(Future::isDone));
            storage.complete(null);
            for (var request : requests)
                assertTrue(request.get(6, TimeUnit.SECONDS).endsWith("saved"));
            assertEquals(24, received.get());
            assertTrue(errors.toString(), errors.isEmpty());
        } finally {
            storage.complete(null);
        }
    }

    @Test
    public void activeOutgoingResponseDoesNotTripTheBrowserIdleTimeout() throws Exception {
        ScheduledExecutorService writer = Executors.newSingleThreadScheduledExecutor();
        try (ProxyServer server =
                new ProxyServer(
                        ca,
                        (request, delivery) -> {
                            delivery.start(
                                    new Response(
                                            200,
                                            "OK",
                                            List.of(new Header("Content-Length", "6")),
                                            new byte[0]));
                            for (int i = 0; i < 6; i++) {
                                boolean last = i == 5;
                                writer.schedule(
                                        () -> delivery.content(new byte[] {'a'}, List.of(), last),
                                        60L * (i + 1),
                                        TimeUnit.MILLISECONDS);
                            }
                        },
                        errors::add,
                        180)) {
            server.start(0);
            try (Socket browser = new Socket("127.0.0.1", server.port())) {
                browser.setSoTimeout(2000);
                browser.getOutputStream()
                        .write(
                                "GET / HTTP/1.1\r\nHost: localhost\r\n\r\n"
                                        .getBytes(StandardCharsets.US_ASCII));
                Head head = readHead(browser.getInputStream());
                assertTrue(head.line().contains("200"));
                assertEquals(
                        "aaaaaa",
                        new String(
                                readBody(browser.getInputStream(), head.headers(), false),
                                StandardCharsets.US_ASCII));
            }
            try (Socket idle = new Socket("127.0.0.1", server.port())) {
                idle.setSoTimeout(2000);
                assertEquals(-1, idle.getInputStream().read());
            }
        } finally {
            writer.shutdownNow();
        }
    }

    @Test
    public void cancelingTransportDiscardsQueuedDnsWorkBeforeItCanResolve() throws Exception {
        CountDownLatch blocked = new CountDownLatch(2), release = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger lookups =
                new java.util.concurrent.atomic.AtomicInteger();
        HttpTransport transport =
                new HttpTransport(
                        trustedContext,
                        host -> {
                            lookups.incrementAndGet();
                            blocked.countDown();
                            boolean done = false;
                            while (!done)
                                try {
                                    release.await();
                                    done = true;
                                } catch (InterruptedException ignored) {
                                }
                            return new InetAddress[] {InetAddress.getLoopbackAddress()};
                        });
        List<Future<Response>> requests = new ArrayList<>();
        try {
            for (int n = 0; n < 10; n++) {
                String host = "queued-" + n + ".example";
                requests.add(
                        clients.submit(
                                () ->
                                        transport.execute(
                                                new Request(
                                                        "GET",
                                                        uri("http://" + host + ":1/"),
                                                        List.of(),
                                                        new byte[0]))));
            }
            assertTrue(blocked.await(4, TimeUnit.SECONDS));
            var field = HttpTransport.class.getDeclaredField("dns");
            field.setAccessible(true);
            var resolver = (ThreadPoolExecutor) field.get(transport);
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
            while (resolver.getQueue().size() < 8 && System.nanoTime() < end) Thread.sleep(10);
            assertEquals(8, resolver.getQueue().size());
            transport.cancelAll();
            release.countDown();
            for (var request : requests)
                try {
                    request.get(4, TimeUnit.SECONDS);
                    fail("Canceled DNS request unexpectedly completed");
                } catch (ExecutionException expected) {
                }
            assertEquals(2, lookups.get());
            assertEquals(0, resolver.getQueue().size());
        } finally {
            release.countDown();
            transport.close();
        }
    }

    @Test
    public void http1IdlePoolIsGloballyBoundedAndStillReusesExistingOrigins() throws Exception {
        ServerSocket server = upstream(false);
        java.util.concurrent.atomic.AtomicInteger connections =
                new java.util.concurrent.atomic.AtomicInteger();
        Set<Socket> open = ConcurrentHashMap.newKeySet();
        clients.submit(
                () -> {
                    while (!server.isClosed())
                        try {
                            Socket socket = server.accept();
                            connections.incrementAndGet();
                            open.add(socket);
                            clients.submit(
                                    () -> {
                                        try (socket) {
                                            socket.setSoTimeout(10000);
                                            while (true) {
                                                readHead(socket.getInputStream());
                                                socket.getOutputStream()
                                                        .write(
                                                                "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: keep-alive\r\n\r\nok"
                                                                        .getBytes(
                                                                                StandardCharsets
                                                                                        .US_ASCII));
                                                socket.getOutputStream().flush();
                                            }
                                        } catch (IOException closed) {
                                        } finally {
                                            open.remove(socket);
                                        }
                                        return null;
                                    });
                        } catch (IOException closed) {
                            break;
                        }
                    return null;
                });
        try (HttpTransport transport =
                new HttpTransport(
                        trustedContext,
                        host -> new InetAddress[] {InetAddress.getLoopbackAddress()},
                        true)) {
            for (int n = 0; n < 70; n++)
                assertEquals(
                        "ok",
                        new String(
                                transport
                                        .execute(
                                                new Request(
                                                        "GET",
                                                        uri(
                                                                "http://idle-"
                                                                        + n
                                                                        + ".example:"
                                                                        + server.getLocalPort()
                                                                        + "/"),
                                                        List.of(),
                                                        new byte[0]))
                                        .body(),
                                StandardCharsets.US_ASCII));
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (open.size() > 64 && System.nanoTime() < end) Thread.sleep(10);
            assertTrue("Idle connections: " + open.size(), open.size() <= 64);
            assertEquals(70, connections.get());
            assertEquals(
                    "ok",
                    new String(
                            transport
                                    .execute(
                                            new Request(
                                                    "GET",
                                                    uri(
                                                            "http://idle-0.example:"
                                                                    + server.getLocalPort()
                                                                    + "/"),
                                                    List.of(),
                                                    new byte[0]))
                                    .body(),
                            StandardCharsets.US_ASCII));
            assertEquals(70, connections.get());
        } finally {
            for (Socket socket : open) socket.close();
        }
    }

    @Test
    public void concurrentAutoNegotiatedHttp1RequestsUseIndependentConnections() throws Exception {
        ServerSocket server = upstream(true);
        java.util.concurrent.atomic.AtomicInteger received =
                new java.util.concurrent.atomic.AtomicInteger();
        clients.submit(
                () -> {
                    while (!server.isClosed())
                        try {
                            Socket socket = server.accept();
                            clients.submit(
                                    () -> {
                                        try (socket) {
                                            socket.setSoTimeout(6000);
                                            readHead(socket.getInputStream());
                                            received.incrementAndGet();
                                            writeResponse(
                                                    socket.getOutputStream(),
                                                    new Response(
                                                            200,
                                                            "OK",
                                                            List.of(),
                                                            "independent"
                                                                    .getBytes(
                                                                            StandardCharsets
                                                                                    .US_ASCII)),
                                                    false);
                                        }
                                        return null;
                                    });
                        } catch (IOException closed) {
                            break;
                        }
                    return null;
                });
        ProxyEngine engine = proxy(new HttpTransport(trustedContext));
        List<Future<String>> requests = new ArrayList<>();
        for (int n = 0; n < 20; n++)
            requests.add(
                    clients.submit(
                            () ->
                                    fetch(
                                            engine,
                                            "https://localhost:"
                                                    + server.getLocalPort()
                                                    + "/parallel",
                                            true)));
        for (var request : requests)
            assertTrue(request.get(10, TimeUnit.SECONDS).endsWith("independent"));
        assertEquals(20, received.get());
        assertFalse(events.stream().anyMatch(x -> x.state().equals("Error")));
    }

    @Test
    public void clientCancelingAfterARealClientHelloDoesNotPublishATlsError() throws Exception {
        ProxyEngine engine = proxy(new HttpTransport());
        SSLEngine client = trustedContext.createSSLEngine("localhost", 443);
        TlsSupport.configure(client, true, "http/1.1");
        client.beginHandshake();
        java.nio.ByteBuffer hello =
                java.nio.ByteBuffer.allocate(client.getSession().getPacketBufferSize());
        client.wrap(java.nio.ByteBuffer.allocate(0), hello);
        hello.flip();
        byte[] bytes = new byte[hello.remaining()];
        hello.get(bytes);
        try (Socket socket = new Socket("127.0.0.1", engine.port())) {
            socket.setSoTimeout(3000);
            socket.getOutputStream()
                    .write(
                            "CONNECT localhost:443 HTTP/1.1\r\nHost: localhost:443\r\n\r\n"
                                    .getBytes(StandardCharsets.US_ASCII));
            assertTrue(readHead(socket.getInputStream()).line().contains("200"));
            socket.getOutputStream().write(bytes);
            socket.getOutputStream().flush();
            assertEquals(22, socket.getInputStream().read());
        } finally {
            client.closeOutbound();
        }
        assertNull(errors.poll(500, TimeUnit.MILLISECONDS));
    }
}

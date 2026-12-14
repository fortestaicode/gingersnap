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

public class WebSocketProxyTest {
    private static CertificateAuthority ca;
    private static SSLContext trusted;
    private ProxyEngine proxy;
    private final BlockingQueue<Exchange> events = new LinkedBlockingQueue<>();
    private final List<Socket> sockets = new ArrayList<>();

    @BeforeClass
    public static void certificates() throws Exception {
        ca = new CertificateAuthority(Files.createTempDirectory("ws-test-ca-").toFile());
        KeyStore keys = KeyStore.getInstance(KeyStore.getDefaultType());
        keys.load(null);
        keys.setCertificateEntry(
                "ca",
                java.security.cert.CertificateFactory.getInstance("X.509")
                        .generateCertificate(new ByteArrayInputStream(ca.encoded())));
        TrustManagerFactory factory =
                TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(keys);
        trusted = TlsSupport.context(null, factory.getTrustManagers());
    }

    @Before
    public void start() throws Exception {
        proxy =
                new ProxyEngine(
                        ca,
                        new Listener() {
                            public void exchange(Exchange exchange) {
                                events.add(exchange);
                            }

                            public void changed() {}

                            public void error(String error) {}
                        },
                        new HttpTransport(trusted));
        proxy.start(0);
    }

    @After
    public void close() throws Exception {
        for (Socket socket : sockets) socket.close();
        proxy.close();
    }

    private Socket client(
            WebSocketFixture origin, String path, boolean tunnel, boolean tls, boolean extension)
            throws Exception {
        Socket socket = new Socket("127.0.0.1", proxy.port());
        sockets.add(socket);
        socket.setSoTimeout(5000);
        String authority = "localhost:" + origin.port();
        if (tunnel) {
            socket.getOutputStream()
                    .write(
                            ("CONNECT "
                                            + authority
                                            + " HTTP/1.1\r\nHost: "
                                            + authority
                                            + "\r\n\r\n")
                                    .getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();
            assertTrue(readHead(socket.getInputStream()).line().contains("200"));
        }
        if (tls) {
            SSLSocket encrypted =
                    (SSLSocket)
                            trusted.getSocketFactory()
                                    .createSocket(socket, "localhost", origin.port(), false);
            var parameters = encrypted.getSSLParameters();
            parameters.setEndpointIdentificationAlgorithm("HTTPS");
            parameters.setApplicationProtocols(new String[] {"http/1.1"});
            encrypted.setSSLParameters(parameters);
            encrypted.startHandshake();
            socket = encrypted;
            sockets.add(socket);
            socket.setSoTimeout(5000);
        }
        String target = tunnel ? path : "ws://" + authority + path;
        socket.getOutputStream()
                .write(
                        ("GET "
                                        + target
                                        + " HTTP/1.1\r\nHost: "
                                        + authority
                                        + "\r\nUpgrade: websocket\r\nConnection: keep-alive, Upgrade\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Protocol: chat\r\nCookie: session=fixture\r\nOrigin: https://example.test\r\n"
                                        + (extension
                                                ? "Sec-WebSocket-Extensions: permessage-deflate; client_max_window_bits\r\n"
                                                : "")
                                        + "\r\n")
                                .getBytes(StandardCharsets.US_ASCII));
        socket.getOutputStream().flush();
        return socket;
    }

    private record Frame(int first, byte[] bytes) {
        int opcode() {
            return first & 15;
        }
    }

    private Frame frame(Socket socket) throws Exception {
        InputStream in = socket.getInputStream();
        int first = in.read();
        assertTrue("No WebSocket frame", first >= 0);
        int flags = in.read();
        assertEquals("Server frames must stay unmasked", 0, flags & 128);
        long length = flags & 127;
        if (length == 126) length = (in.read() << 8) | in.read();
        else if (length == 127) {
            length = 0;
            for (int i = 0; i < 8; i++) length = (length << 8) | in.read();
        }
        assertTrue(length < 16 * 1024 * 1024);
        byte[] bytes = in.readNBytes((int) length);
        assertEquals(length, bytes.length);
        return new Frame(first, bytes);
    }

    private void send(Socket socket, int first, byte[] body) throws Exception {
        OutputStream out = socket.getOutputStream();
        out.write(first);
        if (body.length < 126) out.write(128 | body.length);
        else if (body.length < 65536) {
            out.write(128 | 126);
            out.write(body.length >>> 8);
            out.write(body.length);
        } else {
            out.write(128 | 127);
            for (int i = 7; i >= 0; i--) out.write((int) ((long) body.length >>> (i * 8)));
        }
        byte[] mask = {3, 7, 11, 19};
        out.write(mask);
        byte[] part = new byte[16384];
        for (int at = 0; at < body.length; ) {
            int n = Math.min(part.length, body.length - at);
            for (int i = 0; i < n; i++) part[i] = (byte) (body[at + i] ^ mask[(at + i) & 3]);
            out.write(part, 0, n);
            at += n;
        }
        out.flush();
    }

    private void opening(Socket socket) throws Exception {
        Head head = readHead(socket.getInputStream());
        assertTrue(head.line(), head.line().contains("101"));
        assertEquals("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", head.get("Sec-WebSocket-Accept"));
        assertEquals("chat", head.get("Sec-WebSocket-Protocol"));
        assertEquals("welcome", new String(frame(socket).bytes(), StandardCharsets.UTF_8));
    }

    private Exchange captured(int status) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < end) {
            Exchange value = events.poll(100, TimeUnit.MILLISECONDS);
            if (value != null && value.response() != null && value.response().status() == status)
                return value;
        }
        throw new AssertionError("Missing handshake " + status);
    }

    @Test
    public void matchReplaceChangesHandshakeHeadersWithoutChangingWebSocketFrames()
            throws Exception {
        proxy.setMatchReplace(
                MatchReplaceTest.rules(
                        MatchReplaceTest.rule(
                                MatchReplace.Operation.SET_HEADER,
                                MatchReplace.Location.HEADERS,
                                MatchReplace.Field.VALUE,
                                "X-Rule",
                                "",
                                "applied")));
        try (var origin = new WebSocketFixture(null)) {
            Socket socket = client(origin, "/echo", false, false, false);
            Head head = readHead(socket.getInputStream());
            assertEquals("applied", head.get("X-Rule"));
            assertEquals("welcome", new String(frame(socket).bytes(), StandardCharsets.UTF_8));
            Exchange saved = captured(101);
            assertNotNull(saved.originalRequest());
            assertNotNull(saved.originalResponse());
            var request = origin.requests.poll(3, TimeUnit.SECONDS);
            assertEquals("applied", request.headers().get("X-Rule"));
            request.release();
            send(socket, 0x81, "original".getBytes(StandardCharsets.UTF_8));
            assertEquals("original", new String(frame(socket).bytes(), StandardCharsets.UTF_8));
        }
    }

    @Test
    public void plainUpgradeRelaysTextBinaryFragmentsPingAndCloseAndCapturesHandshake()
            throws Exception {
        try (var origin = new WebSocketFixture(null)) {
            Socket socket = client(origin, "/echo", false, false, false);
            opening(socket);
            Exchange saved = captured(101);
            assertEquals("Completed", saved.state());
            assertEquals("websocket", header(saved.request().headers(), "Upgrade"));
            var received = origin.requests.poll(3, TimeUnit.SECONDS);
            assertNotNull(received);
            assertEquals("session=fixture", received.headers().get("cookie"));
            assertEquals("https://example.test", received.headers().get("origin"));
            received.release();
            send(socket, 0x81, "hello".getBytes(StandardCharsets.UTF_8));
            assertEquals("hello", new String(frame(socket).bytes(), StandardCharsets.UTF_8));
            byte[] binary = new byte[2 * 1024 * 1024];
            new Random(4).nextBytes(binary);
            send(socket, 0x82, binary);
            assertArrayEquals(binary, frame(socket).bytes());
            send(socket, 0x01, "first".getBytes());
            Frame first = frame(socket);
            assertEquals(1, first.first());
            send(socket, 0x80, "last".getBytes());
            assertEquals(0x80, frame(socket).first());
            send(socket, 0x89, new byte[] {1, 2, 3});
            Frame pong = frame(socket);
            assertEquals(10, pong.opcode());
            assertArrayEquals(new byte[] {1, 2, 3}, pong.bytes());
            send(socket, 0x88, new byte[] {3, (byte) 232});
            assertEquals(8, frame(socket).opcode());
            assertEquals(-1, socket.getInputStream().read());
        }
    }

    @Test
    public void negotiatedCompressionPassesThroughWithoutReencoding() throws Exception {
        try (var origin = new WebSocketFixture(null)) {
            Socket socket = client(origin, "/echo", false, false, true);
            Head head = readHead(socket.getInputStream());
            assertTrue(head.line().contains("101"));
            assertTrue(head.get("Sec-WebSocket-Extensions").contains("permessage-deflate"));
            var inflater = new java.util.zip.Inflater(true);
            var deflater = new java.util.zip.Deflater(6, true);
            try {
                assertEquals("welcome", inflate(frame(socket), inflater));
                for (String text :
                        List.of("compressed ".repeat(1000), "compressed ".repeat(2000))) {
                    deflater.setInput(text.getBytes(StandardCharsets.UTF_8));
                    byte[] bytes = new byte[65536];
                    int size =
                            deflater.deflate(
                                    bytes, 0, bytes.length, java.util.zip.Deflater.SYNC_FLUSH);
                    assertTrue(size > 4);
                    send(socket, 0xc1, Arrays.copyOf(bytes, size - 4));
                    assertEquals(text, inflate(frame(socket), inflater));
                }
            } finally {
                inflater.end();
                deflater.end();
            }
            captured(101);
        }
    }

    private static String inflate(Frame frame, java.util.zip.Inflater inflater) throws Exception {
        if ((frame.first() & 64) == 0) return new String(frame.bytes(), StandardCharsets.UTF_8);
        byte[] compressed = Arrays.copyOf(frame.bytes(), frame.bytes().length + 4);
        compressed[compressed.length - 2] = (byte) 255;
        compressed[compressed.length - 1] = (byte) 255;
        inflater.setInput(compressed);
        ByteArrayOutputStream text = new ByteArrayOutputStream();
        byte[] part = new byte[4096];
        while (!inflater.needsInput()) {
            int n = inflater.inflate(part);
            if (n == 0) break;
            text.write(part, 0, n);
        }
        return text.toString(StandardCharsets.UTF_8);
    }

    @Test
    public void requestInterceptionCanEditAndForwardTheOpeningHandshake() throws Exception {
        proxy.setIntercept(true);
        try (var origin = new WebSocketFixture(null)) {
            Socket socket = client(origin, "/echo", false, false, false);
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (proxy.pending().isEmpty() && System.nanoTime() < end) Thread.sleep(10);
            assertEquals(1, proxy.pending().size());
            assertNull(origin.requests.poll());
            Pending pending = proxy.pending().get(0);
            Request original = pending.exchange().request();
            var headers = new ArrayList<>(original.headers());
            headers.add(new Header("X-Intercepted", "yes"));
            assertTrue(
                    proxy.decide(
                            pending.key(),
                            new Request(
                                    original.method(),
                                    original.uri(),
                                    headers,
                                    original.content(),
                                    original.protocol(),
                                    original.trailers())));
            opening(socket);
            captured(101);
            var received = origin.requests.poll(3, TimeUnit.SECONDS);
            assertNotNull(received);
            assertEquals("yes", received.headers().get("X-Intercepted"));
            received.release();
        }
    }

    @Test
    public void persistentSocketsHaveTheirOwnBoundAndDoNotExhaustHttpWorkers() throws Exception {
        try (var origin = new WebSocketFixture(null)) {
            for (int i = 0; i < 32; i++) opening(client(origin, "/echo", false, false, false));
            Socket excess = client(origin, "/echo", false, false, false);
            Head rejected = readHead(excess.getInputStream());
            assertTrue(rejected.line(), rejected.line().contains("502"));
            assertTrue(
                    new String(readBody(excess.getInputStream(), rejected.headers(), false))
                            .contains("Too many active WebSocket"));
            Exchange ordinary =
                    proxy.replay(
                            new Request("GET", uri(origin.url("/page")), List.of(), new byte[0]));
            assertEquals(ordinary.error(), "Completed", ordinary.state());
            assertEquals(200, ordinary.response().status());
            sockets.get(0).close();
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (origin.active.get() >= 32 && System.nanoTime() < end) Thread.sleep(10);
            opening(client(origin, "/echo", false, false, false));
            proxy.stop();
            assertEquals(-1, sockets.get(1).getInputStream().read());
            end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (origin.active.get() > 0 && System.nanoTime() < end) Thread.sleep(10);
            assertEquals(0, origin.active.get());
        }
    }

    @Test
    public void secureUpgradeUsesVerifiedTlsOnBothSides() throws Exception {
        try (var origin = new WebSocketFixture(ca.context("localhost"))) {
            Socket socket = client(origin, "/echo", true, true, false);
            opening(socket);
            send(socket, 0x81, "secure".getBytes());
            assertEquals("secure", new String(frame(socket).bytes()));
            assertEquals("https", captured(101).request().uri().getScheme());
        }
    }

    @Test
    public void plainConnectTunnelSupportsBrowserWebSocketHandshake() throws Exception {
        try (var origin = new WebSocketFixture(null)) {
            Socket socket = client(origin, "/echo", true, false, false);
            opening(socket);
            assertEquals("http", captured(101).request().uri().getScheme());
            send(socket, 0x81, "plain tunnel".getBytes());
            assertEquals("plain tunnel", new String(frame(socket).bytes()));
        }
    }

    @Test
    public void rejectedAndInvalidHandshakesStayInspectableWithoutUpgrading() throws Exception {
        try (var origin = new WebSocketFixture(null)) {
            Socket denied = client(origin, "/denied", false, false, false);
            Head head = readHead(denied.getInputStream());
            assertTrue(head.line(), head.line().contains("403"));
            assertEquals(
                    "origin rejected",
                    new String(readBody(denied.getInputStream(), head.headers(), false)));
            assertEquals("Completed", captured(403).state());
            Socket bad = client(origin, "/bad", false, false, false);
            Head badHead = readHead(bad.getInputStream());
            assertTrue(badHead.line(), badHead.line().contains("502"));
            Exchange failed = captured(101);
            assertEquals("Error", failed.state());
            assertEquals("websocket", header(failed.request().headers(), "Upgrade"));
            assertTrue(failed.error(), failed.error().contains("Sec-WebSocket-Accept"));
        }
    }

    @Test
    public void invalidHandshakeNeverUpgradesWhenTheDecoderAlreadyQueuedItsEndMarker()
            throws Exception {
        try (var origin = new WebSocketFixture(null)) {
            for (int i = 0; i < 20; i++) {
                Socket socket = client(origin, "/bad", false, false, false);
                Head head = readHead(socket.getInputStream());
                assertTrue(head.line(), head.line().contains("502"));
                assertEquals("Error", captured(101).state());
            }
        }
    }

    @Test
    public void immediateServerCloseDeliversTheFinalCloseFrame() throws Exception {
        try (var origin = new WebSocketFixture(null)) {
            Socket socket = client(origin, "/close", false, false, false);
            assertTrue(readHead(socket.getInputStream()).line().contains("101"));
            assertEquals(8, frame(socket).opcode());
            assertEquals(-1, socket.getInputStream().read());
            assertEquals("Completed", captured(101).state());
        }
    }
}

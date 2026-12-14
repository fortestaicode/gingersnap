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
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.*;
import static org.junit.Assert.*;

/** Real network sockets, listener transitions and a reference HTTP/2 client. */
public class NetworkProxyTest {
    private static CertificateAuthority ca;
    private static SSLContext trusted;
    private static Path pem;
    private String address;
    private ProxyEngine proxy;
    private final ExecutorService io = Executors.newCachedThreadPool();
    private final BlockingQueue<Exchange> events = new LinkedBlockingQueue<>();

    @BeforeClass
    public static void certificates() throws Exception {
        ca = new CertificateAuthority(Files.createTempDirectory("network-proxy-ca").toFile());
        pem = Files.createTempFile("network-proxy-ca", ".pem");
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
        TrustManagerFactory managers =
                TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        managers.init(store);
        trusted = TlsSupport.context(null, managers.getTrustManagers());
    }

    @Before
    public void setup() throws Exception {
        Assume.assumeFalse(
                "A local IPv4 network is required", ProxyListenAddress.available().isEmpty());
        address = ProxyListenAddress.available().get(0).address();
        proxy =
                new ProxyEngine(
                        ca,
                        new Listener() {
                            public void exchange(Exchange value) {
                                events.add(value);
                            }

                            public void changed() {}

                            public void error(String message) {}
                        },
                        new HttpTransport(trusted));
        proxy.start(0, address);
    }

    @After
    public void cleanup() {
        if (proxy != null) proxy.close();
        io.shutdownNow();
    }

    private String authorization() {
        return "Basic unused-client-credentials";
    }

    private String fetch(String host, String target, String auth) throws Exception {
        try (Socket socket = new Socket(host, proxy.port())) {
            socket.setSoTimeout(5000);
            socket.getOutputStream()
                    .write(
                            ("GET "
                                            + target
                                            + " HTTP/1.1\r\nHost: localhost\r\n"
                                            + (auth == null
                                                    ? ""
                                                    : "Proxy-Authorization: " + auth + "\r\n")
                                            + "Authorization: Bearer origin-token\r\nConnection: close\r\n\r\n")
                                    .getBytes(StandardCharsets.US_ASCII));
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private Future<Head> serve(ServerSocket origin, String body) {
        return io.submit(
                () -> {
                    try (Socket socket = origin.accept()) {
                        socket.setSoTimeout(5000);
                        Head head = readHead(socket.getInputStream());
                        writeResponse(
                                socket.getOutputStream(),
                                new Response(
                                        200,
                                        "OK",
                                        List.of(),
                                        body.getBytes(StandardCharsets.UTF_8)),
                                false);
                        return head;
                    }
                });
    }

    @Test
    public void validNetworkRequestsAndLocalBrowserWorkWithoutLeakingProxyCredentials()
            throws Exception {
        try (ServerSocket origin = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))) {
            String url = "http://127.0.0.1:" + origin.getLocalPort() + "/network";
            Future<Head> network = serve(origin, "network-ok");
            assertTrue(fetch(address, url, null).endsWith("network-ok"));
            Head received = network.get(5, TimeUnit.SECONDS);
            assertEquals("", received.get("Proxy-Authorization"));
            assertEquals("Bearer origin-token", received.get("Authorization"));
            Future<Head> local = serve(origin, "local-ok");
            assertTrue(fetch("127.0.0.1", url, null).endsWith("local-ok"));
            local.get(5, TimeUnit.SECONDS);
            assertTrue(
                    events.stream()
                            .allMatch(
                                    e ->
                                            header(e.request().headers(), "Proxy-Authorization")
                                                    .isEmpty()));
        }
    }

    @Test
    public void failedChangesKeepBothListenersAndDisablingNetworkKeepsInterceptedLocalRequest()
            throws Exception {
        int original = proxy.port();
        try (ServerSocket occupied = new ServerSocket(0, 2, InetAddress.getByName(address))) {
            try {
                proxy.start(occupied.getLocalPort(), address);
                fail("Occupied network port accepted");
            } catch (IOException expected) {
            }
            assertEquals(original, proxy.port());
            assertEquals(address, proxy.listenAddress());
            assertFalse(fetch(address, "http://127.0.0.1:1/", null).startsWith("HTTP/1.1 407"));
        }
        try {
            proxy.start(original, "192.0.2.254");
            fail("Unassigned address accepted");
        } catch (IOException expected) {
        }
        assertEquals(address, proxy.listenAddress());
        try (ServerSocket origin = new ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))) {
            Future<Head> received = serve(origin, "kept");
            proxy.setIntercept(true);
            Future<String> local =
                    io.submit(
                            () ->
                                    fetch(
                                            "127.0.0.1",
                                            "http://127.0.0.1:"
                                                    + origin.getLocalPort()
                                                    + "/pending",
                                            null));
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (proxy.pending().isEmpty() && System.nanoTime() < end) Thread.sleep(20);
            assertFalse(proxy.pending().isEmpty());
            var pending = proxy.pending().get(0);
            proxy.start(original, ProxyListenAddress.LOCAL);
            assertEquals(original, proxy.port());
            assertTrue(proxy.decide(pending.exchange().id(), pending.exchange().request()));
            assertTrue(local.get(5, TimeUnit.SECONDS).endsWith("kept"));
            received.get(5, TimeUnit.SECONDS);
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(address, original), 500);
                fail("Network listener remains open");
            } catch (IOException expected) {
            }
        }
    }

    @Test
    public void networkConnectNegotiatesHttp2WithoutCredentials() throws Exception {
        Assume.assumeTrue(Files.isExecutable(Path.of("/usr/bin/curl")));
        for (String bind : new String[] {address, ProxyListenAddress.ALL}) {
            proxy.start(proxy.port(), bind);
            try (Http2Fixture origin =
                    new Http2Fixture(
                            ca.context("localhost"),
                            (context, request) ->
                                    Http2Fixture.reply(
                                            context,
                                            "network-h2".getBytes(StandardCharsets.UTF_8)))) {
                Process curl =
                        new ProcessBuilder(
                                        "/usr/bin/curl",
                                        "--silent",
                                        "--show-error",
                                        "--http2",
                                        "--noproxy",
                                        "",
                                        "--proxy",
                                        "http://" + address + ":" + proxy.port(),
                                        "--cacert",
                                        pem.toString(),
                                        "--max-time",
                                        "8",
                                        "--write-out",
                                        "\n%{http_version}",
                                        "https://localhost:" + origin.port() + "/secure")
                                .redirectErrorStream(true)
                                .start();
                assertTrue(curl.waitFor(10, TimeUnit.SECONDS));
                String response =
                        new String(curl.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                assertEquals(response, 0, curl.exitValue());
                assertEquals("network-h2\n2", response);
                assertTrue(
                        events.stream()
                                .anyMatch(
                                        e ->
                                                e.response() != null
                                                        && e.response().protocol()
                                                                == Protocol.HTTP_2));
            }
        }
    }

    @Test
    public void wildcardTransitionsKeepLocalRequestsAndRollbackOnBindFailure() throws Exception {
        proxy.stop();
        proxy.start(0, ProxyListenAddress.ALL);
        int port = proxy.port();
        proxy.start(port, ProxyListenAddress.LOCAL);
        // Another application owns the network interface on the same port.
        try (ServerSocket occupied = new ServerSocket(port, 2, InetAddress.getByName(address))) {
            try {
                proxy.start(port, ProxyListenAddress.ALL);
                fail("Conflicting wildcard bind accepted");
            } catch (IOException expected) {
            }
            assertTrue(proxy.running());
            assertEquals(ProxyListenAddress.LOCAL, proxy.listenAddress());
            assertEquals(port, proxy.port());
            assertFalse(fetch("127.0.0.1", "http://127.0.0.1:1/", null).contains("407"));
        }
        try (ServerSocket origin = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))) {
            Future<Head> received = serve(origin, "kept-through-wildcard");
            proxy.setIntercept(true);
            Future<String> local =
                    io.submit(
                            () ->
                                    fetch(
                                            "127.0.0.1",
                                            "http://127.0.0.1:"
                                                    + origin.getLocalPort()
                                                    + "/pending",
                                            null));
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (proxy.pending().isEmpty() && System.nanoTime() < end) Thread.sleep(20);
            assertFalse(proxy.pending().isEmpty());
            var pending = proxy.pending().get(0);
            proxy.start(port, ProxyListenAddress.ALL);
            assertEquals(port, proxy.port());
            proxy.decide(pending.exchange().id(), pending.exchange().request());
            proxy.setIntercept(false);
            assertTrue(local.get(5, TimeUnit.SECONDS).endsWith("kept-through-wildcard"));
            received.get(5, TimeUnit.SECONDS);
            for (String bind :
                    new String[] {
                        ProxyListenAddress.ALL,
                        address,
                        ProxyListenAddress.ALL,
                        ProxyListenAddress.LOCAL
                    }) {
                proxy.start(port, bind);
                Future<Head> request = serve(origin, "transition-ok");
                assertTrue(
                        fetch("127.0.0.1", "http://127.0.0.1:" + origin.getLocalPort() + "/", null)
                                .endsWith("transition-ok"));
                request.get(5, TimeUnit.SECONDS);
                if (!bind.equals(ProxyListenAddress.LOCAL)) {
                    Future<Head> network = serve(origin, "remote-ok");
                    assertTrue(
                            fetch(
                                            address,
                                            "http://127.0.0.1:" + origin.getLocalPort() + "/",
                                            authorization())
                                    .endsWith("remote-ok"));
                    assertEquals("", network.get(5, TimeUnit.SECONDS).get("Proxy-Authorization"));
                }
            }
            proxy.start(port, ProxyListenAddress.ALL);
            try (Socket remote = new Socket(address, port)) {
                remote.setSoTimeout(5000);
                remote.getOutputStream().write("G".getBytes(StandardCharsets.US_ASCII));
                Thread.sleep(100);
                proxy.start(port, ProxyListenAddress.LOCAL);
                assertEquals(-1, remote.getInputStream().read());
            }
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(address, port), 500);
                fail("Network listener remains open");
            } catch (IOException expected) {
            }
        }
    }
}

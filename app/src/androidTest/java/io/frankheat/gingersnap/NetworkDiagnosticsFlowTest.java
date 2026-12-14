package io.frankheat.gingersnap;

import android.content.Context;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class NetworkDiagnosticsFlowTest {
    @Rule public final IsolatedProjectRule isolatedProject = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;
    private Session session;

    @Before
    public void setup() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        context.getSharedPreferences("MainActivity", 0)
                .edit()
                .putBoolean("introduced", true)
                .commit();
        session = Session.get(context);
        session.ready.get(20, TimeUnit.SECONDS);
        session.engine.start(session.proxyPort());
        var automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        var info = automation.getServiceInfo();
        info.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
        automation.setServiceInfo(info);
    }

    @After
    public void cleanup() {
        if (scenario != null) scenario.close();
    }

    private String viewText(String id) throws Exception {
        for (int i = 0; i < 100; i++) {
            AccessibilityNodeInfo root =
                    InstrumentationRegistry.getInstrumentation()
                            .getUiAutomation()
                            .getRootInActiveWindow();
            if (root != null) {
                var nodes =
                        root.findAccessibilityNodeInfosByViewId(
                                BuildConfig.APPLICATION_ID + ":id/" + id);
                if (!nodes.isEmpty()) return String.valueOf(nodes.get(0).getText());
            }
            Thread.sleep(50);
        }
        throw new AssertionError("Missing view: " + id);
    }

    private String awaitRaw(String prefix) throws Exception {
        for (int i = 0; i < 80; i++) {
            String value = viewText("exchange_response");
            if (value.startsWith(prefix)) return value;
            Thread.sleep(50);
        }
        throw new AssertionError("Response did not appear: " + prefix);
    }

    private void openHistoryResponse() throws Exception {
        scenario = ActivityScenario.launch(MainActivity.class);
        Thread.sleep(400);
        scenario.onActivity(
                a ->
                        ((BottomNavigationView) a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_tools));
        Thread.sleep(200);
        scenario.onActivity(
                a ->
                        ((RecyclerView) a.findViewById(R.id.history_list))
                                .getChildAt(0)
                                .performClick());
        viewText("exchange_raw");
        AccessibilityNodeInfo root =
                InstrumentationRegistry.getInstrumentation()
                        .getUiAutomation()
                        .getRootInActiveWindow();
        AccessibilityNodeInfo tabs =
                root.findAccessibilityNodeInfosByViewId(
                                BuildConfig.APPLICATION_ID + ":id/exchange_tabs")
                        .get(0);
        for (var node : tabs.findAccessibilityNodeInfosByText("Response"))
            if (node.isClickable()) {
                node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                return;
            }
        // A TabLayout label can be the child of the clickable tab.
        for (var node : tabs.findAccessibilityNodeInfosByText("Response"))
            if (node.getParent() != null && node.getParent().isClickable()) {
                node.getParent().performAction(AccessibilityNodeInfo.ACTION_CLICK);
                return;
            }
        fail("Response tab is unavailable");
    }

    @Test
    public void abandonedConnectDoesNotPublishANullTlsError() throws Exception {
        String previous = session.error;
        try (Socket client = new Socket("127.0.0.1", session.engine.port())) {
            client.setSoTimeout(3000);
            client.getOutputStream()
                    .write(
                            "CONNECT localhost:443 HTTP/1.1\r\nHost: localhost:443\r\n\r\n"
                                    .getBytes(StandardCharsets.US_ASCII));
            assertTrue(readHead(client.getInputStream()).line().contains("200"));
        }
        Thread.sleep(700);
        assertEquals(previous, session.error);
    }

    @Test
    public void invalidTlsReportsTheHostWithoutPayload() throws Exception {
        try (Socket client = new Socket("127.0.0.1", session.engine.port())) {
            client.setSoTimeout(3000);
            client.getOutputStream()
                    .write(
                            "CONNECT localhost:443 HTTP/1.1\r\nHost: localhost:443\r\n\r\n"
                                    .getBytes(StandardCharsets.US_ASCII));
            assertTrue(readHead(client.getInputStream()).line().contains("200"));
            // GET inside CONNECT is also valid for a plaintext WebSocket tunnel.
            client.getOutputStream()
                    .write(
                            "POST /private-token HTTP/1.1\r\n\r\n"
                                    .getBytes(StandardCharsets.US_ASCII));
            long end = System.currentTimeMillis() + 3000;
            while (!session.error.startsWith("TLS handshake") && System.currentTimeMillis() < end)
                Thread.sleep(20);
            assertEquals("TLS handshake (localhost:443): Client sent non-TLS data", session.error);
        }
    }

    @Test
    public void earlyClientHelloSurvivesTheConnectTransition() throws Exception {
        javax.net.ssl.SSLEngine tls =
                javax.net.ssl.SSLContext.getDefault().createSSLEngine("localhost", 443);
        TlsSupport.configure(tls, true, "http/1.1");
        tls.beginHandshake();
        java.nio.ByteBuffer hello =
                java.nio.ByteBuffer.allocate(tls.getSession().getPacketBufferSize());
        tls.wrap(java.nio.ByteBuffer.allocate(0), hello);
        hello.flip();
        assertTrue(hello.hasRemaining());
        ByteArrayOutputStream packet = new ByteArrayOutputStream();
        packet.write(
                "CONNECT localhost:443 HTTP/1.1\r\nHost: localhost:443\r\n\r\n"
                        .getBytes(StandardCharsets.US_ASCII));
        byte[] bytes = new byte[hello.remaining()];
        hello.get(bytes);
        packet.write(bytes);
        try (Socket client = new Socket("127.0.0.1", session.engine.port())) {
            client.setSoTimeout(3000);
            client.getOutputStream().write(packet.toByteArray());
            assertTrue(readHead(client.getInputStream()).line().contains("200"));
            assertEquals(22, client.getInputStream().read());
        } finally {
            tls.closeOutbound();
        }
    }

    @Test
    public void disconnectedClientKeepsTheCapturedResponseOnDiskAndInDetails() throws Exception {
        ExecutorService io = Executors.newSingleThreadExecutor();
        CountDownLatch received = new CountDownLatch(1), release = new CountDownLatch(1);
        byte[] body = new byte[256 * 1024];
        Arrays.fill(body, (byte) 'R');
        byte[] marker = "captured-server-response".getBytes(StandardCharsets.UTF_8);
        System.arraycopy(marker, 0, body, 0, marker.length);
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            Future<?> upstream =
                    io.submit(
                            () -> {
                                try (Socket s = server.accept()) {
                                    readHead(s.getInputStream());
                                    received.countDown();
                                    assertTrue(release.await(8, TimeUnit.SECONDS));
                                    writeResponse(
                                            s.getOutputStream(),
                                            new Response(
                                                    200,
                                                    "OK",
                                                    List.of(
                                                            new Header(
                                                                    "Content-Type", "text/plain")),
                                                    body),
                                            false);
                                }
                                return null;
                            });
            try (Socket browser = new Socket("127.0.0.1", session.engine.port())) {
                browser.getOutputStream()
                        .write(
                                ("GET http://127.0.0.1:"
                                                + server.getLocalPort()
                                                + "/cancelled HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
                                        .getBytes(StandardCharsets.US_ASCII));
                browser.getOutputStream().flush();
                assertTrue(received.await(8, TimeUnit.SECONDS));
                browser.setSoLinger(true, 0);
            }
            release.countDown();
            upstream.get(8, TimeUnit.SECONDS);
            long end = System.currentTimeMillis() + 8000;
            while (System.currentTimeMillis() < end
                    && session.history().stream()
                            .noneMatch(x -> x.state().equals("Client disconnected")))
                Thread.sleep(50);
            Exchange summary =
                    session.history().stream()
                            .filter(x -> x.state().equals("Client disconnected"))
                            .findFirst()
                            .orElseThrow();
            Exchange saved =
                    session.exchange(session.projectId(), summary.id()).get(10, TimeUnit.SECONDS);
            assertEquals(200, saved.response().status());
            assertArrayEquals(body, saved.response().body());
            assertTrue(saved.error().contains("Response captured"));
            openHistoryResponse();
            var ui = InstrumentationRegistry.getInstrumentation().getUiAutomation();
            var root = ui.getRootInActiveWindow();
            assertNotNull(root);
            assertTrue(
                    root.findAccessibilityNodeInfosByViewId(
                                    BuildConfig.APPLICATION_ID + ":id/exchange_diagnostics")
                            .isEmpty());
            var options =
                    root.findAccessibilityNodeInfosByViewId(
                            BuildConfig.APPLICATION_ID + ":id/exchange_send_to");
            assertFalse(options.isEmpty());
            assertTrue(options.get(0).performAction(AccessibilityNodeInfo.ACTION_CLICK));
            RepeaterUi.click("Connection details");
            String detail = viewText("exchange_connection_detail_text");
            assertTrue(detail.contains("Response capture: Complete"));
            assertTrue(detail.contains("browser disconnected"));
            assertTrue(detail.contains(saved.error()));
            RepeaterUi.click("Close");
            String raw = awaitRaw("HTTP/1.1 200 OK");
            assertTrue(raw.startsWith("HTTP/1.1 200 OK"));
            assertTrue(raw.contains("captured-server-response"));
        } finally {
            release.countDown();
            io.shutdownNow();
        }
    }

    @Test
    public void upstreamRefusalExplainsThatNoHttpResponseExists() throws Exception {
        int port;
        try (ServerSocket closed = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = closed.getLocalPort();
        }
        Exchange result =
                session.engine.replay(
                        new Request(
                                "GET",
                                uri("http://127.0.0.1:" + port + "/unavailable"),
                                List.of(),
                                new byte[0]));
        session.flush().get(10, TimeUnit.SECONDS);
        assertEquals("Error", result.state());
        assertNull(result.response());
        openHistoryResponse();
        assertTrue(viewText("exchange_diagnostics").startsWith("Upstream request failed:"));
        assertTrue(
                awaitRaw("No upstream HTTP response is available for this request.")
                        .startsWith("No upstream HTTP response is available for this request."));
    }

    @Test
    public void webViewCanRenderBeforeResponseEndsAndHistoryKeepsTheWholeBody() throws Exception {
        ExecutorService io = Executors.newSingleThreadExecutor();
        CountDownLatch release = new CountDownLatch(1);
        String
                first =
                        "<!doctype html><html><head><meta name='viewport' content='width=device-width,initial-scale=1'></head><body><h1>Streaming ready</h1><script>document.title='Early frame';</script>"
                                + " ".repeat(8192),
                last = "<p>Complete response</p></body></html>";
        byte[] complete = (first + last).getBytes(StandardCharsets.UTF_8);
        try (ServerSocket server = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            Future<?> served =
                    io.submit(
                            () -> {
                                try (Socket socket = server.accept()) {
                                    readHead(socket.getInputStream());
                                    socket.getOutputStream()
                                            .write(
                                                    ("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: "
                                                                    + complete.length
                                                                    + "\r\nConnection: close\r\n\r\n"
                                                                    + first)
                                                            .getBytes(StandardCharsets.UTF_8));
                                    socket.getOutputStream().flush();
                                    assertTrue(release.await(10, TimeUnit.SECONDS));
                                    socket.getOutputStream()
                                            .write(last.getBytes(StandardCharsets.UTF_8));
                                    socket.getOutputStream().flush();
                                }
                                return null;
                            });
            scenario = ActivityScenario.launch(MainActivity.class);
            String url = "http://127.0.0.1:" + server.getLocalPort() + "/progressive";
            scenario.onActivity(
                    a -> {
                        ((BottomNavigationView) a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_browser);
                        android.widget.EditText input = a.findViewById(R.id.address);
                        input.setText(url);
                        input.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_GO);
                    });
            java.util.concurrent.atomic.AtomicBoolean rendered =
                    new java.util.concurrent.atomic.AtomicBoolean();
            long end = System.currentTimeMillis() + 8000;
            while (!rendered.get() && System.currentTimeMillis() < end) {
                scenario.onActivity(
                        a ->
                                rendered.set(
                                        a.browserTabs.active().title.equals("Early frame")
                                                && a.browserTabs.active().loading));
                Thread.sleep(30);
            }
            assertTrue("WebView waited for the complete response", rendered.get());
            release.countDown();
            served.get(6, TimeUnit.SECONDS);
            end = System.currentTimeMillis() + 8000;
            Exchange found = null;
            while (found == null && System.currentTimeMillis() < end) {
                found =
                        session.history().stream()
                                .filter(
                                        x ->
                                                x.request().uri().getPath().equals("/progressive")
                                                        && x.state().equals("Completed"))
                                .findFirst()
                                .orElse(null);
                Thread.sleep(30);
            }
            assertNotNull(found);
            assertArrayEquals(
                    complete,
                    session.exchange(session.projectId(), found.id())
                            .get(10, TimeUnit.SECONDS)
                            .response()
                            .body());
        } finally {
            release.countDown();
            io.shutdownNow();
        }
    }
}

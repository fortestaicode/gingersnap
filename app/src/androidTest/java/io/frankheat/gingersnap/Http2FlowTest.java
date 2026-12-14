package io.frankheat.gingersnap;

import android.content.Context;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.tabs.TabLayout;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.*;
import org.junit.*;
import java.net.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.*;

public class Http2FlowTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();
    private Session session;
    private ActivityScenario<MainActivity> scenario;
    private Http2Fixture origin;

    @Before
    public void setup() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        context.getSharedPreferences("MainActivity", 0)
                .edit()
                .putBoolean("introduced", true)
                .commit();
        session = Session.get(context);
        session.ready.get(20, TimeUnit.SECONDS);
        origin =
                new Http2Fixture(
                        session.ca.context("127.0.0.1"),
                        (ctx, request) -> {
                            byte[] html =
                                    "<!doctype html><title>HTTP/2 fixture</title><p>HTTP/2 browser test</p>"
                                            .getBytes(StandardCharsets.UTF_8);
                            var response =
                                    new DefaultFullHttpResponse(
                                            HttpVersion.HTTP_1_1,
                                            HttpResponseStatus.OK,
                                            Unpooled.wrappedBuffer(html));
                            response.headers().add("content-type", "text/html; charset=utf-8");
                            response.trailingHeaders().add("x-http2-fixture", "kept");
                            ctx.writeAndFlush(response);
                        });
        scenario = ActivityScenario.launch(MainActivity.class);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    @After
    public void cleanup() {
        if (scenario != null) scenario.close();
        if (origin != null) origin.close();
    }

    private void screenshot(String name) throws Exception {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(200);
        android.graphics.Bitmap bitmap =
                InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (var stream =
                new FileOutputStream(
                        new File(
                                InstrumentationRegistry.getInstrumentation()
                                        .getTargetContext()
                                        .getCacheDir(),
                                name))) {
            assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, stream));
        } finally {
            bitmap.recycle();
        }
    }

    private String url(String path) {
        return "https://127.0.0.1:" + origin.port() + path;
    }

    private Exchange awaitCapture(String path, String source) throws Exception {
        for (int i = 0; i < 200; i++) {
            for (Exchange value : session.history())
                if (value.request().uri().getPath().equals(path) && value.source().equals(source)) {
                    if (value.state().equals("Error")) fail(value.error());
                    if (value.state().equals("Completed")) {
                        session.flush().get(10, TimeUnit.SECONDS);
                        return session.exchange(session.projectId(), value.id())
                                .get(10, TimeUnit.SECONDS);
                    }
                }
            Thread.sleep(50);
        }
        throw new AssertionError("Missing completed capture " + path + ": " + session.history());
    }

    @Test
    public void webViewNegotiatesHttp2AndInterceptForwardsItWithoutDowngrading() throws Exception {
        session.engine.setIntercept(true);
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_browser);
                    EditText address = a.findViewById(R.id.address);
                    address.setText(url("/browser"));
                    address.onEditorAction(EditorInfo.IME_ACTION_GO);
                });
        Pending waiting = null;
        for (int i = 0; i < 200 && waiting == null; i++) {
            for (Pending item : session.engine.pending())
                if (item.exchange().request().uri().getPath().equals("/browser")) {
                    waiting = item;
                    break;
                }
            Thread.sleep(50);
        }
        assertNotNull("WebView did not reach interception", waiting);
        assertEquals(Protocol.HTTP_2, waiting.exchange().request().protocol());
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_tools);
                    ((TabLayout) a.findViewById(R.id.tool_tabs)).getTabAt(1).select();
                });
        Thread.sleep(300);
        scenario.onActivity(
                a ->
                        assertTrue(
                                ((EditText) a.findViewById(R.id.intercept_raw))
                                        .getText()
                                        .toString()
                                        .contains("HTTP/2")));
        screenshot("http2-intercept.png");
        session.engine.setIntercept(false);
        Exchange captured = awaitCapture("/browser", "Browser");
        assertEquals(Protocol.HTTP_2, captured.request().protocol());
        assertEquals(Protocol.HTTP_2, captured.response().protocol());
        assertEquals("kept", header(captured.response().trailers(), "x-http2-fixture"));
        assertTrue(captured.sequenceNumber() > 0);
    }

    @Test
    public void repeaterChoosesProtocolFromTheFirstLineAndKeepsHttp2AfterRecreation()
            throws Exception {
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_tools);
                    ((TabLayout) a.findViewById(R.id.tool_tabs)).getTabAt(2).select();
                    ((RequestDestinationView) a.findViewById(R.id.repeater_url))
                            .setText(url("/repeater"));
                    ((EditText) a.findViewById(R.id.repeater_raw))
                            .setText(
                                    "POST /repeater HTTP/2\nHost: ignored\nContent-Type: text/plain\n\nbody");
                    a.findViewById(R.id.replay_send).performClick();
                });
        Exchange h2 = awaitCapture("/repeater", "Repeater");
        assertEquals(Protocol.HTTP_2, h2.request().protocol());
        assertEquals(Protocol.HTTP_2, h2.response().protocol());
        assertArrayEquals("body".getBytes(), h2.request().body());
        for (int i = 0; i < 80; i++) {
            final boolean[] ready = {false};
            scenario.onActivity(a -> ready[0] = a.findViewById(R.id.replay_send).isEnabled());
            if (ready[0]) break;
            Thread.sleep(50);
        }
        screenshot("http2-repeater.png");
        scenario.recreate();
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        scenario.onActivity(
                a -> {
                    assertTrue(
                            ((EditText) a.findViewById(R.id.repeater_raw))
                                    .getText()
                                    .toString()
                                    .contains("HTTP/2"));
                    assertTrue(
                            ((android.widget.TextView) a.findViewById(R.id.repeater_response))
                                    .getText()
                                    .toString()
                                    .contains("HTTP/2 200"));
                });
        try (ServerSocket http1 = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            CompletableFuture<Void> served =
                    CompletableFuture.runAsync(
                            () -> {
                                try (Socket socket = http1.accept()) {
                                    socket.setSoTimeout(5000);
                                    Head head = readHead(socket.getInputStream());
                                    readBody(socket.getInputStream(), head.headers(), false);
                                    writeResponse(
                                            socket.getOutputStream(),
                                            new Response(
                                                    200,
                                                    "OK",
                                                    List.of(
                                                            new Header(
                                                                    "Content-Type", "text/plain")),
                                                    "http1".getBytes()),
                                            false);
                                } catch (Exception e) {
                                    throw new CompletionException(e);
                                }
                            });
            scenario.onActivity(
                    a -> {
                        ((RequestDestinationView) a.findViewById(R.id.repeater_url))
                                .setText("http://127.0.0.1:" + http1.getLocalPort() + "/http1");
                        ((EditText) a.findViewById(R.id.repeater_raw))
                                .setText("GET /http1 HTTP/1.1\n\n");
                        a.findViewById(R.id.replay_send).performClick();
                    });
            Exchange h1 = awaitCapture("/http1", "Repeater");
            assertEquals(Protocol.HTTP_1_1, h1.request().protocol());
            assertEquals(Protocol.HTTP_1_1, h1.response().protocol());
            served.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    public void rotatingDuringAnHttpsHttp2ResponseKeepsTheConnectionAndDocument() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        origin.close();
        origin =
                new Http2Fixture(
                        session.ca.context("127.0.0.1"),
                        (ctx, request) -> {
                            var head =
                                    new DefaultHttpResponse(
                                            HttpVersion.HTTP_1_1, HttpResponseStatus.OK);
                            head.headers().set("content-type", "text/html; charset=utf-8");
                            ctx.write(head);
                            String first =
                                    "<!doctype html><html><head><meta name='viewport' content='width=device-width,initial-scale=1'><title>Rotating response</title></head><body><input id='draft'><script>window.rotationToken='still here';</script>"
                                            + " ".repeat(8192);
                            ctx.writeAndFlush(
                                    new DefaultHttpContent(
                                            Unpooled.wrappedBuffer(
                                                    first.getBytes(StandardCharsets.UTF_8))));
                            CompletableFuture.runAsync(
                                    () -> {
                                        try {
                                            if (release.await(15, TimeUnit.SECONDS))
                                                ctx.executor()
                                                        .execute(
                                                                () ->
                                                                        ctx.writeAndFlush(
                                                                                new DefaultLastHttpContent(
                                                                                        Unpooled
                                                                                                .wrappedBuffer(
                                                                                                        "<p>Finished</p></body></html>"
                                                                                                                .getBytes(
                                                                                                                        StandardCharsets
                                                                                                                                .UTF_8)))));
                                        } catch (InterruptedException e) {
                                            Thread.currentThread().interrupt();
                                        }
                                    });
                        });
        java.util.concurrent.atomic.AtomicReference<MainActivity> activity =
                new java.util.concurrent.atomic.AtomicReference<>();
        java.util.concurrent.atomic.AtomicReference<android.webkit.WebView> view =
                new java.util.concurrent.atomic.AtomicReference<>();
        scenario.onActivity(activity::set);
        int requested = activity.get().getRequestedOrientation();
        ProxyEngine engine = session.engine;
        try {
            Thread.sleep(300);
            scenario.onActivity(
                    a -> {
                        ((BottomNavigationView) a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_browser);
                        EditText address = a.findViewById(R.id.address);
                        address.setText(url("/rotating"));
                        address.onEditorAction(EditorInfo.IME_ACTION_GO);
                    });
            long end = System.currentTimeMillis() + 8000;
            java.util.concurrent.atomic.AtomicBoolean ready =
                    new java.util.concurrent.atomic.AtomicBoolean();
            while (!ready.get() && System.currentTimeMillis() < end) {
                scenario.onActivity(
                        a ->
                                ready.set(
                                        a.browserTabs.active().loading
                                                && a.browserTabs
                                                        .active()
                                                        .title
                                                        .equals("Rotating response")));
                Thread.sleep(30);
            }
            assertTrue("Progressive page did not appear: " + session.error, ready.get());
            scenario.onActivity(a -> view.set(a.browserTabs.active().view));
            int first = activity.get().getResources().getConfiguration().orientation,
                    other =
                            first == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                                    ? android.content.res.Configuration.ORIENTATION_PORTRAIT
                                    : android.content.res.Configuration.ORIENTATION_LANDSCAPE;
            for (int direction : new int[] {other, first}) {
                scenario.onActivity(
                        a ->
                                a.setRequestedOrientation(
                                        direction
                                                        == android.content.res.Configuration
                                                                .ORIENTATION_LANDSCAPE
                                                ? android.content.pm.ActivityInfo
                                                        .SCREEN_ORIENTATION_LANDSCAPE
                                                : android.content.pm.ActivityInfo
                                                        .SCREEN_ORIENTATION_PORTRAIT));
                Thread.sleep(500);
                scenario.onActivity(
                        a -> {
                            assertSame(activity.get(), a);
                            assertEquals(
                                    direction, a.getResources().getConfiguration().orientation);
                            assertSame(view.get(), a.browserTabs.active().view);
                            assertTrue(a.browserTabs.active().loading);
                        });
                assertSame(engine, session.engine);
            }
            CountDownLatch evaluated = new CountDownLatch(1);
            java.util.concurrent.atomic.AtomicReference<String> token =
                    new java.util.concurrent.atomic.AtomicReference<>();
            scenario.onActivity(
                    a ->
                            a.browserTabs
                                    .active()
                                    .view
                                    .evaluateJavascript(
                                            "window.rotationToken",
                                            v -> {
                                                token.set(v);
                                                evaluated.countDown();
                                            }));
            assertTrue(evaluated.await(3, TimeUnit.SECONDS));
            assertEquals("\"still here\"", token.get());
            assertEquals(
                    1, origin.requests.stream().filter(r -> r.uri().equals("/rotating")).count());
            release.countDown();
            Exchange saved = awaitCapture("/rotating", "Browser");
            assertEquals(Protocol.HTTP_2, saved.response().protocol());
            assertTrue(
                    new String(saved.response().body(), StandardCharsets.UTF_8)
                            .contains("Finished"));
            assertFalse(session.error, session.error.startsWith("TLS handshake"));
        } finally {
            release.countDown();
            scenario.onActivity(a -> a.setRequestedOrientation(requested));
        }
    }

    @Test
    public void notificationTapsKeepAnActiveHttpsHttp2ResponseAndItsDocument() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        origin.close();
        origin =
                new Http2Fixture(
                        session.ca.context("127.0.0.1"),
                        (ctx, request) -> {
                            var head =
                                    new DefaultHttpResponse(
                                            HttpVersion.HTTP_1_1, HttpResponseStatus.OK);
                            head.headers().set("content-type", "text/html; charset=utf-8");
                            ctx.write(head);
                            String first =
                                    "<!doctype html><title>Notification stream</title><script>window.notificationToken='retained';</script>"
                                            + " ".repeat(8192);
                            ctx.writeAndFlush(
                                    new DefaultHttpContent(
                                            Unpooled.wrappedBuffer(
                                                    first.getBytes(StandardCharsets.UTF_8))));
                            CompletableFuture.runAsync(
                                    () -> {
                                        try {
                                            if (release.await(15, TimeUnit.SECONDS))
                                                ctx.executor()
                                                        .execute(
                                                                () ->
                                                                        ctx.writeAndFlush(
                                                                                new DefaultLastHttpContent(
                                                                                        Unpooled
                                                                                                .wrappedBuffer(
                                                                                                        "<p>Finished</p>"
                                                                                                                .getBytes(
                                                                                                                        StandardCharsets
                                                                                                                                .UTF_8)))));
                                        } catch (InterruptedException e) {
                                            Thread.currentThread().interrupt();
                                        }
                                    });
                        });
        var original = new java.util.concurrent.atomic.AtomicReference<MainActivity>();
        var view = new java.util.concurrent.atomic.AtomicReference<android.webkit.WebView>();
        ProxyEngine engine = session.engine;
        try {
            Thread.sleep(300);
            scenario.onActivity(
                    a -> {
                        original.set(a);
                        ((BottomNavigationView) a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_browser);
                        EditText address = a.findViewById(R.id.address);
                        address.setText(url("/notification-stream"));
                        address.onEditorAction(EditorInfo.IME_ACTION_GO);
                    });
            long end = System.currentTimeMillis() + 8000;
            var ready = new java.util.concurrent.atomic.AtomicBoolean();
            while (!ready.get() && System.currentTimeMillis() < end) {
                scenario.onActivity(
                        a ->
                                ready.set(
                                        a.browserTabs.active().loading
                                                && a.browserTabs
                                                        .active()
                                                        .title
                                                        .equals("Notification stream")));
                Thread.sleep(30);
            }
            assertTrue("Progressive page did not appear: " + session.error, ready.get());
            scenario.onActivity(a -> view.set(a.browserTabs.active().view));
            var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
            for (int i = 0; i < 3; i++) {
                var notice =
                        Arrays.stream(
                                        context.getSystemService(
                                                        android.app.NotificationManager.class)
                                                .getActiveNotifications())
                                .filter(n -> n.getId() == 1)
                                .findFirst()
                                .orElseThrow();
                notice.getNotification().contentIntent.send();
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                Thread.sleep(150);
                scenario.onActivity(
                        a -> {
                            assertSame(original.get(), a);
                            assertSame(view.get(), a.browserTabs.active().view);
                            assertTrue(a.browserTabs.active().loading);
                        });
                assertSame(engine, session.engine);
                assertTrue(engine.running());
            }
            CountDownLatch evaluated = new CountDownLatch(1);
            var token = new java.util.concurrent.atomic.AtomicReference<String>();
            scenario.onActivity(
                    a ->
                            a.browserTabs
                                    .active()
                                    .view
                                    .evaluateJavascript(
                                            "window.notificationToken",
                                            v -> {
                                                token.set(v);
                                                evaluated.countDown();
                                            }));
            assertTrue(evaluated.await(3, TimeUnit.SECONDS));
            assertEquals("\"retained\"", token.get());
            assertEquals(
                    1,
                    origin.requests.stream()
                            .filter(r -> r.uri().equals("/notification-stream"))
                            .count());
            release.countDown();
            Exchange saved = awaitCapture("/notification-stream", "Browser");
            assertEquals(Protocol.HTTP_2, saved.response().protocol());
            assertTrue(
                    new String(saved.response().body(), StandardCharsets.UTF_8)
                            .contains("Finished"));
        } finally {
            release.countDown();
        }
    }
}

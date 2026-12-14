package io.frankheat.gingersnap;

import android.content.Context;
import android.widget.*;
import android.webkit.WebView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;

/** Device tests drive actual Material controls and the actual WebView networking stack. */
@RunWith(AndroidJUnit4.class)
public class AppFlowTest {
    @Rule public final IsolatedProjectRule isolatedProject = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;
    private Session session;
    private final List<ServerSocket> servers = new ArrayList<>();
    private final ExecutorService io = Executors.newCachedThreadPool();

    @Before
    public void setup() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE)
                .edit()
                .putBoolean("introduced", true)
                .commit();
        session = Session.get(context);
        session.ready.get(20, TimeUnit.SECONDS);
        session.engine.setIntercept(false);
        session.engine.setInterceptionPolicy(InterceptPolicy.defaults());
        if (!session.engine.running()) session.engine.start(session.proxyPort());
        scenario = ActivityScenario.launch(MainActivity.class);
        Thread.sleep(800); // Wait for asynchronous WebView proxy override to become effective.
    }

    @After
    public void teardown() throws Exception {
        session.engine.setIntercept(false);
        if (scenario != null) scenario.close();
        for (ServerSocket server : servers) server.close();
        io.shutdownNow();
    }

    private ServerSocket server() throws Exception {
        ServerSocket server = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
        servers.add(server);
        return server;
    }

    private Future<Request> response(ServerSocket server, String marker) {
        return io.submit(
                () -> {
                    try (Socket socket = server.accept()) {
                        socket.setSoTimeout(10_000);
                        InputStream in = new BufferedInputStream(socket.getInputStream());
                        Head head = readHead(in);
                        Request request = request(head, readBody(in, head.headers(), false), null);
                        byte[] body =
                                ("<!doctype html><html><head><title>Gingersnap test</title></head><body>"
                                                + marker
                                                + "</body></html>")
                                        .getBytes(StandardCharsets.UTF_8);
                        writeResponse(
                                socket.getOutputStream(),
                                new Response(
                                        200,
                                        "OK",
                                        List.of(
                                                new Header(
                                                        "Content-Type",
                                                        "text/html; charset=utf-8")),
                                        body),
                                false);
                        return request;
                    }
                });
    }

    private void navigate(String url) {
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_browser);
                    ((EditText) a.findViewById(R.id.address)).setText(url);
                    ((EditText) a.findViewById(R.id.address))
                            .onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_GO);
                });
    }

    private void tool(int index) {
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_tools);
                    ((TabLayout) a.findViewById(R.id.tool_tabs)).getTabAt(index).select();
                });
    }

    private void await(java.util.function.BooleanSupplier predicate) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
        while (System.nanoTime() < end) {
            if (predicate.getAsBoolean()) return;
            Thread.sleep(50);
        }
        fail("Condizione non raggiunta. Errore sessione: " + session.error);
    }

    @Test
    public void browserUsesProxyAndSurvivesToolSwitch() throws Exception {
        ServerSocket server = server();
        String marker = "browser-" + UUID.randomUUID();
        Future<Request> request = response(server, marker);
        String url = "http://127.0.0.1:" + server.getLocalPort() + "/browser";
        navigate(url);
        request.get(10, TimeUnit.SECONDS);
        await(
                () ->
                        session.history().stream()
                                .anyMatch(
                                        x ->
                                                x.request().uri().toString().equals(url)
                                                        && x.response() != null));
        AtomicReference<WebView> original = new AtomicReference<>();
        scenario.onActivity(a -> original.set(a.findViewById(R.id.webview)));
        tool(0);
        Thread.sleep(200);
        scenario.onActivity(
                a -> {
                    assertEquals(0, a.findViewById(R.id.history_list).getVisibility());
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_browser);
                    assertSame(original.get(), a.findViewById(R.id.webview));
                    assertEquals(url, original.get().getUrl());
                });
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<String> text = new AtomicReference<>();
        scenario.onActivity(
                a ->
                        original.get()
                                .evaluateJavascript(
                                        "document.body.innerText",
                                        value -> {
                                            text.set(value);
                                            done.countDown();
                                        }));
        assertTrue(done.await(5, TimeUnit.SECONDS));
        assertTrue(text.get().contains(marker));
    }

    @Test
    public void interceptControlEditsAndForwardsActualWebViewRequest() throws Exception {
        ServerSocket server = server();
        Future<Request> request = response(server, "intercept-ok");
        String base = "http://127.0.0.1:" + server.getLocalPort();
        tool(1);
        scenario.onActivity(
                a -> ((MaterialSwitch) a.findViewById(R.id.intercept_switch)).setChecked(true));
        navigate(base + "/before");
        await(() -> !session.engine.pending().isEmpty());
        tool(1);
        Thread.sleep(200);
        assertFalse(request.isDone());
        if (new AppSettings(InstrumentationRegistry.getInstrumentation().getTargetContext())
                        .messageTheme()
                != AppSettings.MessageTheme.PLAIN) {
            var highlighted = new java.util.concurrent.atomic.AtomicBoolean();
            await(
                    () -> {
                        scenario.onActivity(
                                a -> {
                                    var v = (TextView) a.findViewById(R.id.intercept_raw);
                                    if (v != null
                                            && v.getText() instanceof android.text.Spanned spans)
                                        highlighted.set(
                                                spans.getSpans(
                                                                        0,
                                                                        spans.length(),
                                                                        TrafficHighlighter
                                                                                .SyntaxColor.class)
                                                                .length
                                                        > 3);
                                });
                        return highlighted.get();
                    });
        }
        scenario.onActivity(
                a -> {
                    assertTrue(a.findViewById(R.id.intercept_raw).isShown());
                    ((RequestDestinationView) a.findViewById(R.id.intercept_url))
                            .setText(base + "/ignored");
                    ((EditText) a.findViewById(R.id.intercept_raw))
                            .setText(
                                    "POST /after HTTP/1.1\nHost: 127.0.0.1\nContent-Type: text/plain\n\nmodified");
                    assertTrue(a.findViewById(R.id.forward).isEnabled());
                    a.findViewById(R.id.forward).performClick();
                });
        Request actual = request.get(10, TimeUnit.SECONDS);
        assertEquals("POST", actual.method());
        assertEquals("/after", target(actual.uri()));
        assertEquals("modified", new String(actual.body(), StandardCharsets.UTF_8));
        await(() -> session.engine.pending().isEmpty());
    }

    @Test
    public void repeaterControlShowsRealResponseAndHistoryEntry() throws Exception {
        ServerSocket server = server();
        Future<Request> request = response(server, "repeater-ok");
        String url = "http://127.0.0.1:" + server.getLocalPort() + "/repeat";
        tool(2);
        scenario.onActivity(
                a -> {
                    ((RequestDestinationView) a.findViewById(R.id.repeater_url))
                            .setText(url.replace("/repeat", "/stale"));
                    ((EditText) a.findViewById(R.id.repeater_raw))
                            .setText(
                                    "POST /repeat HTTP/1.1\nContent-Type: text/plain\n\nreplay-data");
                    a.findViewById(R.id.replay_send).performClick();
                });
        assertEquals(
                "replay-data",
                new String(request.get(10, TimeUnit.SECONDS).body(), StandardCharsets.UTF_8));
        await(
                () ->
                        session.history().stream()
                                .anyMatch(
                                        x ->
                                                x.source().equals("Repeater")
                                                        && x.request().uri().toString().equals(url)
                                                        && x.response() != null));
        Thread.sleep(300);
        scenario.onActivity(
                a -> {
                    CharSequence text =
                            ((TextView) a.findViewById(R.id.repeater_response)).getText();
                    assertTrue(text.toString().contains("repeater-ok"));
                    if (new AppSettings(a).messageTheme() != AppSettings.MessageTheme.PLAIN)
                        assertTrue(
                                ((android.text.Spanned) text)
                                                .getSpans(
                                                        0,
                                                        text.length(),
                                                        TrafficHighlighter.SyntaxColor.class)
                                                .length
                                        > 3);
                });
    }

    @Test
    public void largeBodiesPersistWithoutCursorWindowOverflow() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        HistoryStore store = new HistoryStore(context, "storage-test.db");
        byte[] body = new byte[3 * 1024 * 1024];
        Arrays.fill(body, (byte) 42);
        String id = UUID.randomUUID().toString();
        ProxyEngine.Exchange exchange =
                new ProxyEngine.Exchange(
                        id,
                        System.currentTimeMillis(),
                        "Repeater",
                        new Request("POST", uri("http://example.com/large"), List.of(), body),
                        new Response(200, "OK", List.of(), body),
                        "Completed",
                        12,
                        "");
        try {
            store.save(exchange);
            List<ProxyEngine.Exchange> restored = store.load();
            assertEquals(1, restored.size());
            assertArrayEquals(body, restored.get(0).request().body());
            assertArrayEquals(body, restored.get(0).response().body());
            store.clear();
            assertTrue(store.load().isEmpty());
        } finally {
            store.close();
            context.deleteDatabase("storage-test.db");
        }
    }

    @Test
    public void repeaterDraftSurvivesActivityRecreation() throws Exception {
        tool(2);
        scenario.onActivity(
                a -> {
                    ((RequestDestinationView) a.findViewById(R.id.repeater_url))
                            .setText("https://example.org/draft");
                    ((EditText) a.findViewById(R.id.repeater_raw))
                            .setText("POST /draft HTTP/1.1\nHost: example.org\n\nbozza");
                });
        scenario.recreate();
        Thread.sleep(300);
        scenario.onActivity(
                a -> {
                    assertEquals(
                            "https://example.org/draft",
                            ((RequestDestinationView) a.findViewById(R.id.repeater_url))
                                    .getText()
                                    .toString());
                    assertTrue(
                            ((EditText) a.findViewById(R.id.repeater_raw))
                                    .getText()
                                    .toString()
                                    .endsWith("bozza"));
                    assertEquals(
                            2,
                            ((TabLayout) a.findViewById(R.id.tool_tabs)).getSelectedTabPosition());
                });
    }

    @Test
    public void oversizedUnsentEditorDraftStaysOutOfBinderStateAndSurvivesRecreation()
            throws Exception {
        String raw =
                "GET / HTTP/1.1\n"
                        + "X-Unfinished: draft data with short words\n".repeat(16000)
                        + "\n";
        tool(2);
        scenario.onActivity(
                a -> {
                    ((EditText) a.findViewById(R.id.repeater_raw)).setText(raw);
                    android.os.Bundle state = new android.os.Bundle();
                    a.onSaveInstanceState(state);
                    android.os.Parcel parcel = android.os.Parcel.obtain();
                    try {
                        parcel.writeBundle(state);
                        assertTrue(
                                "Editor text must be stored in the workspace, not Binder",
                                parcel.dataSize() < 128 * 1024);
                    } finally {
                        parcel.recycle();
                    }
                });
        scenario.recreate();
        scenario.onActivity(
                a ->
                        assertEquals(
                                raw,
                                ((EditText) a.findViewById(R.id.repeater_raw))
                                        .getText()
                                        .toString()));
    }

    @Test
    public void externalInterceptDraftSurvivesRecreationAndStillForwardsToEditedPath()
            throws Exception {
        ServerSocket origin = server();
        Future<Request> received = response(origin, "preserved-intercept");
        session.engine.setIntercept(true);
        Future<?> client =
                io.submit(
                        () -> {
                            try (Socket socket = new Socket("127.0.0.1", session.proxyPort())) {
                                socket.setSoTimeout(15000);
                                socket.getOutputStream()
                                        .write(
                                                ("GET http://127.0.0.1:"
                                                                + origin.getLocalPort()
                                                                + "/original HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
                                                        .getBytes(StandardCharsets.US_ASCII));
                                readAtMost(socket.getInputStream(), 100000);
                            }
                            return null;
                        });
        await(() -> !session.engine.pending().isEmpty());
        tool(1);
        String raw = "POST /retained?q=%2B HTTP/1.1\nContent-Type: text/plain\n\nretained draft";
        scenario.onActivity(a -> ((EditText) a.findViewById(R.id.intercept_raw)).setText(raw));
        scenario.recreate();
        scenario.onActivity(
                a -> {
                    assertEquals(
                            raw,
                            ((EditText) a.findViewById(R.id.intercept_raw)).getText().toString());
                    a.findViewById(R.id.forward).performClick();
                });
        Request actual = received.get(10, TimeUnit.SECONDS);
        assertEquals("/retained?q=%2B", target(actual.uri()));
        assertEquals("retained draft", new String(actual.body(), StandardCharsets.UTF_8));
        client.get(10, TimeUnit.SECONDS);
    }
}

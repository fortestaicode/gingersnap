package io.frankheat.gingersnap;

import android.view.ViewGroup;

import android.widget.EditText;
import android.widget.TextView;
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
import java.util.function.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.*;

@RunWith(AndroidJUnit4.class)
public class InterceptResponseTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;
    private Session session;
    private AppSettings settings;
    private InterceptPolicy original;
    private ServerSocket origin;
    private ExecutorService io;
    private final List<Socket> clients = new ArrayList<>();

    @Before
    public void setup() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        settings = new AppSettings(context);
        original = settings.interceptPolicy();
        session = Session.get(context);
        io = Executors.newCachedThreadPool();
        origin = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
        scenario = ActivityScenario.launch(MainActivity.class);
        Thread.sleep(400);
        session.engine.setInterceptionPolicy(new InterceptPolicy(false, true, ""));
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_tools);
                    ((TabLayout) a.findViewById(R.id.tool_tabs)).getTabAt(1).select();
                    ((MaterialSwitch) a.findViewById(R.id.intercept_switch)).setChecked(true);
                });
        assertTrue(session.engine.intercepting());
    }

    @After
    public void cleanup() throws Exception {
        for (Socket client : clients) client.close();
        if (session != null && session.engine != null) session.engine.setIntercept(false);
        if (scenario != null) scenario.close();
        settings.setInterceptPolicy(original);
        if (origin != null) origin.close();
        if (io != null) io.shutdownNow();
    }

    private <T> T read(Function<MainActivity, T> action) {
        AtomicReference<T> result = new AtomicReference<>();
        scenario.onActivity(a -> result.set(action.apply(a)));
        return result.get();
    }

    private void await(BooleanSupplier condition) throws Exception {
        long until = System.currentTimeMillis() + 10000;
        while (System.currentTimeMillis() < until) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(30);
        }
        fail("Intercept did not settle: " + session.error);
    }

    private Future<Request> serve(String text) {
        return serve(
                text.getBytes(StandardCharsets.UTF_8),
                List.of(
                        new Header("Content-Type", "application/json"),
                        new Header("Set-Cookie", "one=1"),
                        new Header("Set-Cookie", "two=2")));
    }

    private Future<Request> serve(byte[] body, List<Header> headers) {
        return io.submit(
                () -> {
                    try (Socket socket = origin.accept()) {
                        socket.setSoTimeout(5000);
                        Head head = readHead(socket.getInputStream());
                        Request request =
                                request(
                                        head,
                                        readBody(socket.getInputStream(), head.headers(), false),
                                        null);
                        writeResponse(
                                socket.getOutputStream(),
                                new Response(200, "OK", headers, body),
                                false);
                        return request;
                    }
                });
    }

    private Future<String> fetch(String path) throws Exception {
        Socket client = new Socket("127.0.0.1", session.engine.port());
        client.setSoTimeout(30000);
        clients.add(client);
        String url = "http://127.0.0.1:" + origin.getLocalPort() + path;
        client.getOutputStream()
                .write(
                        ("GET " + url + " HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
                                .getBytes(StandardCharsets.US_ASCII));
        return io.submit(
                () -> {
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    byte[] buffer = new byte[8192];
                    int count;
                    while ((count = client.getInputStream().read(buffer)) != -1)
                        bytes.write(buffer, 0, count);
                    return bytes.toString("UTF-8");
                });
    }

    private Pending waiting() throws Exception {
        await(() -> !session.engine.pending().isEmpty());
        return session.engine.pending().get(0);
    }

    private String editor() {
        return read(
                a -> {
                    EditText field = a.findViewById(R.id.intercept_raw);
                    return field == null ? "" : field.getText().toString();
                });
    }

    @Test
    public void responseEditorChangesStatusHeadersAndJsonAndPreservesDraftAcrossRecreation()
            throws Exception {
        Future<Request> seen = serve("{\"value\":1}");
        Future<String> result = fetch("/response-edit");
        Pending paused = waiting();
        assertTrue(paused.responseStage());
        assertEquals("/response-edit", seen.get(5, TimeUnit.SECONDS).uri().getPath());
        await(() -> editor().startsWith("HTTP/1.1 200"));
        assertFalse(result.isDone());
        String beforeFind = editor();
        scenario.onActivity(
                a -> {
                    ((ViewGroup) a.findViewById(R.id.intercept_display_options).getParent())
                            .findViewById(R.id.message_find_button)
                            .performClick();
                    ((EditText) a.findViewById(R.id.message_find_query)).setText("value");
                });
        await(
                () ->
                        read(
                                a ->
                                        "1/1"
                                                .contentEquals(
                                                        ((TextView)
                                                                        a.findViewById(
                                                                                R.id
                                                                                        .message_find_count))
                                                                .getText())));
        scenario.onActivity(a -> a.findViewById(R.id.message_find_close).performClick());
        assertEquals(beforeFind, editor());
        scenario.onActivity(
                a -> {
                    assertFalse(a.findViewById(R.id.destination_edit).isShown());
                    EditText raw = a.findViewById(R.id.intercept_raw);
                    raw.setText(
                            raw.getText()
                                    .toString()
                                    .replace("200 OK", "201 Created")
                                    .replace("\"value\": 1", "\"value\": 42")
                                    .replace("Set-Cookie: two=2", "Set-Cookie: two=changed"));
                });
        assertTrue(editor().contains("42"));
        scenario.recreate();
        await(() -> editor().contains("42"));
        assertTrue(session.engine.pending().get(0).responseStage());
        screenshot();
        scenario.onActivity(a -> a.findViewById(R.id.forward).performClick());
        String received = result.get(8, TimeUnit.SECONDS);
        assertTrue(received, received.startsWith("HTTP/1.1 201 Created"));
        assertTrue(received, received.contains("\"value\": 42"));
        assertTrue(received, received.contains("two=changed"));
        await(() -> session.engine.pending().isEmpty());
        session.flush().get(8, TimeUnit.SECONDS);
        assertTrue(
                session.history().stream()
                        .anyMatch(
                                e ->
                                        e.id().equals(paused.exchange().id())
                                                && e.response() != null
                                                && e.response().status() == 201));
    }

    @Test
    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @android.annotation.TargetApi(29)
    public void settingsOfferRequestResponseSelectionAndPersistAcrossNewEngine() throws Exception {
        scenario.onActivity(a -> a.findViewById(R.id.intercept_settings).performClick());
        java.util.function.Supplier<android.view.View> root =
                () ->
                        android.view.inspector.WindowInspector.getGlobalWindowViews().stream()
                                .filter(v -> v.findViewById(R.id.intercept_filter_apply) != null)
                                .findFirst()
                                .orElseThrow();
        scenario.onActivity(
                a -> {
                    var view = root.get();
                    var requests =
                            (MaterialSwitch)
                                    view.findViewById(R.id.intercept_request_filters)
                                            .findViewWithTag("intercept:enabled");
                    var responses =
                            (MaterialSwitch)
                                    view.findViewById(R.id.intercept_response_filters)
                                            .findViewWithTag("intercept:enabled");
                    assertFalse("Requests should initially be off", requests.isChecked());
                    assertTrue("Responses should initially be on", responses.isChecked());
                    ((MaterialSwitch)
                                    view.findViewById(R.id.intercept_request_filters)
                                            .findViewWithTag("intercept:scope"))
                            .setChecked(true);
                    ((TabLayout) view.findViewById(R.id.intercept_filter_tabs))
                            .getTabAt(1)
                            .select();
                    responses.setChecked(false);
                    assertFalse(
                            "Scope alone must not enable Apply",
                            view.findViewById(R.id.intercept_filter_apply).isEnabled());
                    ((TabLayout) view.findViewById(R.id.intercept_filter_tabs))
                            .getTabAt(0)
                            .select();
                    requests.setChecked(true);
                    assertTrue(view.findViewById(R.id.intercept_filter_apply).isEnabled());
                    view.findViewById(R.id.intercept_filter_apply).performClick();
                });
        await(
                () ->
                        session.engine.interceptionPolicy().requests()
                                && !session.engine.interceptionPolicy().responses()
                                && session.engine.interceptionPolicy().requestFilters().inScope);
        assertTrue(settings.interceptPolicy().requests());
        assertFalse(settings.interceptPolicy().responses());
        String owner = session.projectId();
        session.closeProject().get(8, TimeUnit.SECONDS);
        session.openProject(owner).get(8, TimeUnit.SECONDS);
        assertEquals(
                new InterceptPolicy(
                        true,
                        false,
                        "",
                        false,
                        ScopeRules.EMPTY,
                        InterceptFilters.ALL.withScope(true),
                        InterceptFilters.ALL),
                session.engine.interceptionPolicy());
    }

    @Test
    public void forwardingRequestThenResponseDoesNotReuseTheRequestEditorDraft() throws Exception {
        session.engine.setInterceptionPolicy(new InterceptPolicy(true, true, ""));
        serve("{\"stage\":2}");
        Future<String> result = fetch("/two-stages");
        Pending request = waiting();
        assertFalse(request.responseStage());
        await(() -> editor().startsWith("GET /two-stages"));
        scenario.onActivity(a -> a.findViewById(R.id.forward).performClick());
        await(() -> session.engine.pending().stream().anyMatch(Pending::responseStage));
        await(() -> editor().startsWith("HTTP/1.1 200"));
        assertFalse(editor().contains("GET /two-stages"));
        scenario.onActivity(a -> a.findViewById(R.id.forward).performClick());
        assertTrue(result.get(8, TimeUnit.SECONDS).contains("stage"));
    }

    @Test
    public void brotliResponseIsEditableAndForwardsDecodedEditsWithCorrectHeaders()
            throws Exception {
        serve(
                BrotliFixture.css(),
                List.of(
                        new Header("Content-Type", "text/css"),
                        new Header("Content-Encoding", "br")));
        Future<String> result = fetch("/brotli.css");
        Pending paused = waiting();
        assertTrue(paused.responseStage());
        await(() -> editor().contains("color: blue"));
        assertTrue(ResponseDraft.bodyEditable(paused.exchange().response()));
        scenario.onActivity(
                a -> {
                    EditText raw = a.findViewById(R.id.intercept_raw);
                    assertTrue(raw.isShown());
                    assertFalse(raw.getText().toString().contains("Content decoding unavailable"));
                    raw.setText(raw.getText().toString().replace("color: blue", "color: red"));
                    a.findViewById(R.id.forward).performClick();
                });
        String received = result.get(8, TimeUnit.SECONDS);
        assertFalse(received.toLowerCase(Locale.ROOT).contains("content-encoding: br"));
        assertTrue(
                received,
                received.endsWith(BrotliFixture.CSS.replace("color: blue", "color: red")));
        session.flush().get(8, TimeUnit.SECONDS);
        assertTrue(
                session.history().stream()
                        .anyMatch(
                                e ->
                                        e.id().equals(paused.exchange().id())
                                                && e.response() != null
                                                && header(
                                                                e.response().headers(),
                                                                "Content-Encoding")
                                                        .isEmpty()));
    }

    @Test
    public void largeMinifiedBrotliCssCanBeEditedAndRetainedAcrossRecreation() throws Exception {
        serve(
                BrotliFixture.largeCss(),
                List.of(
                        new Header("Content-Type", "text/css"),
                        new Header("Content-Encoding", "br")));
        Future<String> result = fetch("/large.css");
        waiting();
        await(() -> editor().endsWith(BrotliFixture.LARGE_CSS));
        await(
                () ->
                        read(
                                a ->
                                        ((androidx.recyclerview.widget.RecyclerView)
                                                                a.findViewById(
                                                                        R.id
                                                                                .intercept_editable_list))
                                                        .getChildCount()
                                                > 0));
        scenario.onActivity(
                a -> {
                    var list =
                            (androidx.recyclerview.widget.RecyclerView)
                                    a.findViewById(R.id.intercept_editable_list);
                    assertTrue(list.isShown());
                    assertFalse(a.findViewById(R.id.intercept_raw).isShown());
                    list.scrollToPosition(list.getAdapter().getItemCount() - 1);
                });
        await(
                () ->
                        read(
                                a -> {
                                    var list =
                                            (androidx.recyclerview.widget.RecyclerView)
                                                    a.findViewById(R.id.intercept_editable_list);
                                    return list.findViewHolderForAdapterPosition(
                                                    list.getAdapter().getItemCount() - 1)
                                            != null;
                                }));
        AtomicReference<String> expectedCss = new AtomicReference<>(BrotliFixture.LARGE_CSS);
        scenario.onActivity(
                a -> {
                    var list = (ChunkedMessageEditor) a.findViewById(R.id.intercept_editable_list);
                    EditText field =
                            (EditText)
                                    list.findViewHolderForAdapterPosition(
                                                    list.getAdapter().getItemCount() - 1)
                                            .itemView;
                    field.requestFocus();
                    field.setSelection(0);
                    int bodyAt;
                    try {
                        bodyAt =
                                list.selection()
                                        - RequestDraft.bodyStart(
                                                ((EditText) a.findViewById(R.id.intercept_raw))
                                                        .getText()
                                                        .toString());
                    } catch (IOException error) {
                        throw new AssertionError(error);
                    }
                    expectedCss.set(
                            BrotliFixture.LARGE_CSS.substring(0, bodyAt - 1)
                                    + BrotliFixture.LARGE_CSS.substring(bodyAt));
                    assertTrue(
                            field.onCreateInputConnection(new android.view.inputmethod.EditorInfo())
                                    .deleteSurroundingText(1, 0));
                });
        await(() -> editor().endsWith(expectedCss.get()));
        scenario.onActivity(
                a -> {
                    var list =
                            (androidx.recyclerview.widget.RecyclerView)
                                    a.findViewById(R.id.intercept_editable_list);
                    list.scrollToPosition(list.getAdapter().getItemCount() - 1);
                });
        await(
                () ->
                        read(
                                a -> {
                                    var list =
                                            (androidx.recyclerview.widget.RecyclerView)
                                                    a.findViewById(R.id.intercept_editable_list);
                                    return list.findViewHolderForAdapterPosition(
                                                    list.getAdapter().getItemCount() - 1)
                                            != null;
                                }));
        scenario.onActivity(
                a -> {
                    var list =
                            (androidx.recyclerview.widget.RecyclerView)
                                    a.findViewById(R.id.intercept_editable_list);
                    EditText field =
                            (EditText)
                                    list.findViewHolderForAdapterPosition(
                                                    list.getAdapter().getItemCount() - 1)
                                            .itemView;
                    assertTrue(field.length() <= 8192);
                    field.requestFocus();
                    field.getText().append("/* edited at end */");
                    field.setSelection(field.length());
                    field.getText().append("/* " + "p".repeat(12000) + " */");
                });
        String suffix = "/* edited at end *//* " + "p".repeat(12000) + " */";
        await(() -> editor().endsWith(suffix));
        scenario.recreate();
        await(() -> editor().endsWith(suffix));
        scenario.onActivity(
                a -> {
                    var list =
                            (androidx.recyclerview.widget.RecyclerView)
                                    a.findViewById(R.id.intercept_editable_list);
                    list.clearFocus();
                    list.scrollToPosition(0);
                });
        capture("intercept-large-response.png");
        scenario.onActivity(a -> a.findViewById(R.id.forward).performClick());
        String received = result.get(10, TimeUnit.SECONDS);
        assertTrue(received.endsWith(expectedCss.get() + suffix));
        assertFalse(received.toLowerCase(Locale.ROOT).contains("content-encoding: br"));
    }

    @Test
    public void binaryResponseHeadersAndBodyShareScrollingAndTextResponseLoadsAfterward()
            throws Exception {
        byte[] binary = {0, (byte) 255, 1, 2};
        List<Header> headers = new ArrayList<>();
        headers.add(new Header("Content-Type", "application/octet-stream"));
        for (int i = 0; i < 30; i++)
            headers.add(new Header("X-Long-" + i, "wrapped header value ".repeat(15)));
        headers.add(new Header("X-Last", "old"));
        serve(binary, headers);
        Future<String> first = fetch("/binary");
        Pending paused = waiting();
        await(() -> editor().contains("X-Last: old"));
        await(() -> read(a -> a.findViewById(R.id.intercept_raw).getHeight() > 0));
        AtomicReference<androidx.recyclerview.widget.RecyclerView> scrolling =
                new AtomicReference<>();
        scenario.onActivity(
                a -> {
                    EditText raw = a.findViewById(R.id.intercept_raw);
                    assertEquals(Integer.MAX_VALUE, raw.getMaxLines());
                    assertTrue(raw.getHeight() >= raw.getLayout().getHeight());
                    android.view.ViewParent parent = raw.getParent();
                    while (parent != null
                            && !(parent instanceof androidx.recyclerview.widget.RecyclerView))
                        parent = parent.getParent();
                    assertNotNull(
                            "Header editor must be inside the same scrolling list as the body",
                            parent);
                    scrolling.set((androidx.recyclerview.widget.RecyclerView) parent);
                    raw.setText(
                            raw.getText()
                                    .toString()
                                    .replace("X-Last: old", "X-Last: changed\nX-New: added"));
                    scrolling.get().scrollToPosition(1);
                });
        await(
                () ->
                        read(
                                a ->
                                        a.findViewById(R.id.intercept_request)
                                                instanceof NumberedMessageTextView));
        scenario.onActivity(
                a -> {
                    NumberedMessageTextView body = a.findViewById(R.id.intercept_request);
                    assertTrue(body.getText().toString().contains("·ÿ"));
                    assertEquals(38, body.numberForVisualLine(0));
                    a.findViewById(R.id.forward).performClick();
                });
        assertTrue(first.get(8, TimeUnit.SECONDS).contains("X-Last: changed"));
        session.flush().get(8, TimeUnit.SECONDS);
        assertArrayEquals(
                binary,
                session.exchange(session.projectId(), paused.exchange().id())
                        .get(8, TimeUnit.SECONDS)
                        .response()
                        .body());
        serve("{\"afterBinary\":true}");
        Future<String> second = fetch("/after-binary");
        await(
                () ->
                        read(
                                a -> {
                                    EditText raw = a.findViewById(R.id.intercept_raw);
                                    return raw != null
                                            && raw.getText().toString().contains("afterBinary");
                                }));
        scenario.onActivity(a -> a.findViewById(R.id.forward).performClick());
        assertTrue(second.get(8, TimeUnit.SECONDS).contains("afterBinary"));
    }

    @Test
    public void readOnlyNoticeShowsTheActualReasonAndClearsForEditableResponses() throws Exception {
        ByteArrayOutputStream packed = new ByteArrayOutputStream();
        try (var gzip = new java.util.zip.GZIPOutputStream(packed)) {
            gzip.write("x".repeat(RequestDraft.EDIT_LIMIT + 1).getBytes(StandardCharsets.UTF_8));
        }
        byte[][] bodies = {
            packed.toByteArray(), new byte[] {0, (byte) 255}, new byte[] {1, 2}, new byte[] {1, 2}
        };
        String[] encodings = {"gzip", "", "zstd", "gzip"},
                expected =
                        {
                            "1 MiB editing limit",
                            "binary content",
                            "unsupported Content-Encoding (zstd)",
                            "could not decode gzip content"
                        };
        for (int i = 0; i < bodies.length; i++) {
            List<Header> headers = new ArrayList<>();
            headers.add(new Header("Content-Type", "application/octet-stream"));
            if (!encodings[i].isEmpty()) headers.add(new Header("Content-Encoding", encodings[i]));
            serve(bodies[i], headers);
            Future<String> result = fetch("/read-only-" + i);
            waiting();
            String reason = expected[i];
            await(
                    () ->
                            read(
                                    a -> {
                                        android.widget.TextView notice =
                                                a.findViewById(R.id.message_body_notice);
                                        return notice != null
                                                && notice.isShown()
                                                && notice.getText().toString().contains(reason);
                                    }));
            scenario.onActivity(a -> a.findViewById(R.id.forward).performClick());
            result.get(8, TimeUnit.SECONDS);
        }
        serve("{\"editable\":true}");
        Future<String> editable = fetch("/editable");
        waiting();
        await(() -> editor().contains("editable"));
        scenario.onActivity(
                a -> {
                    assertFalse(a.findViewById(R.id.message_body_notice).isShown());
                    a.findViewById(R.id.forward).performClick();
                });
        assertTrue(editable.get(8, TimeUnit.SECONDS).contains("editable"));
    }

    @Test
    public void pendingQueueRemainsAccessibleWhileEditingAndScrollingMessages() throws Exception {
        serve("{\"items\":[" + "\"item\",".repeat(500) + "\"last\"]}");
        fetch("/scroll-normal");
        waiting();
        await(() -> editor().contains("last"));
        serve(
                BrotliFixture.largeCss(),
                List.of(
                        new Header("Content-Type", "text/css"),
                        new Header("Content-Encoding", "br")));
        fetch("/scroll-chunks");
        await(() -> session.engine.pending().size() == 2);
        await(
                () ->
                        read(
                                a ->
                                        ((com.google.android.material.button.MaterialButton)
                                                        a.findViewById(R.id.intercept_queue_picker))
                                                .getText()
                                                .toString()
                                                .startsWith("Response ")));
        scenario.onActivity(
                a -> {
                    EditText raw = a.findViewById(R.id.intercept_raw);
                    assertTrue(raw.isShown());
                    raw.requestFocus();
                    raw.setText(raw.getText().toString().replace("\"last\"", "\"changed\""));
                    raw.setSelection(raw.length() / 2);
                    raw.scrollTo(0, raw.getLineHeight() * 50);
                });
        await(() -> read(a -> a.findViewById(R.id.intercept_raw).getScrollY() > 0));
        capture("intercept-edit-scroll.png");
        assertPendingQueueVisible();
        RepeaterUi.pending(scenario, 2);
        await(
                () ->
                        read(
                                a -> {
                                    var list =
                                            (androidx.recyclerview.widget.RecyclerView)
                                                    a.findViewById(R.id.intercept_editable_list);
                                    return list.isShown() && list.getChildCount() > 0;
                                }));
        scenario.onActivity(
                a -> {
                    var list =
                            (androidx.recyclerview.widget.RecyclerView)
                                    a.findViewById(R.id.intercept_editable_list);
                    list.getChildAt(0).requestFocus();
                });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        scenario.onActivity(
                a ->
                        ((androidx.recyclerview.widget.RecyclerView)
                                        a.findViewById(R.id.intercept_editable_list))
                                .scrollToPosition(3));
        await(
                () ->
                        read(
                                a ->
                                        ((androidx.recyclerview.widget.LinearLayoutManager)
                                                                ((androidx.recyclerview.widget
                                                                                        .RecyclerView)
                                                                                a.findViewById(
                                                                                        R.id
                                                                                                .intercept_editable_list))
                                                                        .getLayoutManager())
                                                        .findFirstVisibleItemPosition()
                                                >= 2));
        assertPendingQueueVisible();
        RepeaterUi.pending(scenario, 1);
        await(() -> editor().contains("changed"));
        assertPendingQueueVisible();
        assertEquals(2, session.engine.pending().size());
        navigateFromVisibleBar(true);
        navigateFromVisibleBar(false);
        await(() -> editor().contains("changed"));
        assertPendingQueueVisible();
    }

    @Test
    public void navigationRemainsAvailableWhileEditingRepeaterAndRetainsDraft() throws Exception {
        scenario.onActivity(
                a -> {
                    ((TabLayout) a.findViewById(R.id.tool_tabs)).getTabAt(2).select();
                    EditText raw = a.findViewById(R.id.repeater_raw);
                    raw.setText("POST /draft HTTP/1.1\nHost: example.com\n\nretained draft");
                    raw.requestFocus();
                });
        assertNavigationVisible();
        navigateFromVisibleBar(true);
        navigateFromVisibleBar(false);
        scenario.onActivity(
                a -> {
                    assertTrue(
                            ((EditText) a.findViewById(R.id.repeater_raw))
                                    .getText()
                                    .toString()
                                    .endsWith("retained draft"));
                    assertEquals(
                            2,
                            ((TabLayout) a.findViewById(R.id.tool_tabs)).getSelectedTabPosition());
                });
        assertNavigationVisible();
    }

    private void navigateFromVisibleBar(boolean browser) throws Exception {
        assertNavigationVisible();
        scenario.onActivity(
                a -> {
                    int target =
                            AdaptiveLayout.useRail(a)
                                    ? browser ? R.id.rail_browser : R.id.rail_tools
                                    : browser ? R.id.nav_browser : R.id.nav_tools;
                    assertTrue(a.findViewById(target).isShown());
                    assertTrue(a.findViewById(target).performClick());
                });
        await(
                () ->
                        read(
                                a ->
                                        browser
                                                ? a.findViewById(R.id.address).isShown()
                                                : a.findViewById(R.id.tool_tabs).isShown()));
        assertNavigationVisible();
    }

    private void assertNavigationVisible() {
        scenario.onActivity(
                a -> {
                    android.view.View navigation =
                            a.findViewById(
                                    AdaptiveLayout.useRail(a)
                                            ? R.id.navigation_rail
                                            : R.id.navigation);
                    assertTrue(
                            "Browser/Tools/Settings navigation must remain visible while editing",
                            navigation.isShown());
                    android.graphics.Rect visible = new android.graphics.Rect();
                    assertTrue(navigation.getGlobalVisibleRect(visible));
                    assertTrue(visible.height() > 0 && visible.width() > 0);
                });
    }

    private void assertPendingQueueVisible() {
        assertNavigationVisible();
        scenario.onActivity(
                a -> {
                    android.view.View queue = a.findViewById(R.id.intercept_queue_picker);
                    assertTrue("Pending queue must remain visible while editing", queue.isShown());
                    android.graphics.Rect visible = new android.graphics.Rect();
                    assertTrue(
                            "Pending queue must remain on screen",
                            queue.getGlobalVisibleRect(visible));
                    assertTrue(
                            "Pending queue must not be clipped",
                            visible.height() >= queue.getHeight() - 1);
                    assertTrue(a.findViewById(R.id.intercept_settings).isShown());
                    assertTrue(
                            "Editor options must remain reachable",
                            a.findViewById(R.id.intercept_editor_options).isShown());
                });
    }

    private void screenshot() throws Exception {
        capture("intercept-response.png");
    }

    private void capture(String filename) throws Exception {
        await(() -> read(a -> a.hasWindowFocus()));
        Thread.sleep(400);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        var bitmap =
                InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (var output =
                new FileOutputStream(
                        new File(
                                InstrumentationRegistry.getInstrumentation()
                                        .getTargetContext()
                                        .getCacheDir(),
                                filename))) {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output);
        } finally {
            bitmap.recycle();
        }
    }
}

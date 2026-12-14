package io.frankheat.gingersnap;

import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.*;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.GZIPOutputStream;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class InlineMessageFlowTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();
    private Session session;
    private ActivityScenario<MainActivity> scenario;

    @Before
    public void setup() {
        session = Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        var ui = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        var info = ui.getServiceInfo();
        info.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
        ui.setServiceInfo(info);
    }

    @After
    public void cleanup() {
        if (scenario != null) scenario.close();
    }

    private void click(String id, String text) throws Exception {
        for (int i = 0; i < 100; i++) {
            var root =
                    InstrumentationRegistry.getInstrumentation()
                            .getUiAutomation()
                            .getRootInActiveWindow();
            if (root != null) {
                var nodes =
                        id == null
                                ? root.findAccessibilityNodeInfosByText(text)
                                : root.findAccessibilityNodeInfosByViewId(
                                        BuildConfig.APPLICATION_ID + ":id/" + id);
                for (var n : nodes) {
                    n.performAction(
                            AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN
                                    .getId());
                    if (text != null
                            && !text.contentEquals(Objects.toString(n.getText(), ""))
                            && !text.contentEquals(Objects.toString(n.getContentDescription(), "")))
                        continue;
                    for (var v = n; v != null; v = v.getParent())
                        if (v.isClickable()
                                && v.isEnabled()
                                && v.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return;
                }
            }
            Thread.sleep(50);
        }
        throw new AssertionError("Missing control " + id + " / " + text);
    }

    private String raw() throws Exception {
        for (int i = 0; i < 160; i++) {
            var root =
                    InstrumentationRegistry.getInstrumentation()
                            .getUiAutomation()
                            .getRootInActiveWindow();
            if (root != null) {
                var n =
                        root.findAccessibilityNodeInfosByViewId(
                                BuildConfig.APPLICATION_ID + ":id/exchange_response");
                if (n.isEmpty())
                    n =
                            root.findAccessibilityNodeInfosByViewId(
                                    BuildConfig.APPLICATION_ID + ":id/exchange_raw");
                if (!n.isEmpty()) {
                    String text = n.get(0).getText().toString();
                    if (!text.startsWith("Loading")) return text;
                }
            }
            Thread.sleep(50);
        }
        throw new AssertionError("No inline message");
    }

    private void mode(String name) throws Exception {
        RepeaterUi.mode(scenario, R.id.exchange_send_to, name);
        Thread.sleep(150);
        raw();
    }

    private void screenshot(String name) throws Exception {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(250);
        var bitmap =
                InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (var out =
                new FileOutputStream(
                        new File(
                                InstrumentationRegistry.getInstrumentation()
                                        .getTargetContext()
                                        .getCacheDir(),
                                name))) {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
        } finally {
            bitmap.recycle();
        }
    }

    private void open(Response response) throws Exception {
        var request =
                new Request(
                        "GET",
                        uri("https://the.earth.li/~sgtatham/putty/0.85/putty-0.85.tar.gz"),
                        List.of(),
                        new byte[0]);
        session.exchange(
                new Exchange(
                        "inline-fixture", 1, "Browser", request, response, "Completed", 1, ""));
        session.flush().get(10, TimeUnit.SECONDS);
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
        raw();
        click(null, "Response");
        Thread.sleep(100);
        raw();
    }

    private RecyclerView messageList(MainActivity activity) throws Exception {
        return ((android.app.Dialog) activity.exchangeDetails())
                .findViewById(R.id.exchange_response_message_list);
    }

    @Test
    public void detailsFillScreenKeepMessageScrollAndSendToRepeater() throws Exception {
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < 3500; i++)
            body.append("record ").append(i).append(": captured response data\n");
        open(
                new Response(
                        200,
                        "OK",
                        List.of(new Header("Content-Type", "text/plain; charset=utf-8")),
                        body.toString().getBytes(StandardCharsets.UTF_8)));
        screenshot("exchange-details-response.png");
        scenario.onActivity(
                a -> {
                    try {
                        var dialog = (android.app.Dialog) a.exchangeDetails();
                        var bounds = new android.graphics.Rect();
                        dialog.findViewById(R.id.exchange_details).getGlobalVisibleRect(bounds);
                        var tabBounds = new android.graphics.Rect();
                        var modeBounds = new android.graphics.Rect();
                        dialog.findViewById(R.id.exchange_tabs).getGlobalVisibleRect(tabBounds);
                        dialog.findViewById(R.id.exchange_response_display_options)
                                .getGlobalVisibleRect(modeBounds);
                        var toolbarBounds = new android.graphics.Rect();
                        var sendBounds = new android.graphics.Rect();
                        dialog.findViewById(R.id.exchange_toolbar)
                                .getGlobalVisibleRect(toolbarBounds);
                        dialog.findViewById(R.id.exchange_send_repeater)
                                .getGlobalVisibleRect(sendBounds);
                        assertFalse(
                                dialog.findViewById(R.id.exchange_response_display_options)
                                        .isShown());
                        assertTrue(sendBounds.top > tabBounds.bottom);
                        assertTrue(sendBounds.right <= bounds.right);
                        assertTrue(
                                bounds.height()
                                        > a.getResources().getDisplayMetrics().heightPixels * .88);
                        var list = messageList(a);
                        assertTrue(list.getAdapter().getItemCount() > 4);
                        list.scrollToPosition(3);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });
        Thread.sleep(250);
        click(null, "Request");
        raw();
        click(null, "Response");
        Thread.sleep(350);
        scenario.onActivity(
                a -> {
                    try {
                        var list = messageList(a);
                        assertEquals(
                                3,
                                ((androidx.recyclerview.widget.LinearLayoutManager)
                                                list.getLayoutManager())
                                        .findFirstVisibleItemPosition());
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });
        click("exchange_send_to", null);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(250);
        var menu =
                InstrumentationRegistry.getInstrumentation()
                        .getUiAutomation()
                        .getRootInActiveWindow();
        assertFalse(menu.findAccessibilityNodeInfosByText("Intruder").isEmpty());
        assertTrue(menu.findAccessibilityNodeInfosByText("Organizer").isEmpty());
        screenshot("exchange-send-destinations.png");
        InstrumentationRegistry.getInstrumentation()
                .getUiAutomation()
                .performGlobalAction(
                        android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK);
        Thread.sleep(150);
        click("exchange_send_repeater", null);
        scenario.onActivity(
                a -> {
                    assertEquals(
                            "https://the.earth.li/~sgtatham/putty/0.85/putty-0.85.tar.gz",
                            ((RequestDestinationView) a.findViewById(R.id.repeater_url))
                                    .getText()
                                    .toString());
                });
    }

    @Test
    public void rawShowsDecodedGzipHtmlWithoutAddedFormattingAndHexKeepsTheCompressedCapture()
            throws Exception {
        String html =
                "<!DOCTYPE html><html><body>\n\t<main><p>Original spacing</p><p>Second paragraph</p></main>\n</body></html>";
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(compressed)) {
            gzip.write(html.getBytes(StandardCharsets.UTF_8));
        }
        byte[] captured = compressed.toByteArray();
        open(
                new Response(
                        200,
                        "OK",
                        List.of(
                                new Header("Content-Type", "text/html; charset=utf-8"),
                                new Header("Content-Encoding", "gzip"),
                                new Header("Content-Length", Integer.toString(captured.length))),
                        captured));
        mode("Raw");
        assertTrue(raw().endsWith(html));
        assertTrue(raw().contains("Content-Encoding: gzip"));
        screenshot("raw-decoded-html.png");
        mode("Pretty");
        assertTrue(raw().contains("\n    <main>\n      <p>Original spacing</p>"));
        mode("Hex");
        assertTrue(raw().startsWith("00000000"));
        assertArrayEquals(
                captured,
                session.exchange(session.projectId(), "inline-fixture").get().response().body());
    }

    @Test
    public void prettyXmlFormatsOnAndroidAndRawRetainsExactMarkup() throws Exception {
        String source =
                "<?xml version='1.0'?><root xmlns:x='urn:test'><x:entry id='01'><name>Café &amp; tea</name><empty /></x:entry></root>";
        byte[] body = source.getBytes(StandardCharsets.UTF_8);
        open(
                new Response(
                        200,
                        "OK",
                        List.of(new Header("Content-Type", "application/xml; charset=utf-8")),
                        body));
        assertTrue(raw().contains("\n  <x:entry id='01'>\n    <name>Café &amp; tea</name>"));
        screenshot("pretty-xml.png");
        mode("Raw");
        assertTrue(raw().endsWith(source));
        mode("Hex");
        assertTrue(raw().startsWith("00000000"));
        assertArrayEquals(
                body,
                session.exchange(session.projectId(), "inline-fixture").get().response().body());
    }

    @Test
    public void prettyHtmlFormatsBlocksWhileKeepingScriptAndMixedText() throws Exception {
        String script = "<script>if(a < b){alert('<div>literal</div>');}</script>";
        String source =
                "<!DOCTYPE html><html><head><title>Example</title>"
                        + script
                        + "</head><body><main><p>Hello <strong>world</strong> !</p><p>Second paragraph</p></main></body></html>";
        byte[] body = source.getBytes(StandardCharsets.UTF_8);
        open(
                new Response(
                        200,
                        "OK",
                        List.of(new Header("Content-Type", "text/html; charset=utf-8")),
                        body));
        assertTrue(raw().contains("\n    <main>\n      <p>Hello <strong>world</strong> !</p>"));
        assertTrue(raw().contains(script));
        screenshot("pretty-html.png");
        mode("Raw");
        assertTrue(raw().endsWith(source));
        assertArrayEquals(
                body,
                session.exchange(session.projectId(), "inline-fixture").get().response().body());
    }

    @Test
    public void binaryIsDirectlyVisibleAndMenuSelectsPrettyRawHex() throws Exception {
        byte[] body = {31, (byte) 139, 8, 0, (byte) 255, 65, 66};
        open(
                new Response(
                        200,
                        "OK",
                        List.of(new Header("Content-Type", "application/x-gzip")),
                        body));
        String pretty = raw();
        assertTrue(pretty.startsWith("HTTP/1.1 200 OK"));
        assertTrue(pretty.contains("····ÿAB"));
        assertFalse(pretty.contains("preview"));
        var root =
                InstrumentationRegistry.getInstrumentation()
                        .getUiAutomation()
                        .getRootInActiveWindow();
        assertTrue(root.findAccessibilityNodeInfosByText("View body").isEmpty());
        mode("Raw");
        assertEquals(pretty, raw());
        mode("Hex");
        assertTrue(raw().startsWith("00000000  48 54 54 50"));
        assertTrue(
                raw().contains("1F 8B 08 00 FF 41 42 43".substring(0, 11))
                        || raw().contains("1F 8B"));
        screenshot("inline-binary-hex.png");
        mode("Pretty");
        assertEquals(pretty, raw());
        assertArrayEquals(
                body,
                session.exchange(session.projectId(), "inline-fixture").get().response().body());
    }

    @Test
    public void prettyFormatsDecodedJsonWhileRawPreservesItsOriginalFormatting() throws Exception {
        String json = "{\"name\":\"download\",\"items\":[1,2]}";
        ByteArrayOutputStream packed = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(packed)) {
            gzip.write(json.getBytes(StandardCharsets.UTF_8));
        }
        open(
                new Response(
                        200,
                        "OK",
                        List.of(
                                new Header("Content-Type", "application/json"),
                                new Header("Content-Encoding", "gzip")),
                        packed.toByteArray()));
        assertTrue(raw().contains("\n  \"name\": \"download\""));
        mode("Raw");
        assertTrue(raw().endsWith(json));
        assertArrayEquals(
                packed.toByteArray(),
                session.exchange(session.projectId(), "inline-fixture").get().response().body());
        mode("Pretty");
        assertTrue(raw().contains("\"items\": [\n"));
        screenshot("inline-pretty-json.png");
    }

    @Test
    public void repeaterModesRestoreFullResponseAfterRecreation() throws Exception {
        byte[] body = new byte[12000];
        new Random(4).nextBytes(body);
        var io = Executors.newSingleThreadExecutor();
        try (var server =
                new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            var sent =
                    io.submit(
                            () -> {
                                try (var socket = server.accept()) {
                                    readHead(socket.getInputStream());
                                    writeResponse(
                                            socket.getOutputStream(),
                                            new Response(
                                                    200,
                                                    "OK",
                                                    List.of(
                                                            new Header(
                                                                    "Content-Type",
                                                                    "application/octet-stream")),
                                                    body),
                                            false);
                                }
                                return null;
                            });
            scenario = ActivityScenario.launch(MainActivity.class);
            Thread.sleep(400);
            scenario.onActivity(
                    a -> {
                        ((BottomNavigationView) a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_tools);
                        ((com.google.android.material.tabs.TabLayout)
                                        a.findViewById(R.id.tool_tabs))
                                .getTabAt(2)
                                .select();
                        ((RequestDestinationView) a.findViewById(R.id.repeater_url))
                                .setText("http://127.0.0.1:" + server.getLocalPort() + "/binary");
                        a.findViewById(R.id.replay_send).performClick();
                    });
            sent.get(10, TimeUnit.SECONDS);
            Thread.sleep(500);
            scenario.recreate();
            Thread.sleep(500);
            RepeaterUi.mode(scenario, "Hex");
            Thread.sleep(300);
            scenario.onActivity(
                    a -> {
                        var list = (RecyclerView) a.findViewById(R.id.repeater_message_list);
                        assertTrue(list.getAdapter().getItemCount() > 10);
                    });
        } finally {
            io.shutdownNow();
        }
    }

    @Test
    public void puttyDownloadIsFullyScrollableInlineInPrettyRawAndHex() throws Exception {
        File file =
                new File(
                        InstrumentationRegistry.getInstrumentation()
                                .getTargetContext()
                                .getExternalFilesDir(null),
                        "gingersnap-inline-putty-fixture.tar.gz");
        Assume.assumeTrue(
                "External fixture is optional outside this verification run", file.isFile());
        byte[] body = Files.readAllBytes(file.toPath());
        assertEquals(3023114, body.length);
        var response =
                new Response(
                        200,
                        "OK",
                        List.of(
                                new Header("Content-Type", "application/x-gzip"),
                                new Header("Content-Length", String.valueOf(body.length))),
                        body);
        open(response);
        String pretty = raw();
        assertTrue(pretty.contains("application/x-gzip"));
        assertFalse(pretty.contains("Hex preview"));
        screenshot("inline-putty-pretty.png");
        mode("Raw");
        assertEquals(pretty, raw());
        var expected = HttpMessageDocument.response(response, HttpMessageDocument.Mode.RAW);
        scenario.onActivity(
                a -> {
                    try {
                        var list = messageList(a);
                        assertEquals(expected.count(), list.getAdapter().getItemCount());
                        list.scrollToPosition(expected.count() - 1);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });
        Thread.sleep(350);
        scenario.onActivity(
                a -> {
                    try {
                        var last =
                                messageList(a)
                                        .findViewHolderForAdapterPosition(expected.count() - 1);
                        assertNotNull(last);
                        assertEquals(
                                expected.chunk(expected.count() - 1),
                                ((TextView) last.itemView).getText().toString());
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });
        mode("Hex");
        assertTrue(raw().startsWith("00000000"));
        screenshot("inline-putty-hex.png");
        var expectedHex = HttpMessageDocument.response(response, HttpMessageDocument.Mode.HEX);
        scenario.onActivity(
                a -> {
                    try {
                        var list = messageList(a);
                        assertEquals(expectedHex.count(), list.getAdapter().getItemCount());
                        list.scrollToPosition(expectedHex.count() - 1);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });
        Thread.sleep(350);
        scenario.onActivity(
                a -> {
                    try {
                        var last =
                                messageList(a)
                                        .findViewHolderForAdapterPosition(expectedHex.count() - 1);
                        assertNotNull(last);
                        assertEquals(
                                expectedHex.chunk(expectedHex.count() - 1),
                                ((TextView) last.itemView).getText().toString());
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });
        assertArrayEquals(
                body,
                session.exchange(session.projectId(), "inline-fixture").get().response().body());
    }
}

package io.frankheat.gingersnap;

import android.app.Dialog;
import android.webkit.*;
import android.widget.TextView;
import androidx.appcompat.app.AlertDialog;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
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

@RunWith(AndroidJUnit4.class)
public class BrowserFramesTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;
    private ServerSocket first, second;
    private ExecutorService io;
    private BrowserConsolePage console;
    private BrowserPageStorage storage;
    private String key = "frame-test-" + UUID.randomUUID();

    private String url(ServerSocket server, String path) {
        return "http://127.0.0.1:" + server.getLocalPort() + path;
    }

    @Before
    public void setup() throws Exception {
        io = Executors.newCachedThreadPool();
        first = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
        second = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
        for (ServerSocket server : List.of(first, second))
            io.submit(
                    () -> {
                        while (!server.isClosed())
                            try {
                                Socket socket = server.accept();
                                io.submit(() -> serve(socket, server));
                            } catch (IOException ignored) {
                                break;
                            }
                    });
        scenario = ActivityScenario.launch(MainActivity.class);
        Thread.sleep(500);
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_browser);
                    a.browserTabs.navigate(url(first, "/main"));
                });
        Assume.assumeTrue(read(a -> a.browserTabs.active().frames.supported));
        await(
                () ->
                        read(
                                a ->
                                        !a.browserTabs.active().loading
                                                && "main"
                                                        .equals(
                                                                a.browserTabs
                                                                        .active()
                                                                        .view
                                                                        .getTitle())
                                                && a.browserTabs.active().frames.entries().size()
                                                        == 4));
        console = read(a -> a.browserTabs.console());
        storage =
                read(
                        a -> {
                            var tab = a.browserTabs.active();
                            long revision = tab.documentRevision;
                            return new BrowserPageStorage(
                                    tab.view,
                                    tab.view.getUrl(),
                                    () ->
                                            a.browserTabs.active() == tab
                                                    && !tab.loading
                                                    && revision == tab.documentRevision,
                                    tab.frames);
                        });
    }

    private void serve(Socket socket, ServerSocket server) {
        try (socket) {
            socket.setSoTimeout(10000);
            Head head = readHead(socket.getInputStream());
            if (head == null) return;
            String path = new URI(head.line().split(" ")[1]).getPath();
            String name = path.substring(1);
            String children =
                    path.equals("/main")
                            ? "<iframe id='same' src='"
                                    + url(first, "/same")
                                    + "'></iframe><iframe id='foreign' src='"
                                    + url(second, "/foreign")
                                    + "'></iframe><iframe sandbox='allow-scripts' src='"
                                    + url(second, "/opaque")
                                    + "'></iframe>"
                            : path.equals("/foreign")
                                    ? "<iframe id='nested' src='"
                                            + url(second, "/nested")
                                            + "'></iframe>"
                                    : "";
            String page =
                    "<!doctype html><meta name='viewport' content='width=device-width,initial-scale=1'><title>"
                            + name
                            + "</title><script>window.frameName='"
                            + name
                            + "';window.frameObject={uniqueMethod:function(){return 42}};try{localStorage.setItem('"
                            + key
                            + name
                            + "','"
                            + name
                            + "');sessionStorage.setItem('"
                            + key
                            + name
                            + "','"
                            + name
                            + "');}catch(e){}</script><h1>"
                            + name
                            + "</h1>"
                            + children;
            writeResponse(
                    socket.getOutputStream(),
                    new Response(
                            200,
                            "OK",
                            List.of(
                                    new Header("Content-Type", "text/html; charset=utf-8"),
                                    new Header("Cache-Control", "no-store")),
                            page.getBytes(StandardCharsets.UTF_8)),
                    false);
        } catch (Exception ignored) {
        }
    }

    @After
    public void cleanup() throws Exception {
        if (scenario != null) {
            if (storage != null)
                for (var frame : read(a -> a.browserTabs.active().frames.entries()))
                    try {
                        operation(
                                () -> {
                                    console.selectFrame(frame);
                                    return console.frames.evaluate(
                                            frame,
                                            "Object.keys(localStorage).filter(k=>k.startsWith('"
                                                    + key
                                                    + "')).forEach(k=>localStorage.removeItem(k));Object.keys(sessionStorage).filter(k=>k.startsWith('"
                                                    + key
                                                    + "')).forEach(k=>sessionStorage.removeItem(k));");
                                });
                    } catch (Exception ignored) {
                    }
            scenario.close();
        }
        if (first != null) first.close();
        if (second != null) second.close();
        if (io != null) io.shutdownNow();
    }

    private <T> T read(Function<MainActivity, T> action) {
        AtomicReference<T> result = new AtomicReference<>();
        scenario.onActivity(a -> result.set(action.apply(a)));
        return result.get();
    }

    private <T> T operation(Supplier<CompletableFuture<T>> action) throws Exception {
        return read(a -> action.get()).get(12, TimeUnit.SECONDS);
    }

    private void await(BooleanSupplier condition) throws Exception {
        long end = System.currentTimeMillis() + 12000;
        while (System.currentTimeMillis() < end) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(40);
        }
        fail(
                "Frame condition timed out: "
                        + read(
                                a ->
                                        a.browserTabs.active().frames.entries().stream()
                                                .map(f -> f.url)
                                                .toList()
                                                .toString()));
    }

    private BrowserFrames.Frame frame(String path) {
        return read(
                a ->
                        a.browserTabs.active().frames.entries().stream()
                                .filter(f -> f.url.endsWith(path))
                                .findFirst()
                                .orElseThrow());
    }

    private String execute(String command) throws Exception {
        long before =
                console.store.entries(console.key).stream()
                        .mapToLong(BrowserConsoleStore.Entry::id)
                        .max()
                        .orElse(0);
        assertTrue(read(a -> console.execute(command)));
        await(() -> !read(a -> console.busy()));
        return console.store.entries(console.key).stream()
                .filter(
                        e ->
                                e.id() > before
                                        && e.evaluation()
                                        && e.level() != BrowserConsoleStore.Level.INPUT)
                .reduce((a, b) -> b)
                .orElseThrow()
                .text();
    }

    private String top(String code) throws Exception {
        return operation(() -> console.frames.evaluate(null, code));
    }

    @Test
    public void crossOriginAndNestedFramesExecuteCompleteAndKeepStorageSeparated()
            throws Exception {
        var foreign = frame("/foreign");
        scenario.onActivity(a -> console.selectFrame(foreign));
        assertEquals("\"foreign\"", execute("frameName"));
        assertEquals("42", execute("Promise.resolve(42)"));
        assertTrue(
                operation(() -> console.complete(ConsoleCompletion.query("frameObject.uni", 15)))
                        .stream()
                        .anyMatch(c -> c.name().equals("uniqueMethod")));
        BrowserPageStorage child = read(a -> storage.forFrame(foreign));
        assertTrue(
                operation(() -> child.read(BrowserPageStorage.Kind.LOCAL)).stream()
                        .anyMatch(e -> e.name().equals(key + "foreign")));
        assertFalse(
                operation(() -> storage.read(BrowserPageStorage.Kind.LOCAL)).stream()
                        .anyMatch(e -> e.name().equals(key + "foreign")));
        assertTrue(
                operation(() -> storage.read(BrowserPageStorage.Kind.LOCAL)).stream()
                        .anyMatch(e -> e.name().equals(key + "same")));
        var item = new BrowserPageStorage.Entry(key + "edited", "value", "");
        operation(() -> child.save(BrowserPageStorage.Kind.SESSION, null, item));
        assertTrue(operation(() -> child.read(BrowserPageStorage.Kind.SESSION)).contains(item));
        assertFalse(operation(() -> storage.read(BrowserPageStorage.Kind.SESSION)).contains(item));
        operation(() -> child.delete(BrowserPageStorage.Kind.SESSION, item));
        scenario.onActivity(a -> console.selectFrame(frame("/nested")));
        assertEquals("\"nested\"", execute("frameName"));
        scenario.onActivity(a -> console.selectFrame(null));
        assertEquals("\"main\"", execute("frameName"));
        assertTrue(
                read(
                        a ->
                                a.browserTabs.active().frames.entries().stream()
                                        .anyMatch(
                                                f ->
                                                        f.url.endsWith("/opaque")
                                                                && !a.browserTabs
                                                                        .active()
                                                                        .frames
                                                                        .available(f)
                                                                && f.reason.equals("opaque"))));
    }

    @Test
    public void removedAndNavigatedFramesInvalidatePendingWorkAndStaleStorage() throws Exception {
        var old = frame("/foreign");
        BrowserPageStorage child = read(a -> storage.forFrame(old));
        operation(() -> child.read(BrowserPageStorage.Kind.LOCAL));
        scenario.onActivity(
                a -> {
                    console.selectFrame(old);
                    assertTrue(
                            console.execute(
                                    "new Promise(r=>setTimeout(()=>r('old-frame-late-result'),1200))"));
                });
        top(
                "document.getElementById('foreign').src="
                        + org.json.JSONObject.quote(url(second, "/replacement")));
        await(() -> !old.alive && read(a -> !console.busy()));
        assertFalse(read(a -> console.available()));
        try {
            operation(
                    () ->
                            child.save(
                                    BrowserPageStorage.Kind.LOCAL,
                                    null,
                                    new BrowserPageStorage.Entry(key + "stale", "bad", "")));
            fail("Must reject a stale frame");
        } catch (ExecutionException expected) {
        }
        await(
                () ->
                        read(
                                a ->
                                        a.browserTabs.active().frames.entries().stream()
                                                .anyMatch(f -> f.url.endsWith("/replacement"))));
        scenario.onActivity(a -> console.selectFrame(frame("/replacement")));
        assertEquals("\"replacement\"", execute("frameName"));
        assertEquals("null", execute("localStorage.getItem('" + key + "stale')"));
        var same = frame("/same");
        top("document.getElementById('same').remove()");
        await(() -> !same.alive);
        assertFalse(read(a -> console.frames.available(same)));
    }

    private BrowserHub hub(MainActivity activity) {
        try {
            var f = MainActivity.class.getDeclaredField("browserHub");
            f.setAccessible(true);
            return (BrowserHub) f.get(activity);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private Dialog dialog(MainActivity activity) {
        try {
            var f = BrowserHub.class.getDeclaredField("dialog");
            f.setAccessible(true);
            return (Dialog) f.get(hub(activity));
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private void choose(MainActivity activity, String path) {
        dialog(activity).findViewById(R.id.browser_frame_selector).performClick();
        try {
            var picker =
                    (BrowserFrameSelector)
                            dialog(activity).findViewById(R.id.browser_frame_selector).getParent();
            var field = BrowserFrameSelector.class.getDeclaredField("dialog");
            field.setAccessible(true);
            AlertDialog choices = (AlertDialog) field.get(picker);
            ((android.widget.EditText) choices.findViewById(R.id.browser_frame_search))
                    .setText(path);
            android.widget.ListView list = choices.findViewById(R.id.browser_frame_list);
            assertEquals(1, list.getCount());
            list.performItemClick(null, 0, 0);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    @Test
    public void nativePickersSwitchConsoleAndStorageWithoutReplacingThePage() throws Exception {
        scenario.onActivity(
                a -> {
                    hub(a).show(BrowserHub.Screen.CONSOLE);
                    choose(a, "/foreign");
                });
        assertSame(frame("/foreign"), read(a -> console.selectedFrame()));
        assertEquals("\"foreign\"", execute("frameName"));
        screenshot("browser-console-frames.png");
        scenario.onActivity(
                a -> {
                    hub(a).show(BrowserHub.Screen.STORAGE);
                    choose(a, "/foreign");
                });
        await(() -> read(a -> dialog(a).findViewById(R.id.browser_storage_add).isEnabled()));
        assertTrue(
                read(
                        a ->
                                ((TextView) dialog(a).findViewById(R.id.browser_frame_selector))
                                        .getText()
                                        .toString()
                                        .contains(url(second, "/foreign"))));
        assertTrue(read(a -> dialog(a).findViewById(R.id.browser_hub).getPaddingTop() > 0));
        screenshot("browser-storage-frames.png");
        assertEquals("\"main\"", top("frameName"));
    }

    @Test
    public void nativeCookiesKeepHttpOnlyAndRejectPartitionedFrameWrites() throws Exception {
        BrowserPageStorage child = read(a -> storage.forFrame(frame("/foreign")));
        Assume.assumeTrue(child.cookieDetails());
        String name = "cookie_" + key;
        try {
            CompletableFuture<Boolean> accepted = new CompletableFuture<>();
            scenario.onActivity(
                    a ->
                            android.webkit.CookieManager.getInstance()
                                    .setCookie(
                                            child.url,
                                            name
                                                    + "=original; Path=/foreign; HttpOnly; SameSite=Lax",
                                            accepted::complete));
            assertTrue(accepted.get(8, TimeUnit.SECONDS));
            var entry =
                    operation(() -> child.read(BrowserPageStorage.Kind.COOKIES)).stream()
                            .filter(e -> e.name().equals(name))
                            .findFirst()
                            .orElseThrow();
            assertTrue(entry.attributes().toLowerCase(Locale.ROOT).contains("httponly"));
            scenario.onActivity(a -> console.selectFrame(frame("/foreign")));
            assertFalse(execute("document.cookie").contains(name));
            var edited = new BrowserPageStorage.Entry(name, "edited", entry.attributes());
            operation(() -> child.save(BrowserPageStorage.Kind.COOKIES, entry, edited));
            assertTrue(
                    operation(() -> child.read(BrowserPageStorage.Kind.COOKIES)).stream()
                            .anyMatch(e -> e.name().equals(name) && e.value().equals("edited")));
            try {
                operation(
                        () ->
                                child.save(
                                        BrowserPageStorage.Kind.COOKIES,
                                        null,
                                        new BrowserPageStorage.Entry(
                                                "partitioned",
                                                "value",
                                                "Path=/; Secure; Partitioned")));
                fail("Partitioned writes must not target the wrong partition");
            } catch (ExecutionException expected) {
                assertTrue(expected.getCause().getMessage().contains("Partitioned"));
            }
            operation(() -> child.delete(BrowserPageStorage.Kind.COOKIES, edited));
            assertFalse(
                    operation(() -> child.read(BrowserPageStorage.Kind.COOKIES)).stream()
                            .anyMatch(e -> e.name().equals(name)));
        } finally {
            CompletableFuture<Boolean> deleted = new CompletableFuture<>();
            scenario.onActivity(
                    a ->
                            android.webkit.CookieManager.getInstance()
                                    .setCookie(
                                            child.url,
                                            name + "=; Path=/foreign; Max-Age=0",
                                            deleted::complete));
            deleted.get(8, TimeUnit.SECONDS);
        }
    }

    @Test
    public void dynamicFramesRegisterAndUnrelatedOriginsCannotBeForged() throws Exception {
        var foreign = frame("/foreign");
        int count = read(a -> console.frames.entries().size());
        operation(
                () ->
                        console.frames.evaluate(
                                foreign,
                                "window[Object.getOwnPropertyNames(window).find(n=>n.startsWith('__gingersnap_frames_'))].postMessage(JSON.stringify({type:'ready',url:'https://unrelated.example/private',stamp:'forged-unrelated-origin',token:'forged-unrelated-origin'}));true"));
        Thread.sleep(100);
        assertEquals(count, (int) read(a -> console.frames.entries().size()));
        top(
                "var dynamic=document.createElement('iframe');dynamic.id='dynamic';dynamic.src="
                        + org.json.JSONObject.quote(url(second, "/dynamic"))
                        + ";document.body.appendChild(dynamic);true");
        await(
                () ->
                        read(
                                a ->
                                        console.frames.entries().stream()
                                                .anyMatch(f -> f.url.endsWith("/dynamic"))));
        scenario.onActivity(a -> console.selectFrame(frame("/dynamic")));
        assertEquals("\"dynamic\"", execute("frameName"));
        var old = frame("/dynamic");
        top("document.getElementById('dynamic').remove()");
        await(() -> !old.alive);
        assertFalse(read(a -> console.available()));
    }

    @Test
    public void sameDocumentFrameNavigationRefreshesItsUrlAndRejectsOldCookieContext()
            throws Exception {
        var original = frame("/foreign");
        BrowserPageStorage child = read(a -> storage.forFrame(original));
        operation(
                () -> console.frames.evaluate(original, "history.pushState({},'', '/moved');true"));
        try {
            operation(() -> child.read(BrowserPageStorage.Kind.COOKIES));
            fail("Old cookie URL must not be used after history.pushState");
        } catch (ExecutionException expected) {
        }
        await(() -> original.url.endsWith("/moved"));
        assertFalse(read(a -> child.available()));
        BrowserPageStorage refreshed = read(a -> storage.forFrame(original));
        assertTrue(read(a -> refreshed.available()));
        assertTrue(
                operation(() -> refreshed.read(BrowserPageStorage.Kind.LOCAL)).stream()
                        .anyMatch(e -> e.name().equals(key + "foreign")));
    }

    @Test
    public void initialBlankFramesAreDistinctAndRewrittenDocumentsRejectOldContexts()
            throws Exception {
        top(
                "for(const id of ['blank-a','blank-b']){let f=document.createElement('iframe');f.id=id;document.body.appendChild(f);f.contentWindow.frameName=id;}true");
        await(
                () ->
                        read(
                                a ->
                                        console.frames.entries().stream()
                                                        .filter(
                                                                f ->
                                                                        f.url.equals("about:blank")
                                                                                && console.frames
                                                                                        .available(
                                                                                                f))
                                                        .count()
                                                == 2));
        var firstBlank =
                read(
                        a ->
                                console.frames.entries().stream()
                                        .filter(f -> f.name.equals("blank-a"))
                                        .findFirst()
                                        .orElseThrow());
        var secondBlank =
                read(
                        a ->
                                console.frames.entries().stream()
                                        .filter(f -> f.name.equals("blank-b"))
                                        .findFirst()
                                        .orElseThrow());
        assertNotEquals(firstBlank.id, secondBlank.id);
        scenario.onActivity(a -> console.selectFrame(firstBlank));
        assertEquals("\"blank-a\"", execute("frameName"));
        BrowserPageStorage old = read(a -> storage.forFrame(firstBlank));
        operation(() -> old.read(BrowserPageStorage.Kind.LOCAL));
        top(
                "var w=document.getElementById('blank-a').contentWindow;w.document.open();w.document.write('<title>Written blank</title><h1>Replacement</h1>');w.document.close();w.frameName='written';true");
        await(() -> !firstBlank.alive);
        assertFalse(read(a -> old.available()));
        await(
                () ->
                        read(
                                a ->
                                        console.frames.entries().stream()
                                                .anyMatch(
                                                        f ->
                                                                f.name.equals("blank-a")
                                                                        && console.frames.available(
                                                                                f))));
        var replacement =
                read(
                        a ->
                                console.frames.entries().stream()
                                        .filter(f -> f.name.equals("blank-a"))
                                        .findFirst()
                                        .orElseThrow());
        scenario.onActivity(a -> console.selectFrame(replacement));
        assertEquals("\"written\"", execute("frameName"));
        scenario.onActivity(a -> console.selectFrame(secondBlank));
        assertEquals("\"blank-b\"", execute("frameName"));
    }

    @Test
    public void rewrittenNestedHttpFrameRecoversThroughItsSameOriginParent() throws Exception {
        var nested = frame("/nested");
        var foreign = frame("/foreign");
        scenario.onActivity(a -> console.selectFrame(nested));
        assertEquals("\"nested\"", execute("frameName"));
        operation(
                () ->
                        console.frames.evaluate(
                                foreign,
                                "var w=document.getElementById('nested').contentWindow;w.document.open();w.document.write('<title>Rewritten HTTP child</title>');w.document.close();w.frameName='rewritten-http';true"));
        await(() -> !nested.alive);
        await(
                () ->
                        read(
                                a ->
                                        console.frames.entries().stream()
                                                .anyMatch(
                                                        f ->
                                                                f.title.equals(
                                                                                "Rewritten HTTP child")
                                                                        && console.frames.available(
                                                                                f))));
        var replacement =
                read(
                        a ->
                                console.frames.entries().stream()
                                        .filter(f -> f.title.equals("Rewritten HTTP child"))
                                        .findFirst()
                                        .orElseThrow());
        scenario.onActivity(a -> console.selectFrame(replacement));
        assertEquals("\"rewritten-http\"", execute("frameName"));
        assertTrue(
                operation(() -> storage.forFrame(replacement).read(BrowserPageStorage.Kind.LOCAL))
                        .stream()
                        .anyMatch(e -> e.name().equals(key + "foreign")));
    }

    @Test
    public void pickerBoundsLongUrlsSearchesAndKeepsUnavailableFramesVisible() throws Exception {
        top(
                "var longFrame=document.createElement('iframe');longFrame.id='long-url-fixture';longFrame.src="
                        + org.json.JSONObject.quote(url(second, "/long"))
                        + "+'?value='+'x'.repeat(10000);document.body.appendChild(longFrame);true");
        await(
                () ->
                        read(
                                a ->
                                        console.frames.entries().stream()
                                                .anyMatch(
                                                        f ->
                                                                f.name.equals("long-url-fixture")
                                                                        && console.frames.available(
                                                                                f))));
        scenario.onActivity(
                a -> {
                    hub(a).show(BrowserHub.Screen.CONSOLE);
                    dialog(a).findViewById(R.id.browser_frame_selector).performClick();
                });
        screenshot("browser-frame-picker.png");
        final AtomicReference<AlertDialog> picker = new AtomicReference<>();
        scenario.onActivity(
                a -> {
                    try {
                        var parent =
                                (BrowserFrameSelector)
                                        dialog(a)
                                                .findViewById(R.id.browser_frame_selector)
                                                .getParent();
                        var field = BrowserFrameSelector.class.getDeclaredField("dialog");
                        field.setAccessible(true);
                        picker.set((AlertDialog) field.get(parent));
                        ((android.widget.EditText)
                                        picker.get().findViewById(R.id.browser_frame_search))
                                .setText("long-url-fixture");
                    } catch (Exception e) {
                        throw new AssertionError(e);
                    }
                });
        Thread.sleep(200);
        scenario.onActivity(
                a -> {
                    android.widget.ListView list =
                            picker.get().findViewById(R.id.browser_frame_list);
                    assertEquals(1, list.getCount());
                    assertTrue(
                            list.getChildAt(0).getHeight()
                                    <= 80 * a.getResources().getDisplayMetrics().density);
                    assertTrue(picker.get().isShowing());
                    ((android.widget.EditText) picker.get().findViewById(R.id.browser_frame_search))
                            .setText("opaque");
                    assertEquals(1, list.getCount());
                    picker.get().dismiss();
                });
    }

    @Test
    public void frameRowCanBeSelectedByTouch() throws Exception {
        var target = frame("/foreign");
        final AtomicReference<AlertDialog> picker = new AtomicReference<>();
        scenario.onActivity(
                a -> {
                    hub(a).show(BrowserHub.Screen.CONSOLE);
                    dialog(a).findViewById(R.id.browser_frame_selector).performClick();
                    try {
                        var parent =
                                (BrowserFrameSelector)
                                        dialog(a)
                                                .findViewById(R.id.browser_frame_selector)
                                                .getParent();
                        var field = BrowserFrameSelector.class.getDeclaredField("dialog");
                        field.setAccessible(true);
                        picker.set((AlertDialog) field.get(parent));
                        ((android.widget.EditText)
                                        picker.get().findViewById(R.id.browser_frame_search))
                                .setText("/foreign");
                    } catch (Exception e) {
                        throw new AssertionError(e);
                    }
                });
        await(
                () ->
                        read(
                                a ->
                                        ((android.widget.ListView)
                                                                picker.get()
                                                                        .findViewById(
                                                                                R.id
                                                                                        .browser_frame_list))
                                                        .getChildCount()
                                                == 1));
        await(() -> read(a -> picker.get().getWindow().getDecorView().hasWindowFocus()));
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(300);
        android.graphics.Rect bounds =
                read(
                        a -> {
                            android.widget.ListView rows =
                                    picker.get().findViewById(R.id.browser_frame_list);
                            assertFalse(
                                    "Row descendants must not block list selection",
                                    rows.getChildAt(0).hasFocusable());
                            android.view.View row = rows.getChildAt(0);
                            int[] location = new int[2];
                            row.getLocationOnScreen(location);
                            return new android.graphics.Rect(
                                    location[0],
                                    location[1],
                                    location[0] + row.getWidth(),
                                    location[1] + row.getHeight());
                        });
        long now = android.os.SystemClock.uptimeMillis();
        var down =
                android.view.MotionEvent.obtain(
                        now,
                        now,
                        android.view.MotionEvent.ACTION_DOWN,
                        bounds.centerX(),
                        bounds.centerY(),
                        0);
        var up =
                android.view.MotionEvent.obtain(
                        now,
                        now + 60,
                        android.view.MotionEvent.ACTION_UP,
                        bounds.centerX(),
                        bounds.centerY(),
                        0);
        down.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
        up.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
        var automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        assertTrue(automation.injectInputEvent(down, true));
        assertTrue(automation.injectInputEvent(up, true));
        down.recycle();
        up.recycle();
        await(() -> read(a -> console.selectedFrame() == target));
        assertFalse(read(a -> picker.get().isShowing()));
        assertEquals("\"foreign\"", execute("frameName"));
    }

    @Test
    public void frameMetadataCannotClaimAnUnrelatedCookieOrigin() {
        assertTrue(BrowserFrames.matchesOrigin(url(second, "/foreign"), url(second, "")));
        assertFalse(BrowserFrames.matchesOrigin("https://example.org/private", url(second, "")));
        assertFalse(BrowserFrames.matchesOrigin(url(first, "/same"), url(second, "")));
        assertFalse(BrowserFrames.matchesOrigin("javascript:alert(1)", url(second, "")));
    }

    private void screenshot(String name) throws Exception {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(200);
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
}

package io.frankheat.gingersnap;

import android.app.Instrumentation;
import android.content.*;
import android.webkit.WebChromeClient.FileChooserParams;
import android.os.*;
import android.view.*;
import android.view.accessibility.AccessibilityNodeInfo;
import android.webkit.WebView;
import android.widget.EditText;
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
import java.util.concurrent.atomic.*;
import java.util.function.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;

@RunWith(AndroidJUnit4.class)
public class BrowserTabsFlowTest {
    private ActivityScenario<MainActivity> scenario;
    private Session session;
    private Context context;
    private BrowserPreferences browserPreferences;
    private boolean originalDisableCache,
            hadCachePreference,
            originalProxyEnabled,
            hadProxyPreference;
    private boolean saveHistory;
    private String originalAgent;
    private BrowserAddress.Engine originalEngine;
    private boolean hadAppLock, appLockWasEnabled;
    private String original, fixture;
    private boolean running;
    private ServerSocket server;
    private final BlockingQueue<String> uploads = new LinkedBlockingQueue<>();
    private final CountDownLatch desktopStylesRequested = new CountDownLatch(1),
            desktopStylesRelease = new CountDownLatch(1);
    private final Map<String, String> agents = new ConcurrentHashMap<>();
    private ExecutorService io;
    private final Map<String, AtomicInteger> counts = new ConcurrentHashMap<>();

    @Before
    public void setup() throws Exception {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var lock = context.getSharedPreferences("app_lock", 0);
        hadAppLock = lock.contains("enabled");
        appLockWasEnabled = lock.getBoolean("enabled", false);
        lock.edit().putBoolean("enabled", false).commit();
        context.getSharedPreferences("MainActivity", 0)
                .edit()
                .putBoolean("introduced", true)
                .commit();
        session = Session.get(context);
        session.ready.get(20, TimeUnit.SECONDS);
        original = session.projectId();
        running = session.engine != null && session.engine.running();
        originalProxyEnabled = session.proxyEnabled();
        hadProxyPreference = context.getSharedPreferences("settings", 0).contains("proxy_enabled");
        browserPreferences = new BrowserPreferences(context);
        hadCachePreference =
                context.getSharedPreferences("browser_settings", 0).contains("disable_http_cache");
        originalDisableCache = browserPreferences.disableCache();
        context.getSharedPreferences("browser_settings", 0)
                .edit()
                .remove("disable_http_cache")
                .commit();
        saveHistory = browserPreferences.saveHistory();
        originalAgent = browserPreferences.userAgent();
        originalEngine = browserPreferences.searchEngine();
        browserPreferences.setSaveHistory(false);
        fixture =
                session.createProject("Tabs test " + UUID.randomUUID())
                        .get(10, TimeUnit.SECONDS)
                        .id();
        session.openProject(fixture).get(10, TimeUnit.SECONDS);
        session.changeProxyEnabled(true).get(10, TimeUnit.SECONDS);
        io = Executors.newCachedThreadPool();
        server = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
        io.submit(
                () -> {
                    while (!server.isClosed())
                        try {
                            Socket client = server.accept();
                            io.submit(() -> serve(client));
                        } catch (IOException e) {
                            break;
                        }
                });
        var automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        var info = automation.getServiceInfo();
        info.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
        automation.setServiceInfo(info);
        scenario = ActivityScenario.launch(MainActivity.class);
        Thread.sleep(500);
    }

    @After
    public void cleanup() throws Exception {
        var lock = context.getSharedPreferences("app_lock", 0).edit();
        if (hadAppLock) lock.putBoolean("enabled", appLockWasEnabled);
        else lock.remove("enabled");
        lock.commit();
        desktopStylesRelease.countDown();
        if (scenario != null) scenario.close();
        if (server != null) server.close();
        if (io != null) io.shutdownNow();
        if (original.isEmpty()) session.closeProject().get(10, TimeUnit.SECONDS);
        else session.openProject(original).get(10, TimeUnit.SECONDS);
        session.deleteProject(fixture).get(10, TimeUnit.SECONDS);
        session.changeProxyEnabled(originalProxyEnabled && running).get(10, TimeUnit.SECONDS);
        if (!originalProxyEnabled || !running)
            context.stopService(new Intent(context, ProxyService.class));
        var restoredProxy = context.getSharedPreferences("settings", 0).edit();
        if (hadProxyPreference) restoredProxy.putBoolean("proxy_enabled", originalProxyEnabled);
        else restoredProxy.remove("proxy_enabled");
        restoredProxy.commit();
        BrowserLibrary library = BrowserLibrary.get(context);
        for (BrowserLibrary.Kind kind : BrowserLibrary.Kind.values())
            for (var entry : library.page(kind, url("/"), 10000).get().entries())
                if (entry.url().startsWith(url("/"))) library.delete(kind, entry.id()).get();
        library.deleteFavicon(url("/")).get();
        library.deleteSearch("Gingersnap fixture " + server.getLocalPort()).get();
        var restoredCache = context.getSharedPreferences("browser_settings", 0).edit();
        if (hadCachePreference)
            restoredCache.putBoolean("disable_http_cache", originalDisableCache);
        else restoredCache.remove("disable_http_cache");
        restoredCache.commit();
        context.getSharedPreferences("browser_settings", 0)
                .edit()
                .putBoolean("save_history", saveHistory)
                .putString("user_agent", originalAgent)
                .putString("search_engine", originalEngine.name())
                .commit();
    }

    private String url(String path) {
        return "http://127.0.0.1:" + server.getLocalPort() + path;
    }

    private int count(String path) {
        return counts.getOrDefault(path, new AtomicInteger()).get();
    }

    private void serve(Socket client) {
        try (client) {
            client.setSoTimeout(10000);
            Head head = readHead(client.getInputStream());
            String path = head.line().split(" ")[1];
            agents.put(path, head.get("User-Agent"));
            counts.computeIfAbsent(path, p -> new AtomicInteger()).incrementAndGet();
            if (path.equals("/upload") && head.line().startsWith("POST ")) {
                byte[] body = readBody(client.getInputStream(), head.headers(), false);
                uploads.add(new String(body, StandardCharsets.UTF_8));
            }
            if (path.equals("/desktop-delayed.css")) {
                desktopStylesRequested.countDown();
                desktopStylesRelease.await(10, TimeUnit.SECONDS);
                writeResponse(
                        client.getOutputStream(),
                        new Response(
                                200,
                                "OK",
                                List.of(new Header("Content-Type", "text/css")),
                                "body{color:#123}".getBytes(StandardCharsets.UTF_8)),
                        false);
                return;
            }
            if (path.equals("/cache-resource.js")) {
                writeResponse(
                        client.getOutputStream(),
                        new Response(
                                200,
                                "OK",
                                List.of(
                                        new Header("Content-Type", "text/javascript"),
                                        new Header("Cache-Control", "public, max-age=3600")),
                                ("window.cacheVersion=" + count(path) + ";")
                                        .getBytes(StandardCharsets.UTF_8)),
                        false);
                return;
            }
            if (path.equals("/favicon.png") || path.startsWith("/burst-image-")) {
                android.graphics.Bitmap icon =
                        android.graphics.Bitmap.createBitmap(
                                32, 32, android.graphics.Bitmap.Config.ARGB_8888);
                icon.eraseColor(android.graphics.Color.rgb(0, 110, 200));
                android.graphics.Canvas canvas = new android.graphics.Canvas(icon);
                android.graphics.Paint paint = new android.graphics.Paint();
                paint.setColor(android.graphics.Color.WHITE);
                paint.setTextSize(24);
                paint.setAntiAlias(true);
                canvas.drawText("L", 9, 25, paint);
                ByteArrayOutputStream png = new ByteArrayOutputStream();
                icon.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, png);
                if (path.startsWith("/burst-image-")) png.write(new byte[32768]);
                writeResponse(
                        client.getOutputStream(),
                        new Response(
                                200,
                                "OK",
                                List.of(new Header("Content-Type", "image/png")),
                                png.toByteArray()),
                        false);
                return;
            }
            String name =
                    path.equals("/one")
                            ? "One"
                            : path.equals("/two")
                                    ? "Two"
                                    : path.equals("/opener")
                                            ? "Opener"
                                            : path.equals("/child") ? "Child" : path;
            String page =
                    "<!doctype html><html><head><meta name='viewport' content='width=device-width,initial-scale=1'><link rel='icon' href='/favicon.png'><title>"
                            + name
                            + "</title></head><body style='margin:0'><a id='popup' target='_blank' href='/child' style='display:block;height:90px;background:#ddd'>Open child</a><input id='draft' value='initial'><p>"
                            + name
                            + "</p></body></html>";
            if (path.equals("/context-image") || path.equals("/context-linked-image")) {
                String image =
                        "<img src='/favicon.png' alt='Fixture image' style='display:block;width:160px;height:120px'>";
                if (path.equals("/context-linked-image"))
                    image = "<a href='/child'>" + image + "</a>";
                page =
                        "<!doctype html><meta name='viewport' content='width=device-width,initial-scale=1'><title>"
                                + path
                                + "</title><body style='margin:0'>"
                                + image
                                + "</body>";
            }
            if (path.startsWith("/preview-")) {
                String color =
                        path.equals("/preview-red")
                                ? "#d02030"
                                : path.equals("/preview-blue") ? "#2040d0" : "#20b050";
                page =
                        "<!doctype html><meta name='viewport' content='width=device-width,initial-scale=1'><title>"
                                + path
                                + "</title><style>html,body{margin:0;background:"
                                + color
                                + ";height:100%}</style><body><p>"
                                + path
                                + "</p></body>";
            }
            if (path.equals("/image-burst")) {
                StringBuilder images = new StringBuilder();
                for (int n = 0; n < 200; n++)
                    images.append("<img src='/burst-image-").append(n).append(".png'>");
                page = page.replace("</body>", images + "</body>");
            }
            if (path.equals("/desktop-fixed")
                    || path.equals("/desktop-late")
                    || path.equals("/mobile-late"))
                page =
                        "<!doctype html><meta name='viewport' content='width=device-width,initial-scale=1'><title>"
                                + path
                                + "</title><style>html,body{margin:0}main{width:1200px;height:3200px;background:linear-gradient(90deg,#ddd,#36c)}</style><main><span style='float:right'>Right edge</span>Desktop fixture</main>";
            if (path.equals("/desktop-late") && head.get("User-Agent").contains("X11"))
                page =
                        page.replace(
                                "</title>",
                                "</title><link rel='stylesheet' href='/desktop-delayed.css'>");
            if (path.equals("/mobile-late")
                    && !head.get("User-Agent").contains("X11")
                    && count(path) > 1)
                page =
                        page.replace(
                                "</title>",
                                "</title><link rel='stylesheet' href='/desktop-delayed.css'>");
            if (path.equals("/desktop-wide"))
                page =
                        page.replace(
                                "<meta name='viewport' content='width=device-width,initial-scale=1'>",
                                "");
            if (path.startsWith("/cache-"))
                page =
                        page.replace(
                                "</head>", "<script src=\"/cache-resource.js\"></script></head>");
            writeResponse(
                    client.getOutputStream(),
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

    private <T> T read(Function<MainActivity, T> f) {
        AtomicReference<T> result = new AtomicReference<>();
        scenario.onActivity(a -> result.set(f.apply(a)));
        return result.get();
    }

    private void await(BooleanSupplier condition) throws Exception {
        long end = System.currentTimeMillis() + 12000;
        while (System.currentTimeMillis() < end) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(50);
        }
        fail("Condition timed out: " + session.error);
    }

    private void navigate(String path) throws Exception {
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_browser);
                    ((EditText) a.findViewById(R.id.address)).setText(url(path));
                    ((EditText) a.findViewById(R.id.address))
                            .onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_GO);
                });
        await(
                () ->
                        read(
                                a ->
                                        a.browserTabs.active().url.equals(url(path))
                                                && !a.browserTabs.active().loading
                                                && a.browserTabs
                                                        .active()
                                                        .title
                                                        .equals(
                                                                path.equals("/one")
                                                                        ? "One"
                                                                        : path.equals("/two")
                                                                                ? "Two"
                                                                                : path.equals(
                                                                                                "/opener")
                                                                                        ? "Opener"
                                                                                        : path
                                                                                                        .equals(
                                                                                                                "/child")
                                                                                                ? "Child"
                                                                                                : path)));
    }

    private String js(String code) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<String> value = new AtomicReference<>();
        scenario.onActivity(
                a ->
                        a.browserTabs
                                .active()
                                .view
                                .evaluateJavascript(
                                        code,
                                        v -> {
                                            value.set(v);
                                            done.countDown();
                                        }));
        assertTrue(done.await(5, TimeUnit.SECONDS));
        return value.get();
    }

    private void newTab() throws Exception {
        scenario.onActivity(a -> a.findViewById(R.id.browser_new_tab).performClick());
    }

    private void menu(String action) throws Exception {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        scenario.onActivity(a -> a.findViewById(R.id.browser_menu).performClick());
        click(null, action);
    }

    private void setDialogText(String id, String value) throws Exception {
        for (int i = 0; i < 100; i++) {
            AccessibilityNodeInfo found =
                    node(
                            InstrumentationRegistry.getInstrumentation()
                                    .getUiAutomation()
                                    .getRootInActiveWindow(),
                            BuildConfig.APPLICATION_ID + ":id/" + id,
                            null);
            if (found != null) {
                Bundle args = new Bundle();
                args.putCharSequence(
                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value);
                assertTrue(found.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args));
                return;
            }
            Thread.sleep(50);
        }
        fail("Missing input: " + id);
    }

    private void disableCache(boolean disabled) {
        scenario.onActivity(
                a -> {
                    try {
                        var field = MainActivity.class.getDeclaredField("browserHub");
                        field.setAccessible(true);
                        var hub = (BrowserHub) field.get(a);
                        hub.show(BrowserHub.Screen.SETTINGS);
                        var df = BrowserHub.class.getDeclaredField("dialog");
                        df.setAccessible(true);
                        var dialog = (android.app.Dialog) df.get(hub);
                        var toggle =
                                (com.google.android.material.materialswitch.MaterialSwitch)
                                        dialog.findViewById(R.id.browser_disable_cache);
                        if (toggle.isChecked() != disabled) toggle.performClick();
                        hub.dismiss();
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });
    }

    private void cacheNavigate(String path) throws Exception {
        navigate(path);
        await(
                () -> {
                    try {
                        return "true"
                                .equals(
                                        js(
                                                "location.href==="
                                                        + org.json.JSONObject.quote(url(path))
                                                        + " && document.readyState==='complete' && typeof window.cacheVersion==='number'"));
                    } catch (Exception e) {
                        return false;
                    }
                });
    }

    @Test
    public void imageHeavyPageLoadsAndPersistsEveryResponse() throws Exception {
        Map<String, ProxyEngine.Exchange> captures = new ConcurrentHashMap<>();
        Consumer<HistoryStore.Change> observer =
                change -> {
                    var item = change.after();
                    if (item != null && item.request().uri().getPath().startsWith("/burst-image-"))
                        captures.put(item.id(), item);
                };
        session.observeHistory(observer);
        try {
            navigate("/image-burst");
            assertEquals(
                    "200",
                    js(
                            "Array.from(document.images).filter(x=>x.complete&&x.naturalWidth>0).length"));
            await(
                    () ->
                            captures.size() == 200
                                    && captures.values().stream()
                                            .allMatch(x -> x.response() != null));
            session.flush().get(15, TimeUnit.SECONDS);
            for (var item : captures.values()) {
                assertEquals(item.error(), 200, item.response().status());
                assertTrue(item.responseBytes() > 32768);
                assertEquals("Completed", item.state());
            }
            assertEquals(
                    200,
                    counts.keySet().stream().filter(x -> x.startsWith("/burst-image-")).count());
            navigate("/one");
            assertEquals("One", read(a -> a.browserTabs.active().title));
        } finally {
            session.removeHistoryObserver(observer);
        }
    }

    @Test
    public void disableHttpCacheBypassesCachedResourcesAndPersistsAcrossTabsAndRecreation()
            throws Exception {
        assertFalse(browserPreferences.disableCache());
        scenario.onActivity(
                a ->
                        assertEquals(
                                android.webkit.WebSettings.LOAD_DEFAULT,
                                a.browserTabs.active().view.getSettings().getCacheMode()));
        disableCache(true);
        assertTrue(browserPreferences.disableCache());
        cacheNavigate("/cache-first");
        assertEquals(1, count("/cache-resource.js"));
        assertEquals("1", js("window.cacheVersion"));
        newTab();
        cacheNavigate("/cache-second");
        String version = js("window.cacheVersion");
        assertEquals(
                "Mode="
                        + read(a -> a.browserTabs.active().view.getSettings().getCacheMode())
                        + ", version="
                        + version
                        + ", url="
                        + js("location.href")
                        + ", counts="
                        + counts,
                2,
                count("/cache-resource.js"));
        assertEquals("2", version);
        js("document.getElementById('draft').value='keep this draft'");
        int before = count("/cache-second");
        var view = read(a -> a.browserTabs.active().view);
        disableCache(false);
        assertFalse(browserPreferences.disableCache());
        assertEquals(before, count("/cache-second"));
        assertSame(view, read(a -> a.browserTabs.active().view));
        assertEquals("\"keep this draft\"", js("document.getElementById('draft').value"));
        scenario.onActivity(
                a -> {
                    for (var tab : a.browserTabs.tabs())
                        if (tab.view != null)
                            assertEquals(
                                    android.webkit.WebSettings.LOAD_DEFAULT,
                                    tab.view.getSettings().getCacheMode());
                });
        cacheNavigate("/cache-normal-first");
        int cached = count("/cache-resource.js");
        cacheNavigate("/cache-normal-second");
        assertEquals(
                "Fresh resource must come from the HTTP cache",
                cached,
                count("/cache-resource.js"));
        disableCache(true);
        assertEquals(cached, count("/cache-resource.js"));
        cacheNavigate("/cache-bypassed");
        assertEquals(cached + 1, count("/cache-resource.js"));
        scenario.recreate();
        Thread.sleep(600);
        assertTrue(new BrowserPreferences(context).disableCache());
        scenario.onActivity(
                a -> {
                    for (var tab : a.browserTabs.tabs())
                        if (tab.view != null)
                            assertEquals(
                                    android.webkit.WebSettings.LOAD_NO_CACHE,
                                    tab.view.getSettings().getCacheMode());
                });
        disableCache(false);
        newTab();
        scenario.onActivity(
                a ->
                        assertEquals(
                                android.webkit.WebSettings.LOAD_DEFAULT,
                                a.browserTabs.active().view.getSettings().getCacheMode()));
        scenario.recreate();
        Thread.sleep(600);
        assertFalse(new BrowserPreferences(context).disableCache());
        scenario.onActivity(
                a ->
                        assertEquals(
                                android.webkit.WebSettings.LOAD_DEFAULT,
                                a.browserTabs.active().view.getSettings().getCacheMode()));
    }

    private void desktop(boolean enabled) throws Exception {
        String path = read(a -> android.net.Uri.parse(a.browserTabs.active().url).getPath());
        int before = count(path);
        scenario.onActivity(
                a -> {
                    try {
                        var f = MainActivity.class.getDeclaredField("browserHub");
                        f.setAccessible(true);
                        var hub = (BrowserHub) f.get(a);
                        hub.show(BrowserHub.Screen.MENU);
                        var df = BrowserHub.class.getDeclaredField("dialog");
                        df.setAccessible(true);
                        var toggle =
                                (com.google.android.material.materialswitch.MaterialSwitch)
                                        ((android.app.Dialog) df.get(hub))
                                                .findViewById(R.id.browser_desktop_site);
                        assertTrue(toggle.isEnabled());
                        assertEquals(!enabled, toggle.isChecked());
                        toggle.performClick();
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });
        await(
                () ->
                        count(path) > before
                                && read(
                                        a ->
                                                !a.browserTabs.active().loading
                                                        && !a.browserTabs.active()
                                                                .pendingDisplayMode));
        await(
                () -> {
                    try {
                        return "true"
                                .equals(
                                        js(
                                                "document.readyState==='complete' && navigator.userAgent.includes('X11; Linux x86_64')==="
                                                        + enabled));
                    } catch (Exception e) {
                        return false;
                    }
                });
    }

    @Test
    public void desktopModeChangesRealRequestsAndViewportAndRestoresMobilePerTab()
            throws Exception {
        browserPreferences.setUserAgent("");
        scenario.onActivity(a -> a.browserTabs.applyPreferences());
        navigate("/desktop-wide");
        String originalUa = agents.get("/desktop-wide");
        float mobileWidth = Float.parseFloat(js("window.innerWidth"));
        String first = read(a -> a.browserTabs.active().id);
        desktop(true);
        assertTrue(agents.get("/desktop-wide").contains("X11; Linux x86_64"));
        assertFalse(agents.get("/desktop-wide").contains(" Mobile"));
        float desktopWidth = Float.parseFloat(js("window.innerWidth"));
        if (context.getResources().getConfiguration().screenWidthDp < 600)
            assertTrue(
                    "A wide viewport is used without a mobile viewport declaration",
                    desktopWidth > mobileWidth + 200);
        scenario.onActivity(
                a -> {
                    var settings = a.browserTabs.active().view.getSettings();
                    assertTrue(settings.getUseWideViewPort());
                    assertTrue(settings.getLoadWithOverviewMode());
                    assertTrue(settings.getBuiltInZoomControls());
                    if (androidx.webkit.WebViewFeature.isFeatureSupported(
                            androidx.webkit.WebViewFeature.USER_AGENT_METADATA)) {
                        var hints =
                                androidx.webkit.WebSettingsCompat.getUserAgentMetadata(settings);
                        assertFalse(hints.isMobile());
                        assertEquals("Linux", hints.getPlatform());
                    }
                });
        var snapshot = read(a -> a.browserTabs.snapshot());
        Workspace saved = new Workspace("", "", "", "", null, "", snapshot);
        assertTrue(Workspace.decode(saved.encode()).browser().tabs().get(0).desktop());
        newTab();
        assertFalse(read(a -> a.browserTabs.active().desktop));
        scenario.onActivity(a -> a.browserTabs.select(first));
        assertTrue(read(a -> a.browserTabs.active().desktop));
        scenario.recreate();
        Thread.sleep(600);
        await(() -> read(a -> a.browserTabs.active().desktop && !a.browserTabs.active().loading));
        assertTrue(read(a -> a.browserTabs.active().view.getSettings().getUseWideViewPort()));
        desktop(false);
        assertEquals(originalUa, agents.get("/desktop-wide"));
        scenario.onActivity(
                a -> {
                    var settings = a.browserTabs.active().view.getSettings();
                    assertFalse(settings.getUseWideViewPort());
                    assertFalse(settings.getLoadWithOverviewMode());
                    assertFalse(settings.getBuiltInZoomControls());
                    if (androidx.webkit.WebViewFeature.isFeatureSupported(
                            androidx.webkit.WebViewFeature.USER_AGENT_METADATA))
                        assertEquals(
                                "Android",
                                androidx.webkit.WebSettingsCompat.getUserAgentMetadata(settings)
                                        .getPlatform());
                });
    }

    @Test
    public void desktopSwitchFitsTheWholePageOnceAndKeepsSubsequentManualZoom() throws Exception {
        navigate("/desktop-fixed");
        await(
                () -> {
                    try {
                        return "\"complete\"".equals(js("document.readyState"));
                    } catch (Exception e) {
                        return false;
                    }
                });
        js("scrollTo(0,120)");
        await(
                () -> {
                    try {
                        return Double.parseDouble(js("scrollY")) > 20;
                    } catch (Exception e) {
                        return false;
                    }
                });
        desktop(true);
        await(
                () -> {
                    try {
                        return Double.parseDouble(
                                        js(
                                                "visualViewport.width/document.documentElement.scrollWidth"))
                                > .98;
                    } catch (Exception e) {
                        return false;
                    }
                });
        await(
                () ->
                        read(
                                a ->
                                        !a.browserTabs.active().pendingDisplayMode
                                                && a.browserTabs.active().view.getAlpha() == 1f));
        Thread.sleep(1500);
        assertTrue(
                "The restored mobile scroll state must not restore its zoom",
                Double.parseDouble(js("visualViewport.width/document.documentElement.scrollWidth"))
                        > .98);
        assertEquals(
                "\"width=device-width,initial-scale=1\"",
                js("document.querySelector('meta[name=viewport]').content"));
        scenario.onActivity(a -> a.browserTabs.active().view.zoomBy(1.5f));
        await(
                () -> {
                    try {
                        return Double.parseDouble(
                                        js(
                                                "visualViewport.width/document.documentElement.scrollWidth"))
                                < .8;
                    } catch (Exception e) {
                        return false;
                    }
                });
        scenario.onActivity(a -> a.browserTabs.applyPreferences());
        Thread.sleep(250);
        assertTrue(
                Double.parseDouble(js("visualViewport.width/document.documentElement.scrollWidth"))
                        < .8);
        desktop(false);
        assertEquals(1d, Double.parseDouble(js("visualViewport.scale")), .03);
    }

    @Test
    public void canceledSameUrlFinishDoesNotConsumeTheDesktopFitBeforeTheReplacementIsReady()
            throws Exception {
        navigate("/desktop-late");
        await(
                () -> {
                    try {
                        return "\"complete\"".equals(js("document.readyState"));
                    } catch (Exception e) {
                        return false;
                    }
                });
        js("scrollTo(0,120)");
        scenario.onActivity(
                a -> {
                    try {
                        var f = MainActivity.class.getDeclaredField("browserHub");
                        f.setAccessible(true);
                        var hub = (BrowserHub) f.get(a);
                        hub.show(BrowserHub.Screen.MENU);
                        var d = BrowserHub.class.getDeclaredField("dialog");
                        d.setAccessible(true);
                        ((com.google.android.material.materialswitch.MaterialSwitch)
                                        ((android.app.Dialog) d.get(hub))
                                                .findViewById(R.id.browser_desktop_site))
                                .performClick();
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });
        assertTrue(desktopStylesRequested.await(5, TimeUnit.SECONDS));
        assertEquals(0f, (float) read(a -> a.browserTabs.active().view.getAlpha()), 0f);
        assertNotEquals("\"complete\"", js("document.readyState"));
        // Reproduce an old same-URL completion while the replacement document is waiting for CSS.
        scenario.onActivity(
                a -> {
                    var tab = a.browserTabs.active();
                    tab.view.getWebViewClient().onPageFinished(tab.view, url("/desktop-late"));
                });
        Thread.sleep(250);
        assertEquals(
                "Intermediate reload frames remain hidden",
                0f,
                (float) read(a -> a.browserTabs.active().view.getAlpha()),
                0f);
        desktopStylesRelease.countDown();
        await(
                () -> {
                    try {
                        return "\"complete\"".equals(js("document.readyState"))
                                && Double.parseDouble(
                                                js(
                                                        "visualViewport.width/document.documentElement.scrollWidth"))
                                        > .98;
                    } catch (Exception e) {
                        return false;
                    }
                });
        await(
                () ->
                        read(
                                a ->
                                        !a.browserTabs.active().pendingDisplayMode
                                                && a.browserTabs.active().view.getAlpha() == 1f));
        Thread.sleep(1500);
        assertTrue(
                Double.parseDouble(js("visualViewport.width/document.documentElement.scrollWidth"))
                        > .98);
    }

    @Test
    public void stoppingDesktopReloadRestoresVisibilityAndIgnoresLateFitCallbacks()
            throws Exception {
        navigate("/desktop-late");
        await(
                () -> {
                    try {
                        return "\"complete\"".equals(js("document.readyState"));
                    } catch (Exception e) {
                        return false;
                    }
                });
        scenario.onActivity(
                a -> {
                    a.browserTabs.setDesktop(true);
                    assertEquals(0f, a.browserTabs.active().view.getAlpha(), 0f);
                });
        assertTrue(desktopStylesRequested.await(5, TimeUnit.SECONDS));
        scenario.onActivity(
                a -> {
                    a.browserTabs.stop();
                    assertFalse(a.browserTabs.active().pendingDisplayMode);
                    assertEquals(1f, a.browserTabs.active().view.getAlpha(), 0f);
                });
        desktopStylesRelease.countDown();
        navigate("/one");
        Thread.sleep(500);
        assertEquals(1f, (float) read(a -> a.browserTabs.active().view.getAlpha()), 0f);
        assertFalse(read(a -> a.browserTabs.active().pendingDisplayMode));
    }

    @Test
    public void mobileSwitchHidesIntermediateFramesUntilTheReplacementIsReady() throws Exception {
        navigate("/mobile-late");
        desktop(true);
        scenario.onActivity(
                a -> {
                    a.browserTabs.setDesktop(false);
                    assertEquals(0f, a.browserTabs.active().view.getAlpha(), 0f);
                });
        assertTrue(desktopStylesRequested.await(5, TimeUnit.SECONDS));
        scenario.onActivity(
                a -> {
                    var tab = a.browserTabs.active();
                    tab.view.getWebViewClient().onPageFinished(tab.view, url("/mobile-late"));
                });
        Thread.sleep(250);
        assertEquals(0f, (float) read(a -> a.browserTabs.active().view.getAlpha()), 0f);
        desktopStylesRelease.countDown();
        await(
                () ->
                        read(
                                a ->
                                        !a.browserTabs.active().loading
                                                && !a.browserTabs.active().pendingDisplayMode
                                                && a.browserTabs.active().view.getAlpha() == 1f));
        assertEquals(1d, Double.parseDouble(js("visualViewport.scale")), .03);
        assertEquals(
                "\"width=device-width,initial-scale=1\"",
                js("document.querySelector('meta[name=viewport]').content"));
        Thread.sleep(1500);
        assertEquals(1d, Double.parseDouble(js("visualViewport.scale")), .03);
    }

    @Test
    public void desktopKeepsCustomAgentForMobileAndRespectsTheSitesViewport() throws Exception {
        browserPreferences.setUserAgent("Fixture custom/1.0");
        scenario.onActivity(a -> a.browserTabs.applyPreferences());
        navigate("/desktop-responsive");
        assertEquals("Fixture custom/1.0", agents.get("/desktop-responsive"));
        String viewport = js("document.querySelector('meta[name=viewport]').content");
        desktop(true);
        assertEquals(viewport, js("document.querySelector('meta[name=viewport]').content"));
        browserPreferences.setUserAgent("Fixture custom/2.0");
        scenario.onActivity(a -> a.browserTabs.applyPreferences());
        assertTrue(
                read(
                        a ->
                                a.browserTabs
                                        .active()
                                        .view
                                        .getSettings()
                                        .getUserAgentString()
                                        .contains("X11; Linux x86_64")));
        desktop(false);
        assertEquals("Fixture custom/2.0", agents.get("/desktop-responsive"));
    }

    @Test
    public void findInPageCountsNavigatesWrapsAndClearsOnCloseOrNavigation() throws Exception {
        navigate("/find");
        scenario.onActivity(
                a ->
                        a.browserTabs
                                .active()
                                .view
                                .evaluateJavascript(
                                        "document.body.innerHTML='<p>Needle one</p><div style=\"height:1400px\"></div><p>needle two</p><p>NEEDLE three</p>'",
                                        null));
        menu("Find in page");
        await(
                () ->
                        read(
                                a -> {
                                    var insets =
                                            androidx.core.view.ViewCompat.getRootWindowInsets(
                                                    a.findViewById(R.id.browser_find_bar));
                                    return insets != null
                                            && insets.isVisible(
                                                    androidx.core.view.WindowInsetsCompat.Type
                                                            .ime());
                                }));
        setDialogText("browser_find_query", "needle");
        awaitFind("1/3");
        assertTrue(read(a -> a.findViewById(R.id.webview).isShown()));
        assertEquals(View.GONE, (int) read(a -> a.findViewById(R.id.navigation).getVisibility()));
        Thread.sleep(600);
        var image = InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (var out =
                new FileOutputStream(
                        new File(context.getCacheDir(), "find-in-page-keyboard.png"))) {
            image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
        } finally {
            image.recycle();
        }
        click(BuildConfig.APPLICATION_ID + ":id/browser_find_next", null);
        awaitFind("2/3");
        await(() -> read(a -> a.browserTabs.active().view.getScrollY() > 0));
        click(BuildConfig.APPLICATION_ID + ":id/browser_find_next", null);
        awaitFind("3/3");
        click(BuildConfig.APPLICATION_ID + ":id/browser_find_next", null);
        awaitFind("1/3");
        click(BuildConfig.APPLICATION_ID + ":id/browser_find_previous", null);
        awaitFind("3/3");
        AtomicBoolean lastVisible = new AtomicBoolean();
        AtomicReference<String> geometry = new AtomicReference<>();
        long scrollDeadline = System.currentTimeMillis() + 5000;
        while (!lastVisible.get() && System.currentTimeMillis() < scrollDeadline) {
            CountDownLatch visible = new CountDownLatch(1);
            scenario.onActivity(
                    a ->
                            a.browserTabs
                                    .active()
                                    .view
                                    .evaluateJavascript(
                                            "(()=>{const r=document.body.lastElementChild.getBoundingClientRect();return {visible:r.top>=0 && r.bottom<=innerHeight,top:r.top,bottom:r.bottom,height:innerHeight,scroll:scrollY}})()",
                                            value -> {
                                                geometry.set(value);
                                                try {
                                                    lastVisible.set(
                                                            new org.json.JSONObject(value)
                                                                    .getBoolean("visible"));
                                                } catch (Exception ignored) {
                                                }
                                                visible.countDown();
                                            }));
            assertTrue(visible.await(5, TimeUnit.SECONDS));
            if (!lastVisible.get()) Thread.sleep(100);
        }
        assertTrue(
                "Selected result must be visible in the page: " + geometry.get(),
                lastVisible.get());
        image = InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (var out =
                new FileOutputStream(
                        new File(context.getCacheDir(), "find-in-page-selected.png"))) {
            image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
        } finally {
            image.recycle();
        }
        setDialogText("browser_find_query", "missing-word");
        awaitFind("0/0");
        assertFalse(read(a -> a.findViewById(R.id.browser_find_next).isEnabled()));
        setDialogText("browser_find_query", "");
        awaitFind("");
        setDialogText("browser_find_query", "one");
        awaitFind("1/1");
        click(BuildConfig.APPLICATION_ID + ":id/browser_find_close", null);
        assertFalse(read(a -> a.browserFind.active()));
        assertEquals(
                View.VISIBLE,
                (int) read(a -> a.findViewById(R.id.browser_address_bar).getVisibility()));
        menu("Find in page");
        awaitFind("");
        setDialogText("browser_find_query", "needle");
        awaitFind("1/3");
        scenario.onActivity(a -> a.browserTabs.navigate(url("/after-find")));
        await(() -> !read(a -> a.browserFind.active()));
        menu("Find in page");
        scenario.onActivity(a -> a.browserTabs.newTab("", true));
        await(() -> !read(a -> a.browserFind.active()));
    }

    private void awaitFind(String value) throws Exception {
        await(
                () ->
                        read(
                                a ->
                                        ((android.widget.TextView)
                                                        a.findViewById(R.id.browser_find_count))
                                                .getText()
                                                .toString()
                                                .equals(value)));
    }

    @Test
    public void focusedSearchShowsLocalSuggestionsAndOpensHistoryResult() throws Exception {
        navigate("/two");
        BrowserLibrary library = BrowserLibrary.get(context);
        String term = "Gingersnap fixture " + server.getLocalPort();
        library.searched(term).get();
        library.visit(url("/one"), "Fixture page one").get();
        library.visit(url("/one"), "Fixture page one").get();
        library.visit(url("/two"), "Fixture page two").get();
        scenario.onActivity(
                a -> {
                    EditText field = a.findViewById(R.id.address);
                    field.requestFocus();
                    field.selectAll();
                    assertTrue(a.findViewById(R.id.browser_suggestions).isShown());
                    assertFalse(a.findViewById(R.id.navigation).isShown());
                    assertFalse(a.findViewById(R.id.webview).isShown());
                });
        await(
                () ->
                        node(
                                        InstrumentationRegistry.getInstrumentation()
                                                .getUiAutomation()
                                                .getRootInActiveWindow(),
                                        null,
                                        "Open suggestion: " + term)
                                != null);
        Thread.sleep(250);
        var screenshot =
                InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (FileOutputStream out =
                new FileOutputStream(
                        new File(
                                context.getExternalFilesDir(null),
                                "browser-search-suggestions.png"))) {
            screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
        }
        click(null, "Use suggestion: " + term);
        assertEquals(
                term, read(a -> ((EditText) a.findViewById(R.id.address)).getText().toString()));
        assertEquals(0, count("/one"));
        scenario.onActivity(a -> ((EditText) a.findViewById(R.id.address)).setText(url("/")));
        await(
                () ->
                        node(
                                        InstrumentationRegistry.getInstrumentation()
                                                .getUiAutomation()
                                                .getRootInActiveWindow(),
                                        null,
                                        "Open suggestion: Fixture page one")
                                != null);
        click(null, "Open suggestion: Fixture page one");
        await(
                () ->
                        read(
                                a ->
                                        a.browserTabs.active().url.equals(url("/one"))
                                                && !a.browserTabs.active().loading));
        scenario.onActivity(
                a -> {
                    assertFalse(a.findViewById(R.id.browser_suggestions).isShown());
                    assertTrue(a.findViewById(R.id.navigation).isShown());
                    assertTrue(a.findViewById(R.id.webview).isShown());
                });
    }

    @Test
    public void faviconReceivedByWebViewAppearsInHistory() throws Exception {
        browserPreferences.setSaveHistory(true);
        navigate("/favicon-history");
        BrowserLibrary library = BrowserLibrary.get(context);
        await(
                () -> {
                    try {
                        var page =
                                library.page(
                                                BrowserLibrary.Kind.HISTORY,
                                                url("/favicon-history"),
                                                100)
                                        .get();
                        return page.total() == 1 && page.entries().get(0).favicon() != null;
                    } catch (Exception e) {
                        return false;
                    }
                });
        browserPreferences.setSaveHistory(false);
        menu("History");
        setDialogText("browser_library_search", url("/favicon-history"));
        await(
                () ->
                        node(
                                        InstrumentationRegistry.getInstrumentation()
                                                .getUiAutomation()
                                                .getRootInActiveWindow(),
                                        null,
                                        "Remove: /favicon-history")
                                != null);
        Thread.sleep(300);
        android.graphics.Bitmap screenshot =
                InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (FileOutputStream out =
                new FileOutputStream(
                        new File(context.getExternalFilesDir(null), "history-favicon-test.png"))) {
            screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
        }
    }

    @Test
    public void restoredTabIgnoresEventsFromItsPreviousWebView() throws Exception {
        navigate("/one");
        scenario.onActivity(
                a -> {
                    var tabs = a.browserTabs;
                    var tab = tabs.active();
                    var oldView = tab.view;
                    var client = oldView.getWebViewClient();
                    var chrome = oldView.getWebChromeClient();
                    var closed = tabs.closeForUndo(tab.id);
                    assertTrue(tabs.undoClose(closed));
                    assertSame(tab, tabs.active());
                    assertNotNull(tab.view);
                    assertNotSame(oldView, tab.view);
                    String title = tab.title;
                    String address = tab.url;
                    long revision = tab.documentRevision;
                    client.onPageStarted(oldView, url("/two"), null);
                    chrome.onReceivedTitle(oldView, "Obsolete title");
                    chrome.onCloseWindow(oldView);
                    assertSame(tab, tabs.active());
                    assertEquals(revision, tab.documentRevision);
                    assertEquals(address, tab.url);
                    assertEquals(title, tab.title);
                });
    }

    @Test
    public void tabOverviewCapturesViewportAndPreservesItWhenSwitching() throws Exception {
        navigate("/one");
        scenario.onActivity(a -> a.browserTabs.captureActivePreview());
        await(() -> read(a -> a.browserTabs.active().preview != null));
        scenario.onActivity(a -> assertEquals(320, a.browserTabs.active().preview.getWidth()));
        AtomicReference<String> first = new AtomicReference<>();
        scenario.onActivity(a -> first.set(a.browserTabs.active().id));
        newTab();
        navigate("/two");
        scenario.onActivity(a -> a.findViewById(R.id.browser_tabs).performClick());
        await(
                () ->
                        read(
                                a ->
                                        a.browserTabs.find(first.get()).preview != null
                                                && a.browserTabs.active().preview != null));
        Thread.sleep(400);
        android.graphics.Bitmap screenshot =
                InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (FileOutputStream out =
                new FileOutputStream(
                        new File(context.getExternalFilesDir(null), "tab-grid-test.png"))) {
            screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
        }
        click(null, "Close tab: Two");
        scenario.onActivity(
                a -> {
                    assertEquals(first.get(), a.browserTabs.active().id);
                    assertNotNull(a.browserTabs.active().preview);
                });
    }

    private boolean previewColor(BrowserTabs.Tab tab, int expected) {
        if (tab == null || tab.preview == null) return false;
        int pixel = tab.preview.getPixel(160, 200);
        return Math.abs(android.graphics.Color.red(pixel) - android.graphics.Color.red(expected))
                        < 20
                && Math.abs(
                                android.graphics.Color.green(pixel)
                                        - android.graphics.Color.green(expected))
                        < 20
                && Math.abs(
                                android.graphics.Color.blue(pixel)
                                        - android.graphics.Color.blue(expected))
                        < 20;
    }

    @Test
    public void backgroundTabsCaptureTheirOwnRenderedPageWithoutSelection() throws Exception {
        navigate("/preview-red");
        String original = read(a -> a.browserTabs.active().id);
        await(() -> read(a -> previewColor(a.browserTabs.active(), 0xffd02030)));
        String background = read(a -> a.browserTabs.newTab(url("/preview-blue"), false).id);
        try {
            await(() -> read(a -> previewColor(a.browserTabs.find(background), 0xff2040d0)));
        } catch (AssertionError error) {
            throw new AssertionError(
                    read(
                            a -> {
                                var t = a.browserTabs.find(background);
                                return "Background loaded="
                                        + t.loaded
                                        + ", loading="
                                        + t.loading
                                        + ", eligible="
                                        + t.previewEligible
                                        + ", visual="
                                        + t.visualReady
                                        + ", pending="
                                        + t.capturePending
                                        + ", size="
                                        + t.view.getWidth()
                                        + "x"
                                        + t.view.getHeight()
                                        + ", visibility="
                                        + t.view.getVisibility()
                                        + ", pixel="
                                        + (t.preview == null
                                                ? "none"
                                                : Integer.toHexString(
                                                        t.preview.getPixel(160, 200)));
                            }),
                    error);
        }
        assertEquals(original, read(a -> a.browserTabs.active().id));
        assertEquals(1, count("/preview-blue"));
        assertEquals(url("/preview-red"), read(a -> a.browserTabs.active().url));
        assertTrue(read(a -> previewColor(a.browserTabs.active(), 0xffd02030)));
        scenario.onActivity(
                a -> {
                    var tab = a.browserTabs.find(background);
                    assertEquals(View.INVISIBLE, tab.view.getVisibility());
                    assertFalse(tab.view.getSettings().getOffscreenPreRaster());
                });
    }

    @Test
    public void previewCacheRestoresInactiveTabsFromDiskWithoutLoadingThem() throws Exception {
        navigate("/preview-red");
        String red = read(a -> a.browserTabs.active().id);
        await(() -> read(a -> previewColor(a.browserTabs.active(), 0xffd02030)));
        newTab();
        navigate("/preview-blue");
        String blue = read(a -> a.browserTabs.active().id);
        await(() -> read(a -> previewColor(a.browserTabs.active(), 0xff2040d0)));
        session.previews.trimMemory();
        scenario.recreate();
        await(() -> read(a -> previewColor(a.browserTabs.find(red), 0xffd02030)));
        assertNull(read(a -> a.browserTabs.find(red).view));
        assertEquals(1, count("/preview-red"));
        var other =
                session.createProject("Preview isolation " + UUID.randomUUID())
                        .get(10, TimeUnit.SECONDS);
        try {
            session.openProject(other.id()).get(10, TimeUnit.SECONDS);
            await(
                    () ->
                            read(
                                    a ->
                                            a.browserTabs.tabs().size() == 1
                                                    && !a.browserTabs.active().hasPage));
            assertNull(read(a -> a.browserTabs.active().preview));
            session.openProject(fixture).get(10, TimeUnit.SECONDS);
            await(
                    () ->
                            read(
                                    a ->
                                            a.browserTabs.active().id.equals(blue)
                                                    && previewColor(
                                                            a.browserTabs.find(red), 0xffd02030)));
            assertNull(read(a -> a.browserTabs.find(red).view));
            assertEquals(1, count("/preview-red"));
        } finally {
            session.openProject(fixture).get(10, TimeUnit.SECONDS);
            session.deleteProject(other.id()).get(10, TimeUnit.SECONDS);
        }
    }

    @Test
    public void previewRefreshesAfterNavigationAndSurvivesSuspension() throws Exception {
        navigate("/preview-red");
        String id = read(a -> a.browserTabs.active().id);
        await(() -> read(a -> previewColor(a.browserTabs.active(), 0xffd02030)));
        navigate("/preview-blue");
        await(
                () ->
                        read(
                                a ->
                                        previewColor(a.browserTabs.active(), 0xff2040d0)
                                                && a.browserTabs
                                                        .active()
                                                        .previewUrl
                                                        .equals(url("/preview-blue"))));
        scenario.onActivity(a -> a.browserTabs.navigate(url("/preview-blue") + "#section"));
        await(
                () ->
                        read(
                                a ->
                                        !a.browserTabs.active().loading
                                                && a.browserTabs
                                                        .active()
                                                        .previewUrl
                                                        .endsWith("#section")
                                                && previewColor(
                                                        a.browserTabs.active(), 0xff2040d0)));
        assertEquals(1, count("/preview-blue"));
        for (int i = 0; i < 4; i++) {
            newTab();
            navigate("/preview-green");
        }
        assertNull(read(a -> a.browserTabs.find(id).view));
        assertTrue(read(a -> previewColor(a.browserTabs.find(id), 0xff2040d0)));
        assertTrue(
                read(a -> a.browserTabs.tabs().stream().filter(t -> t.view != null).count())
                        <= BrowserTabs.MAX_LIVE);
    }

    @Test
    public void browserLibraryRecordsPagesSearchesBookmarksAndDeletesOnlyBrowserRecords()
            throws Exception {
        browserPreferences.setSaveHistory(true);
        navigate("/library");
        browserPreferences.setSaveHistory(false);
        BrowserLibrary library = BrowserLibrary.get(context);
        await(
                () -> {
                    try {
                        return library.page(BrowserLibrary.Kind.HISTORY, url("/library"), 100)
                                        .get()
                                        .total()
                                > 0;
                    } catch (Exception e) {
                        return false;
                    }
                });
        List<String> httpIds = session.history().stream().map(x -> x.id()).toList();
        menu("History");
        var historyRoot =
                node(
                        InstrumentationRegistry.getInstrumentation()
                                .getUiAutomation()
                                .getRootInActiveWindow(),
                        BuildConfig.APPLICATION_ID + ":id/browser_hub",
                        null);
        assertNotNull(historyRoot);
        android.graphics.Rect historyBounds = new android.graphics.Rect();
        historyRoot.getBoundsInScreen(historyBounds);
        assertTrue(
                historyBounds.height()
                        > context.getResources().getDisplayMetrics().heightPixels * .88);
        assertNull(
                node(
                        InstrumentationRegistry.getInstrumentation()
                                .getUiAutomation()
                                .getRootInActiveWindow(),
                        BuildConfig.APPLICATION_ID + ":id/browser_menu_handle",
                        null));
        click(BuildConfig.APPLICATION_ID + ":id/browser_history_clear", null);
        click(null, "Cancel");
        setDialogText("browser_library_search", url("/library"));
        await(
                () ->
                        node(
                                        InstrumentationRegistry.getInstrumentation()
                                                .getUiAutomation()
                                                .getRootInActiveWindow(),
                                        null,
                                        "Remove: /library")
                                != null);
        var remove =
                node(
                        InstrumentationRegistry.getInstrumentation()
                                .getUiAutomation()
                                .getRootInActiveWindow(),
                        null,
                        "Remove: /library");
        android.graphics.Rect removeBounds = new android.graphics.Rect();
        remove.getBoundsInScreen(removeBounds);
        assertEquals(
                historyBounds.right
                        - Math.round(16 * context.getResources().getDisplayMetrics().density),
                removeBounds.right,
                2);
        click(null, "Remove: /library");
        await(
                () -> {
                    try {
                        return library.page(BrowserLibrary.Kind.HISTORY, url("/library"), 100)
                                        .get()
                                        .total()
                                == 0;
                    } catch (Exception e) {
                        return false;
                    }
                });
        assertTrue(session.history().stream().map(x -> x.id()).toList().containsAll(httpIds));
        click(null, "Back");
        click(null, "Bookmark page");
        setDialogText("browser_bookmark_title", "Saved fixture");
        click(null, "Save");
        await(
                () -> {
                    try {
                        return library.bookmark(url("/library")).get() != null;
                    } catch (Exception e) {
                        return false;
                    }
                });
        click(null, "Bookmarks");
        assertLibraryFullscreen(historyBounds);
        setDialogText("browser_library_search", url("/library"));
        click(null, "Remove: Saved fixture");
        await(
                () -> {
                    try {
                        return library.bookmark(url("/library")).get() == null;
                    } catch (Exception e) {
                        return false;
                    }
                });
        click(null, "Back");
        click(null, "Downloads");
        click(null, "Back");
        click(null, "Browser settings");
        assertLibraryFullscreen(historyBounds);
        click(BuildConfig.APPLICATION_ID + ":id/browser_data", null);
        click(null, "Cancel");
    }

    private void assertLibraryFullscreen(android.graphics.Rect expected) {
        var window =
                InstrumentationRegistry.getInstrumentation()
                        .getUiAutomation()
                        .getRootInActiveWindow();
        var hub = node(window, BuildConfig.APPLICATION_ID + ":id/browser_hub", null);
        assertNotNull(hub);
        android.graphics.Rect bounds = new android.graphics.Rect();
        hub.getBoundsInScreen(bounds);
        assertEquals(expected, bounds);
        assertNull(node(window, BuildConfig.APPLICATION_ID + ":id/browser_menu_handle", null));
    }

    @Test
    public void searchEngineAndUserAgentSettingsPersistAndReachNewTabs() throws Exception {
        navigate("/one");
        menu("Browser settings");
        click(BuildConfig.APPLICATION_ID + ":id/browser_search_engine", null);
        click(null, "Google");
        assertEquals(BrowserAddress.Engine.GOOGLE, new BrowserPreferences(context).searchEngine());
        click(BuildConfig.APPLICATION_ID + ":id/browser_user_agent", null);
        setDialogText("browser_user_agent_value", "Gingersnap Browser Test/1.0");
        click(null, "Save");
        assertEquals("Gingersnap Browser Test/1.0", new BrowserPreferences(context).userAgent());
        click(null, "Back");
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        navigate("/agent");
        assertEquals("Gingersnap Browser Test/1.0", agents.get("/agent"));
        newTab();
        navigate("/agent-new");
        assertEquals("Gingersnap Browser Test/1.0", agents.get("/agent-new"));
        try {
            browserPreferences.setUserAgent("invalid\r\nheader");
            fail("Accepted a header injection");
        } catch (IllegalArgumentException expected) {
        }
    }

    @Test
    public void keyboardEnterAndImeSearchSubmitWithoutTheUiArrow() throws Exception {
        scenario.onActivity(
                a -> {
                    EditText field = a.findViewById(R.id.address);
                    field.requestFocus();
                    field.setText(url("/keyboard"));
                });
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER);
        await(() -> count("/keyboard") == 1 && read(a -> !a.browserTabs.active().loading));
        Thread.sleep(200);
        assertEquals(1, count("/keyboard"));
        scenario.onActivity(
                a -> {
                    EditText field = a.findViewById(R.id.address);
                    field.requestFocus();
                    field.setText(url("/ime-search"));
                    field.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
                });
        await(() -> count("/ime-search") == 1 && read(a -> !a.browserTabs.active().loading));
        scenario.onActivity(
                a -> {
                    EditText field = a.findViewById(R.id.address);
                    field.requestFocus();
                    field.setText(url("/ime-null"));
                    field.onEditorAction(android.view.inputmethod.EditorInfo.IME_NULL);
                });
        await(() -> count("/ime-null") == 1 && read(a -> !a.browserTabs.active().loading));
    }

    @Test
    public void compactToolbarNavigatesFromTheMenuAndCancelsAddressEditing() throws Exception {
        navigate("/one");
        navigate("/two");
        scenario.onActivity(
                a -> {
                    EditText field = a.findViewById(R.id.address);
                    field.requestFocus();
                    field.selectAll();
                    assertTrue(a.findViewById(R.id.browser_search_copy).isShown());
                    field.setText(url("/unsent"));
                    a.getOnBackPressedDispatcher().onBackPressed();
                    assertEquals(url("/two"), field.getText().toString());
                    assertFalse(a.findViewById(R.id.browser_search_copy).isShown());
                    assertEquals(url("/two"), a.browserTabs.active().url);
                });
        menu("Back");
        await(
                () ->
                        read(
                                a ->
                                        a.browserTabs.active().url.equals(url("/one"))
                                                && !a.browserTabs.active().loading));
        menu("Forward");
        await(
                () ->
                        read(
                                a ->
                                        a.browserTabs.active().url.equals(url("/two"))
                                                && !a.browserTabs.active().loading));
        int requests = count("/two");
        menu("Reload");
        await(() -> count("/two") > requests && read(a -> !a.browserTabs.active().loading));
        assertTrue(read(a -> a.findViewById(R.id.browser_menu).isShown()));
        assertEquals(0, count("/unsent"));
    }

    @Test
    public void liveTabsKeepTheirDomAndUseTheProxyWithoutMixingAddresses() throws Exception {
        navigate("/one");
        String first = read(a -> a.browserTabs.active().id);
        WebView firstView = read(a -> a.browserTabs.active().view);
        js("document.getElementById('draft').value='kept';window.token='one-token'");
        newTab();
        navigate("/two");
        assertEquals(2, (int) read(a -> a.browserTabs.tabs().size()));
        scenario.onActivity(a -> a.browserTabs.select(first));
        assertSame(firstView, read(a -> a.browserTabs.active().view));
        assertEquals("\"kept\"", js("document.getElementById('draft').value"));
        assertEquals("\"one-token\"", js("window.token"));
        assertEquals(1, count("/one"));
        scenario.onActivity(
                a ->
                        ((BottomNavigationView) a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_tools));
        scenario.onActivity(
                a ->
                        ((BottomNavigationView) a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_browser));
        assertSame(firstView, read(a -> a.findViewById(R.id.webview)));
        assertEquals(
                url("/one"),
                read(a -> ((EditText) a.findViewById(R.id.address)).getText().toString()));
        await(
                () ->
                        session.history().stream()
                                .anyMatch(
                                        x ->
                                                x.request().uri().toString().equals(url("/one"))
                                                        && x.response() != null));
        assertTrue(
                session.history().stream()
                        .anyMatch(
                                x ->
                                        x.request().uri().toString().equals(url("/two"))
                                                && x.response() != null));
    }

    private void touchLink(boolean longPress) throws Exception {
        final long down = SystemClock.uptimeMillis();
        scenario.onActivity(
                a -> {
                    WebView view = a.browserTabs.active().view;
                    long now = SystemClock.uptimeMillis();
                    float xy = 30 * a.getResources().getDisplayMetrics().density;
                    MotionEvent event =
                            MotionEvent.obtain(down, now, MotionEvent.ACTION_DOWN, xy, xy, 0);
                    event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                    view.dispatchTouchEvent(event);
                    event.recycle();
                });
        Thread.sleep(longPress ? 900 : 80);
        scenario.onActivity(
                a -> {
                    WebView view = a.browserTabs.active().view;
                    long now = SystemClock.uptimeMillis();
                    float xy = 30 * a.getResources().getDisplayMetrics().density;
                    MotionEvent event =
                            MotionEvent.obtain(down, now, MotionEvent.ACTION_UP, xy, xy, 0);
                    event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                    view.dispatchTouchEvent(event);
                    event.recycle();
                });
    }

    @Test
    public void navigationCancelsFileChoiceOnceAndRejectsConcurrentRequests() throws Exception {
        navigate("/one");
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        IntentFilter filter = new IntentFilter(Intent.ACTION_OPEN_DOCUMENT);
        filter.addCategory(Intent.CATEGORY_OPENABLE);
        filter.addDataType("*/*");
        var monitor =
                instrumentation.addMonitor(
                        filter,
                        new Instrumentation.ActivityResult(
                                android.app.Activity.RESULT_CANCELED, null),
                        true);
        var params =
                new FileChooserParams() {
                    public int getMode() {
                        return MODE_OPEN;
                    }

                    public String[] getAcceptTypes() {
                        return new String[0];
                    }

                    public boolean isCaptureEnabled() {
                        return false;
                    }

                    public CharSequence getTitle() {
                        return null;
                    }

                    public String getFilenameHint() {
                        return null;
                    }

                    public Intent createIntent() {
                        throw new AssertionError();
                    }
                };
        AtomicInteger cancelled = new AtomicInteger();
        try {
            await(
                    () ->
                            read(
                                    a ->
                                            a.hasWindowFocus()
                                                    && a.browserTabs.active().committedRevision
                                                            >= 0));
            scenario.onActivity(
                    a -> {
                        var view = a.browserTabs.active().view;
                        var chrome = view.getWebChromeClient();
                        assertTrue(
                                chrome.onShowFileChooser(
                                        view,
                                        files -> {
                                            assertNull(files);
                                            cancelled.incrementAndGet();
                                        },
                                        params));
                        assertFalse(chrome.onShowFileChooser(view, files -> fail(), params));
                        assertEquals(0, cancelled.get());
                        a.browserTabs.reload();
                        assertEquals(1, cancelled.get());
                    });
            instrumentation.waitForIdleSync();
            assertEquals(1, monitor.getHits());
            assertEquals(1, cancelled.get());
        } finally {
            instrumentation.removeMonitor(monitor);
        }
    }

    @Test
    public void realFilePickerCancelsThenUploadsThroughHiddenInput() throws Exception {
        Assume.assumeTrue(
                Build.VERSION.SDK_INT >= 29
                        && "true"
                                .equals(
                                        InstrumentationRegistry.getArguments()
                                                .getString("real_picker")));
        var resolver = context.getContentResolver();
        String name = "Caffè " + UUID.randomUUID().toString().substring(0, 6) + ".txt";
        ContentValues values = new ContentValues();
        values.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name);
        values.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "text/plain");
        var file =
                resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        assertNotNull(file);
        try {
            try (var stream = resolver.openOutputStream(file)) {
                stream.write("Gingersnap test payload".getBytes(StandardCharsets.UTF_8));
            }
            navigate("/upload");
            js(
                    """
                    document.body.innerHTML = `<form><input hidden type=file accept=".txt" name=source>
                    <button type=button style="position:fixed;inset:0;width:100%;height:100%">Pick</button></form>`;
                    const input = document.querySelector('input');
                    document.querySelector('button').onclick = () => input.click();
                    input.onchange = () => fetch('/upload', {method:'POST', body:new FormData(input.form)});
                    """);
            var ui = InstrumentationRegistry.getInstrumentation().getUiAutomation();
            touchLink(false);
            await(() -> node(ui.getRootInActiveWindow(), null, name) != null);
            assertTrue(
                    ui.performGlobalAction(
                            android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK));
            await(() -> read(a -> a.hasWindowFocus()));
            assertEquals("0", js("input.files.length"));
            touchLink(false);
            click(null, name);
            String body = uploads.poll(12, TimeUnit.SECONDS);
            assertNotNull(body);
            assertTrue(body.contains("filename=\"" + name + "\""));
            assertTrue(body.contains("Gingersnap test payload"));
            assertFalse(body.contains("content://"));

            String emptyName = "Empty " + name;
            values.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, emptyName);
            var empty =
                    resolver.insert(
                            android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            assertNotNull(empty);
            try {
                resolver.openOutputStream(empty).close();
                js(
                        """
                        input.multiple = true;
                        input.form.method = 'POST';
                        input.form.enctype = 'multipart/form-data';
                        input.onchange = () => input.form.submit();
                        """);
                touchLink(false);
                await(() -> node(ui.getRootInActiveWindow(), null, emptyName) != null);
                String prefix = ui.getRootInActiveWindow().getPackageName() + ":id/";
                selectDocumentIcon(ui, prefix, name);
                selectDocumentIcon(ui, prefix, emptyName);
                click(prefix + "action_menu_select", null);
                String multi = uploads.poll(12, TimeUnit.SECONDS);
                assertNotNull(multi);
                assertTrue(multi.contains("filename=\"" + name + "\""));
                assertTrue(multi.contains("filename=\"" + emptyName + "\""));
                assertTrue(multi.contains("Gingersnap test payload"));
            } finally {
                resolver.delete(empty, null, null);
            }
        } finally {
            resolver.delete(file, null, null);
        }
    }

    private void selectDocumentIcon(android.app.UiAutomation ui, String prefix, String target)
            throws Exception {
        ui.waitForIdle(300, 3000);
        var bounds = new android.graphics.Rect();
        var row = node(ui.getRootInActiveWindow(), null, target);

        while (row != null && !row.isClickable()) row = row.getParent();
        node(row, prefix + "icon", null).getBoundsInScreen(bounds);
        // DocumentsUI uses the input tool type to distinguish selection from opening.
        var finger = new MotionEvent.PointerProperties();
        finger.id = 0;
        finger.toolType = MotionEvent.TOOL_TYPE_FINGER;
        var point = new MotionEvent.PointerCoords();
        point.x = bounds.centerX();
        point.y = bounds.centerY();
        long down = SystemClock.uptimeMillis();
        for (int action : new int[] {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event =
                    MotionEvent.obtain(
                            down,
                            SystemClock.uptimeMillis(),
                            action,
                            1,
                            new MotionEvent.PointerProperties[] {finger},
                            new MotionEvent.PointerCoords[] {point},
                            0,
                            0,
                            1,
                            1,
                            0,
                            0,
                            InputDevice.SOURCE_TOUCHSCREEN,
                            0);
            assertTrue(ui.injectInputEvent(event, true));
            event.recycle();
        }
    }

    @Test
    public void targetBlankCreatesARealTabAndWindowCloseReturnsToItsOpener() throws Exception {
        navigate("/opener");
        desktop(true);
        WebView opener = read(a -> a.browserTabs.active().view);
        String openerId = read(a -> a.browserTabs.active().id);
        scenario.onActivity(a -> a.browserTabs.newTab("", false));
        js("window.open('/child','unwanted')");
        Thread.sleep(250);
        assertEquals(2, (int) read(a -> a.browserTabs.tabs().size()));
        touchLink(false);
        await(
                () ->
                        read(
                                a ->
                                        a.browserTabs.tabs().size() == 3
                                                && a.browserTabs.active().title.equals("Child")
                                                && !a.browserTabs.active().loading));
        assertEquals(
                url("/child"),
                read(a -> ((EditText) a.findViewById(R.id.address)).getText().toString()));
        assertTrue(count("/child") > 0);
        assertFalse("New popup starts in mobile mode", read(a -> a.browserTabs.active().desktop));
        assertFalse(agents.get("/child").contains("X11; Linux x86_64"));
        js("window.close()");
        await(() -> read(a -> a.browserTabs.tabs().size() == 2));
        assertEquals(openerId, read(a -> a.browserTabs.active().id));
        assertSame(opener, read(a -> a.browserTabs.active().view));
        assertTrue("Opener keeps its desktop choice", read(a -> a.browserTabs.active().desktop));
    }

    @Test
    public void oldTabsSuspendUnderMemoryPressureAndReloadThroughTheProxy() throws Exception {
        navigate("/one");
        String first = read(a -> a.browserTabs.active().id);
        WebView originalView = read(a -> a.browserTabs.active().view);
        for (int i = 0; i < 4; i++) {
            newTab();
            navigate("/tab-" + i);
        }
        assertEquals(5, (int) read(a -> a.browserTabs.tabs().size()));
        assertTrue(
                read(a -> a.browserTabs.tabs().stream().filter(t -> t.view != null).count())
                        <= BrowserTabs.MAX_LIVE);
        assertNull(read(a -> a.browserTabs.find(first).view));
        scenario.onActivity(a -> a.browserTabs.trim(true));
        assertEquals(
                1L,
                (long)
                        read(
                                a ->
                                        a.browserTabs.tabs().stream()
                                                .filter(t -> t.view != null)
                                                .count()));
        scenario.onActivity(a -> a.browserTabs.select(first));
        await(
                () ->
                        read(
                                a ->
                                        a.browserTabs.active().title.equals("One")
                                                && !a.browserTabs.active().loading));
        assertNotSame(originalView, read(a -> a.browserTabs.active().view));
        assertEquals(5, (int) read(a -> a.browserTabs.tabs().size()));
        assertTrue(count("/one") >= 2);
    }

    @Test
    public void projectSwitchAndActivityRecreationRestoreTabSetAndSelection() throws Exception {
        navigate("/one");
        String first = read(a -> a.browserTabs.active().id);
        newTab();
        navigate("/two");
        String second = read(a -> a.browserTabs.active().id);
        scenario.recreate();
        Thread.sleep(500);
        assertEquals(2, (int) read(a -> a.browserTabs.tabs().size()));
        assertEquals(second, read(a -> a.browserTabs.active().id));
        await(
                () ->
                        read(
                                a ->
                                        a.browserTabs.active().title.equals("Two")
                                                && !a.browserTabs.active().loading));
        var other =
                session.createProject("Other tabs " + UUID.randomUUID()).get(10, TimeUnit.SECONDS);
        try {
            session.openProject(other.id()).get(10, TimeUnit.SECONDS);
            await(
                    () ->
                            read(
                                    a ->
                                            a.browserTabs.tabs().size() == 1
                                                    && !a.browserTabs.active().hasPage));
            session.openProject(fixture).get(10, TimeUnit.SECONDS);
            await(
                    () ->
                            read(
                                    a ->
                                            a.browserTabs.tabs().size() == 2
                                                    && a.browserTabs.active().id.equals(second)));
            assertNotNull(read(a -> a.browserTabs.find(first)));
            await(
                    () ->
                            read(
                                    a ->
                                            a.browserTabs.active().loaded
                                                    && !a.browserTabs.active().loading));
            assertEquals(
                    url("/two"),
                    read(a -> ((EditText) a.findViewById(R.id.address)).getText().toString()));
        } finally {
            session.deleteProject(other.id()).get(10, TimeUnit.SECONDS);
        }
    }

    @Test
    public void projectWorkspaceStoresTabMetadataAndReadsTheOldFormat() throws Exception {
        Workspace old =
                Workspace.decode(
                        "{\"address\":\"https://example.org/old\",\"raw\":\"invalid draft\"}"
                                .getBytes(StandardCharsets.UTF_8));
        assertEquals("https://example.org/old", old.browser().tabs().get(0).url());
        assertFalse(old.browser().tabs().get(0).hasPage());
        assertEquals("invalid draft", old.repeaterRaw());
        BrowserState state =
                new BrowserState(
                        List.of(
                                new BrowserState.Tab(
                                        "one", "https://example.org/one", "One 🚀", true, true),
                                new BrowserState.Tab(
                                        "two", "https://example.org/two", "Two", true)),
                        "two");
        Workspace draft =
                new Workspace(
                        "https://example.org/two",
                        "https://example.org/replay",
                        "raw",
                        "scope",
                        null,
                        "last response",
                        state);
        Workspace restored = Workspace.decode(draft.encode());
        assertEquals(state, restored.browser());
        assertEquals("last response", restored.response());
    }

    private AccessibilityNodeInfo node(AccessibilityNodeInfo root, String id, String description) {
        if (root == null) return null;
        if (id != null && id.equals(root.getViewIdResourceName())
                || description != null
                        && (description.contentEquals(
                                        root.getContentDescription() == null
                                                ? ""
                                                : root.getContentDescription())
                                || description.contentEquals(
                                        root.getText() == null ? "" : root.getText()))) return root;
        for (int i = 0; i < root.getChildCount(); i++) {
            AccessibilityNodeInfo found = node(root.getChild(i), id, description);
            if (found != null) return found;
        }
        return null;
    }

    private void click(String id, String description) throws Exception {
        for (int i = 0; i < 100; i++) {
            AccessibilityNodeInfo found =
                    node(
                            InstrumentationRegistry.getInstrumentation()
                                    .getUiAutomation()
                                    .getRootInActiveWindow(),
                            id,
                            description);
            if (found != null) {
                while (found != null && !found.isClickable()) found = found.getParent();
                if (found != null
                        && found.isEnabled()
                        && found.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return;
            }
            Thread.sleep(50);
        }
        fail("Missing control: " + id + " / " + description);
    }

    @Test
    public void tabOverviewHasSameBoundsWhenOpenedWhileSearchKeyboardIsVisible() throws Exception {
        navigate("/one");
        scenario.onActivity(a -> a.findViewById(R.id.browser_tabs).performClick());
        var first = overviewBounds();
        scenario.onActivity(
                a -> {
                    try {
                        var dialog = a.tabOverviewDialog();
                        assertFalse(
                                dialog
                                        instanceof
                                        com.google.android.material.bottomsheet.BottomSheetDialog);
                        assertEquals(
                                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                                dialog.getWindow().getAttributes().width);
                        assertEquals(
                                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                                dialog.getWindow().getAttributes().height);
                        assertEquals(dialog.getWindow().getDecorView().getHeight(), first.height());
                    } catch (Exception e) {
                        throw new AssertionError(e);
                    }
                });
        InstrumentationRegistry.getInstrumentation()
                .getUiAutomation()
                .performGlobalAction(
                        android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK);
        Thread.sleep(300);
        scenario.onActivity(
                a -> {
                    EditText address = a.findViewById(R.id.address);
                    address.requestFocus();
                    ((android.view.inputmethod.InputMethodManager)
                                    a.getSystemService(Context.INPUT_METHOD_SERVICE))
                            .showSoftInput(
                                    address,
                                    android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
                });
        await(
                () ->
                        read(
                                a ->
                                        androidx.core.view.ViewCompat.getRootWindowInsets(
                                                        a.findViewById(android.R.id.content))
                                                .isVisible(
                                                        androidx.core.view.WindowInsetsCompat.Type
                                                                .ime())));
        // Exercise the same action while search still owns IME insets, before hide completes.
        scenario.onActivity(a -> a.findViewById(R.id.browser_tabs).performClick());
        var second = overviewBounds();
        assertEquals(
                "Overview height must not depend on the keyboard", first.height(), second.height());
        assertEquals("Overview top must be consistent", first.top, second.top);
        var screenshot =
                InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (FileOutputStream out =
                new FileOutputStream(
                        new File(context.getExternalFilesDir(null), "tabs-from-search.png"))) {
            screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
        }
    }

    private android.graphics.Rect overviewBounds() throws Exception {
        return stableBounds(BuildConfig.APPLICATION_ID + ":id/browser_tabs_overview", null);
    }

    private android.graphics.Rect stableBounds(String id, String description) throws Exception {
        android.graphics.Rect previous = null;
        int stable = 0;
        for (int i = 0; i < 60; i++) {
            var found =
                    node(
                            InstrumentationRegistry.getInstrumentation()
                                    .getUiAutomation()
                                    .getRootInActiveWindow(),
                            id,
                            description);
            if (found != null) {
                var bounds = new android.graphics.Rect();
                found.getBoundsInScreen(bounds);
                if (bounds.equals(previous) && bounds.height() > 0) {
                    if (++stable >= 5) return bounds;
                } else stable = 0;
                previous = bounds;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Unstable or missing control: " + id + " / " + description);
    }

    @Test
    public void materialSelectorSwitchesAndClosesTabsWhileKeepingHistory() throws Exception {
        navigate("/one");
        String first = read(a -> a.browserTabs.active().id);
        newTab();
        navigate("/two");
        scenario.onActivity(a -> a.findViewById(R.id.browser_tabs).performClick());
        click(null, "Switch to tab: One");
        assertEquals(first, read(a -> a.browserTabs.active().id));
        scenario.onActivity(a -> a.findViewById(R.id.browser_tabs).performClick());
        click(null, "Close tab: One");
        await(() -> read(a -> a.browserTabs.tabs().size() == 1));
        click(null, "Close tab: Two");
        await(() -> read(a -> a.browserTabs.tabs().size() == 1 && !a.browserTabs.active().hasPage));
        assertTrue(session.historyCount >= 2);
        click(BuildConfig.APPLICATION_ID + ":id/tabs_overview_new", null);
        await(() -> read(a -> a.browserTabs.tabs().size() == 2));
    }

    @Test
    public void longPressOpensBackgroundTabWithoutOverwritingCurrentAddress() throws Exception {
        navigate("/opener");
        String originalTab = read(a -> a.browserTabs.active().id);
        touchLink(true);
        click(null, "Open in background tab");
        await(() -> read(a -> a.browserTabs.tabs().size() == 2));
        await(() -> count("/child") > 0);
        assertEquals(originalTab, read(a -> a.browserTabs.active().id));
        assertEquals(
                url("/opener"),
                read(a -> ((EditText) a.findViewById(R.id.address)).getText().toString()));
    }

    private ClipData clipboard() {
        return read(a -> a.getSystemService(ClipboardManager.class).getPrimaryClip());
    }

    private void restoreClipboard(ClipData clip) {
        scenario.onActivity(
                a -> {
                    var manager = a.getSystemService(ClipboardManager.class);
                    if (clip != null) manager.setPrimaryClip(clip);
                    else manager.clearPrimaryClip();
                });
    }

    @Test
    public void longPressLinkCopiesItsAddressAndVisibleText() throws Exception {
        navigate("/one");
        ClipData original = clipboard();
        try {
            touchLink(true);
            click(null, "Copy link");
            assertEquals(url("/child"), clipboard().getItemAt(0).getText().toString());
            assertEquals(1, (int) read(a -> a.browserTabs.tabs().size()));
            touchLink(true);
            click(null, "Copy link text");
            assertEquals("Open child", clipboard().getItemAt(0).getText().toString());
            assertEquals(url("/one"), read(a -> a.browserTabs.active().url));
        } finally {
            restoreClipboard(original);
        }
    }

    @Test
    public void linkedImageKeepsImageAndLinkAddressesSeparate() throws Exception {
        navigate("/context-linked-image");
        ClipData original = clipboard();
        try {
            touchLink(true);
            click(null, "Copy link");
            assertEquals(url("/child"), clipboard().getItemAt(0).getText().toString());
            touchLink(true);
            click(null, "Copy image address");
            assertEquals(url("/favicon.png"), clipboard().getItemAt(0).getText().toString());
            touchLink(true);
            click(null, "Open image in new tab");
            await(
                    () ->
                            read(
                                    a ->
                                            a.browserTabs.tabs().size() == 2
                                                    && a.browserTabs
                                                            .active()
                                                            .url
                                                            .equals(url("/favicon.png"))));
        } finally {
            restoreClipboard(original);
        }
    }

    @Test
    public void imageMenuCopiesRealBytesAndSavesThroughDownloadsWithoutRefetching()
            throws Exception {
        navigate("/context-image");
        ClipData original = clipboard();
        var downloads = DownloadController.get(context);
        Set<String> before = new HashSet<>();
        for (var item : downloads.items()) before.add(item.id());
        android.net.Uri copied = null;
        try {
            session.flush().get(10, TimeUnit.SECONDS);
            int requests = count("/favicon.png");
            touchLink(true);
            click(null, "Copy image");
            await(
                    () -> {
                        var clip = clipboard();
                        return clip != null
                                && clip.getItemAt(0).getUri() != null
                                && clip.getItemAt(0)
                                        .getUri()
                                        .getAuthority()
                                        .equals(BuildConfig.APPLICATION_ID + ".clipboard");
                    });
            copied = clipboard().getItemAt(0).getUri();
            assertEquals("image/png", context.getContentResolver().getType(copied));
            byte[] image;
            try (var input = context.getContentResolver().openInputStream(copied)) {
                image = HttpCodec.readAtMost(input, MAX_BODY + 1);
            }
            assertTrue(image.length > 30);
            assertNotNull(android.graphics.BitmapFactory.decodeByteArray(image, 0, image.length));
            assertEquals(requests, count("/favicon.png"));
            touchLink(true);
            click(null, "Save image");
            await(
                    () ->
                            downloads.items().stream()
                                    .anyMatch(
                                            item ->
                                                    !before.contains(item.id())
                                                            && item.state().equals("Completed")));
            var saved =
                    downloads.items().stream()
                            .filter(item -> !before.contains(item.id()))
                            .findFirst()
                            .orElseThrow();
            assertEquals(url("/favicon.png"), saved.url());
            assertArrayEquals(
                    image, java.nio.file.Files.readAllBytes(downloads.file(saved.id()).toPath()));
            assertEquals(requests, count("/favicon.png"));
        } finally {
            restoreClipboard(original);
            if (copied != null) context.getContentResolver().delete(copied, null, null);
            for (var item : downloads.items())
                if (!before.contains(item.id()) && item.project().equals(fixture))
                    downloads.delete(item.id());
        }
    }

    @Test
    public void imageCopyFetchesAndRecordsTheResourceWhenItsCaptureWasCleared() throws Exception {
        navigate("/context-image");
        ClipData original = clipboard();
        android.net.Uri copied = null;
        try {
            session.flush().get(10, TimeUnit.SECONDS);
            session.clearHistory();
            session.flush().get(10, TimeUnit.SECONDS);
            int requests = count("/favicon.png");
            touchLink(true);
            click(null, "Copy image");
            await(
                    () -> {
                        var clip = clipboard();
                        return clip != null
                                && clip.getItemAt(0).getUri() != null
                                && clip.getItemAt(0)
                                        .getUri()
                                        .getAuthority()
                                        .equals(BuildConfig.APPLICATION_ID + ".clipboard");
                    });
            copied = clipboard().getItemAt(0).getUri();
            assertEquals("image/png", context.getContentResolver().getType(copied));
            assertEquals(requests + 1, count("/favicon.png"));
            await(
                    () ->
                            session.history().stream()
                                    .anyMatch(
                                            item ->
                                                    item.request()
                                                                    .uri()
                                                                    .toString()
                                                                    .equals(url("/favicon.png"))
                                                            && item.source().equals("Browser")
                                                            && item.response() != null));
        } finally {
            restoreClipboard(original);
            if (copied != null) context.getContentResolver().delete(copied, null, null);
        }
    }

    private android.graphics.Rect bounds(int id) {
        return read(
                a -> {
                    View view = a.findViewById(id);
                    int[] xy = new int[2];
                    view.getLocationOnScreen(xy);
                    return new android.graphics.Rect(
                            xy[0], xy[1], xy[0] + view.getWidth(), xy[1] + view.getHeight());
                });
    }

    private void swipe(float x1, float y1, float x2, float y2) throws Exception {
        long down = SystemClock.uptimeMillis();
        var automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        for (int i = 0; i <= 18; i++) {
            int action =
                    i == 0
                            ? MotionEvent.ACTION_DOWN
                            : i == 18 ? MotionEvent.ACTION_UP : MotionEvent.ACTION_MOVE;
            MotionEvent event =
                    MotionEvent.obtain(
                            down,
                            SystemClock.uptimeMillis(),
                            action,
                            x1 + (x2 - x1) * i / 18f,
                            y1 + (y2 - y1) * i / 18f,
                            0);
            event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            assertTrue(automation.injectInputEvent(event, true));
            event.recycle();
            Thread.sleep(16);
        }
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    @Test
    public void addressSwipesSwitchTabsWithoutEnteringSearchOrReloadingThem() throws Exception {
        navigate("/one");
        String first = read(a -> a.browserTabs.active().id);
        js("document.getElementById('draft').value='kept'");
        newTab();
        navigate("/two");
        String second = read(a -> a.browserTabs.active().id);
        Thread.sleep(400);
        var bar = bounds(R.id.browser_address_gestures);
        swipe(
                bar.left + bar.width() * .15f,
                bar.exactCenterY(),
                bar.left + bar.width() * .85f,
                bar.exactCenterY());
        await(() -> read(a -> a.browserTabs.active().id.equals(first)));
        assertEquals("\"kept\"", js("document.getElementById('draft').value"));
        assertFalse(read(a -> a.findViewById(R.id.address).hasFocus()));
        assertTrue(
                read(
                        a ->
                                a.findViewById(R.id.navigation).isShown()
                                        || a.findViewById(R.id.navigation_rail).isShown()));
        swipe(
                bar.left + bar.width() * .85f,
                bar.exactCenterY(),
                bar.left + bar.width() * .15f,
                bar.exactCenterY());
        await(() -> read(a -> a.browserTabs.active().id.equals(second)));
        swipe(
                bar.left + bar.width() * .85f,
                bar.exactCenterY(),
                bar.left + bar.width() * .15f,
                bar.exactCenterY());
        assertEquals(second, read(a -> a.browserTabs.active().id));
        await(() -> read(a -> a.findViewById(R.id.browser_swipe_page).getTranslationX() == 0));
        assertEquals(1, count("/one"));
        assertEquals(1, count("/two"));
        swipe(bar.exactCenterX(), bar.exactCenterY(), bar.exactCenterX(), bar.exactCenterY());
        await(() -> read(a -> a.findViewById(R.id.address).hasFocus()));
        bar = bounds(R.id.browser_address_gestures);
        swipe(
                bar.left + bar.width() * .15f,
                bar.exactCenterY(),
                bar.left + bar.width() * .85f,
                bar.exactCenterY());
        assertEquals(second, read(a -> a.browserTabs.active().id));
    }

    @Test
    public void swipePreviewCanUndoWithItsPositionAndNavigationState() throws Exception {
        navigate("/one");
        String first = read(a -> a.browserTabs.active().id);
        newTab();
        navigate("/two");
        String second = read(a -> a.browserTabs.active().id);
        scenario.onActivity(a -> a.findViewById(R.id.browser_tabs).performClick());
        var grid = overviewBounds();
        var box = stableBounds(null, "Switch to tab: One");
        // ItemTouchHelper measures the distance against the RecyclerView, not the card.
        swipe(
                box.exactCenterX(),
                box.exactCenterY(),
                grid.right - grid.width() * .05f,
                box.exactCenterY());
        await(() -> read(a -> a.browserTabs.tabs().size() == 1));
        assertNull(read(a -> a.browserTabs.find(first)));
        click(null, "Undo");
        await(() -> read(a -> a.browserTabs.tabs().size() == 2));
        assertEquals(first, read(a -> a.browserTabs.tabs().get(0).id));
        assertEquals(second, read(a -> a.browserTabs.active().id));
    }

    @Test
    public void undoLastClosedTabReplacesOnlyTheUntouchedPlaceholder() throws Exception {
        navigate("/one");
        String first = read(a -> a.browserTabs.active().id);
        navigate("/two");
        AtomicReference<BrowserTabs.ClosedTab> closed = new AtomicReference<>();
        scenario.onActivity(a -> closed.set(a.browserTabs.closeForUndo(first)));
        assertEquals(1, (int) read(a -> a.browserTabs.tabs().size()));
        assertFalse(read(a -> a.browserTabs.active().hasPage));
        scenario.onActivity(a -> assertTrue(a.browserTabs.undoClose(closed.get())));
        await(() -> read(a -> !a.browserTabs.active().loading));
        assertEquals(1, (int) read(a -> a.browserTabs.tabs().size()));
        assertEquals(first, read(a -> a.browserTabs.active().id));
        assertTrue(read(a -> a.browserTabs.active().view.canGoBack()));
    }

    @Test
    public void pullReloadsOnlyAtTopAndIgnoresHorizontalOrAlreadyScrolledGestures()
            throws Exception {
        navigate("/one");
        js("document.body.style.height='4000px';window.scrollTo(0,700)");
        await(() -> read(a -> a.browserTabs.active().view.getScrollY() > 0));
        Thread.sleep(300);
        var box = bounds(R.id.browser_refresh);
        float x = box.exactCenterX(), y = box.top + box.height() * .2f;
        swipe(x, y, x, y + box.height() * .45f);
        Thread.sleep(400);
        assertEquals(1, count("/one"));
        js("window.scrollTo(0,0)");
        await(() -> read(a -> a.browserTabs.active().view.getScrollY() == 0));
        Thread.sleep(200);
        swipe(box.left + box.width() * .2f, y, box.left + box.width() * .8f, y + 10);
        Thread.sleep(250);
        assertEquals(1, count("/one"));
        swipe(x, y, x, y + box.height() * .5f);
        await(() -> count("/one") == 2);
        await(() -> read(a -> !a.browserTabs.active().loading));
        await(
                () ->
                        read(
                                a ->
                                        !((BrowserRefreshLayout)
                                                        a.findViewById(R.id.browser_refresh))
                                                .isRefreshing()));
    }

    @Test
    public void switchingTabsBeforeThePullAnimationCompletesCancelsReload() throws Exception {
        navigate("/one");
        String first = read(a -> a.browserTabs.active().id);
        newTab();
        navigate("/two");
        scenario.onActivity(
                a -> {
                    var refresh = (BrowserRefreshLayout) a.findViewById(R.id.browser_refresh);
                    float density = refresh.getResources().getDisplayMetrics().density;
                    float x = 40 * density, y = 30 * density;
                    long downTime = SystemClock.uptimeMillis();
                    MotionEvent down =
                            MotionEvent.obtain(
                                    downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0);
                    MotionEvent drag =
                            MotionEvent.obtain(
                                    downTime,
                                    downTime + 50,
                                    MotionEvent.ACTION_MOVE,
                                    x,
                                    y + 240 * density,
                                    0);
                    MotionEvent up =
                            MotionEvent.obtain(
                                    downTime,
                                    downTime + 60,
                                    MotionEvent.ACTION_UP,
                                    x,
                                    y + 240 * density,
                                    0);
                    try {
                        refresh.onInterceptTouchEvent(down);
                        assertTrue(refresh.onInterceptTouchEvent(drag));
                        refresh.onTouchEvent(drag);
                        refresh.onTouchEvent(up);
                        assertTrue(refresh.isRefreshing());

                        a.browserTabs.select(first);
                        assertFalse(refresh.isRefreshing());
                    } finally {
                        down.recycle();
                        drag.recycle();
                        up.recycle();
                    }
                });
        Thread.sleep(500);
        assertEquals(1, count("/one"));
        assertEquals(1, count("/two"));
    }

    private void addressMotion(long down, int action, float x, float y) {
        scenario.onActivity(
                a -> {
                    MotionEvent event =
                            MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0);
                    event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                    a.findViewById(R.id.browser_address_gestures).dispatchTouchEvent(event);
                    event.recycle();
                });
    }

    @Test
    public void addressPullOpensFullScreenTabsWithoutNavigatingOrFocusingSearch() throws Exception {
        navigate("/one");
        String selected = read(a -> a.browserTabs.active().id);
        float density = context.getResources().getDisplayMetrics().density,
                x = 24 * density,
                y = 24 * density;
        long down = SystemClock.uptimeMillis();
        addressMotion(down, MotionEvent.ACTION_DOWN, x, y);
        addressMotion(down, MotionEvent.ACTION_MOVE, x, y + 28 * density);
        addressMotion(down, MotionEvent.ACTION_UP, x, y + 28 * density);
        assertFalse(read(a -> a.findViewById(R.id.address).hasFocus()));
        assertNull(
                node(
                        InstrumentationRegistry.getInstrumentation()
                                .getUiAutomation()
                                .getRootInActiveWindow(),
                        BuildConfig.APPLICATION_ID + ":id/browser_tabs_overview",
                        null));
        down = SystemClock.uptimeMillis();
        addressMotion(down, MotionEvent.ACTION_DOWN, x, y);
        addressMotion(down, MotionEvent.ACTION_MOVE, x, y + 90 * density);
        addressMotion(down, MotionEvent.ACTION_CANCEL, x, y + 90 * density);
        assertNull(
                node(
                        InstrumentationRegistry.getInstrumentation()
                                .getUiAutomation()
                                .getRootInActiveWindow(),
                        BuildConfig.APPLICATION_ID + ":id/browser_tabs_overview",
                        null));
        var bar = bounds(R.id.browser_address_gestures);
        swipe(
                bar.exactCenterX(),
                bar.exactCenterY(),
                bar.exactCenterX(),
                bar.exactCenterY() + 100 * density);
        var overview = overviewBounds();
        assertTrue(overview.height() > bar.height() * 5);
        assertEquals(selected, read(a -> a.browserTabs.active().id));
        assertFalse(read(a -> a.findViewById(R.id.address).hasFocus()));
        assertEquals(1, count("/one"));
        InstrumentationRegistry.getInstrumentation()
                .getUiAutomation()
                .performGlobalAction(
                        android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK);
        Thread.sleep(300);
        assertTrue(read(a -> a.findViewById(R.id.browser_address_gestures).isShown()));
    }

    @Test
    public void addressDragTracksFingerAndCanceledOrShortGesturesSpringBack() throws Exception {
        navigate("/one");
        newTab();
        navigate("/two");
        String selected = read(a -> a.browserTabs.active().id);
        Thread.sleep(300);
        float density = context.getResources().getDisplayMetrics().density,
                x = 20 * density,
                y = 24 * density;
        long down = SystemClock.uptimeMillis();
        addressMotion(down, MotionEvent.ACTION_DOWN, x, y);
        addressMotion(down, MotionEvent.ACTION_MOVE, x + 90 * density, y);
        assertEquals(selected, read(a -> a.browserTabs.active().id));
        assertEquals(
                90 * density,
                (float) read(a -> a.findViewById(R.id.browser_swipe_page).getTranslationX()),
                1f);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(80);
        var screenshot =
                InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
        try (var out =
                new FileOutputStream(new File(context.getCacheDir(), "browser-tab-drag.png"))) {
            screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
        } finally {
            screenshot.recycle();
        }
        addressMotion(down, MotionEvent.ACTION_CANCEL, x + 90 * density, y);
        await(() -> read(a -> a.findViewById(R.id.browser_swipe_page).getTranslationX() == 0));
        assertEquals(selected, read(a -> a.browserTabs.active().id));
        down = SystemClock.uptimeMillis();
        addressMotion(down, MotionEvent.ACTION_DOWN, x, y);
        addressMotion(down, MotionEvent.ACTION_MOVE, x + 28 * density, y);
        addressMotion(down, MotionEvent.ACTION_UP, x + 28 * density, y);
        await(() -> read(a -> a.findViewById(R.id.browser_swipe_page).getTranslationX() == 0));
        assertEquals(selected, read(a -> a.browserTabs.active().id));
        assertFalse(read(a -> a.findViewById(R.id.address).hasFocus()));
    }

    @Test
    public void externalTabSelectionCancelsAnInProgressAddressTransition() throws Exception {
        navigate("/one");
        String first = read(a -> a.browserTabs.active().id);
        newTab();
        navigate("/two");
        String second = read(a -> a.browserTabs.active().id);
        newTab();
        navigate("/child");
        Thread.sleep(300);
        float density = context.getResources().getDisplayMetrics().density,
                x = 20 * density,
                y = 24 * density;
        long down = SystemClock.uptimeMillis();
        addressMotion(down, MotionEvent.ACTION_DOWN, x, y);
        addressMotion(down, MotionEvent.ACTION_MOVE, x + 100 * density, y);
        addressMotion(down, MotionEvent.ACTION_UP, x + 100 * density, y);
        scenario.onActivity(a -> a.browserTabs.select(first));
        Thread.sleep(800);
        assertEquals(first, read(a -> a.browserTabs.active().id));
        assertEquals(
                0, (float) read(a -> a.findViewById(R.id.browser_swipe_page).getTranslationX()), 0);
        assertNotEquals(second, read(a -> a.browserTabs.active().id));
        down = SystemClock.uptimeMillis();
        addressMotion(down, MotionEvent.ACTION_DOWN, x + 100 * density, y);
        addressMotion(down, MotionEvent.ACTION_MOVE, x, y);
        addressMotion(down, MotionEvent.ACTION_UP, x, y);
        scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED);
        Thread.sleep(700);
        scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED);
        assertEquals(first, read(a -> a.browserTabs.active().id));
        assertEquals(
                0, (float) read(a -> a.findViewById(R.id.browser_swipe_page).getTranslationX()), 0);
    }

    private void rotate(int orientation) throws Exception {
        scenario.onActivity(
                a ->
                        a.setRequestedOrientation(
                                orientation
                                                == android.content.res.Configuration
                                                        .ORIENTATION_LANDSCAPE
                                        ? android.content.pm.ActivityInfo
                                                .SCREEN_ORIENTATION_LANDSCAPE
                                        : android.content.pm.ActivityInfo
                                                .SCREEN_ORIENTATION_PORTRAIT));
        await(() -> read(a -> a.getResources().getConfiguration().orientation == orientation));
        Thread.sleep(350);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    @Test
    public void orientationChangesKeepTheLiveWebViewAndUnsavedPageState() throws Exception {
        navigate("/one");
        js(
                "document.getElementById('draft').value='kept across rotation';window.rotationToken='same document'");
        MainActivity original = read(a -> a);
        WebView page = read(a -> a.browserTabs.active().view);
        ProxyEngine engine = session.engine;
        String selected = read(a -> a.browserTabs.active().id);
        int requested = read(a -> a.getRequestedOrientation());
        int first = read(a -> a.getResources().getConfiguration().orientation),
                other =
                        first == android.content.res.Configuration.ORIENTATION_LANDSCAPE
                                ? android.content.res.Configuration.ORIENTATION_PORTRAIT
                                : android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        try {
            for (int orientation : new int[] {other, first}) {
                rotate(orientation);
                assertSame(
                        "Rotation recreated the Activity and interrupted browser connections",
                        original,
                        read(a -> a));
                assertSame(page, read(a -> a.browserTabs.active().view));
                assertSame(engine, session.engine);
                assertEquals(selected, read(a -> a.browserTabs.active().id));
                assertEquals(
                        "\"kept across rotation\"", js("document.getElementById('draft').value"));
                assertEquals("\"same document\"", js("window.rotationToken"));
                assertEquals(1, count("/one"));
            }
        } finally {
            scenario.onActivity(a -> a.setRequestedOrientation(requested));
        }
    }

    @Test
    public void scaledUiFontsDoNotFreezeTheDisplayConfigurationDuringRotation() throws Exception {
        AppSettings settings = new AppSettings(context);
        int ui = settings.uiFontPercent(), editor = settings.editorFontSize();
        scenario.close();
        scenario = null;
        try {
            settings.setFontSizes(115, editor);
            scenario = ActivityScenario.launch(MainActivity.class);
            Thread.sleep(300);
            orientationChangesKeepTheLiveWebViewAndUnsavedPageState();
        } finally {
            if (scenario != null) scenario.close();
            scenario = null;
            settings.setFontSizes(ui, editor);
        }
    }

    @Test
    public void tabOverviewResizesInPlaceAfterRotation() throws Exception {
        navigate("/one");
        newTab();
        navigate("/two");
        MainActivity original = read(a -> a);
        String selected = read(a -> a.browserTabs.active().id);
        int requested = read(a -> a.getRequestedOrientation());
        int rotation = read(a -> a.getWindowManager().getDefaultDisplay().getRotation());
        var automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        try {
            scenario.onActivity(
                    a ->
                            a.setRequestedOrientation(
                                    android.content.pm.ActivityInfo
                                            .SCREEN_ORIENTATION_UNSPECIFIED));
            scenario.onActivity(a -> a.findViewById(R.id.browser_tabs).performClick());
            var before = overviewBounds();
            int next = (rotation + 1) % 4;
            assertTrue(automation.setRotation(next));
            await(() -> read(a -> a.getWindowManager().getDefaultDisplay().getRotation() == next));
            Thread.sleep(700);
            var after = overviewBounds();
            assertSame(original, read(a -> a));
            assertNotEquals("Overview kept its old height", before.height(), after.height());
            assertEquals(selected, read(a -> a.browserTabs.active().id));
            scenario.onActivity(
                    a -> {
                        try {
                            var dialog = a.tabOverviewDialog();
                            var list =
                                    (androidx.recyclerview.widget.RecyclerView)
                                            dialog.findViewById(R.id.browser_tabs_list);
                            float density = a.getResources().getDisplayMetrics().density,
                                    width =
                                            (list.getWidth()
                                                            - list.getPaddingLeft()
                                                            - list.getPaddingRight())
                                                    / density;
                            assertEquals(
                                    width >= 840 ? 4 : width >= 600 ? 3 : 2,
                                    ((androidx.recyclerview.widget.GridLayoutManager)
                                                    list.getLayoutManager())
                                            .getSpanCount());
                            android.view.View card = list.getChildAt(0);
                            assertNotNull(card);
                            assertEquals(
                                    card.getWidth() * 1.15f + 48 * density,
                                    card.getHeight(),
                                    5 * density);
                        } catch (Exception e) {
                            throw new RuntimeException(e);
                        }
                    });
            var image =
                    InstrumentationRegistry.getInstrumentation().getUiAutomation().takeScreenshot();
            try (var out =
                    new FileOutputStream(
                            new File(context.getCacheDir(), "tabs-after-rotation.png"))) {
                image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
            } finally {
                image.recycle();
            }
        } finally {
            automation.setRotation(android.app.UiAutomation.ROTATION_UNFREEZE);
            scenario.onActivity(a -> a.setRequestedOrientation(requested));
        }
    }

    @Test
    public void physicalDisplayRotationKeepsThePageAndUsesTheFullTabletWindow() throws Exception {
        org.junit.Assume.assumeTrue(
                "Tablet viewport check; phones reserve display-cutout space",
                context.getResources().getConfiguration().smallestScreenWidthDp >= 600);
        navigate("/one");
        js("document.getElementById('draft').value='physical rotation'");
        MainActivity original = read(a -> a);
        WebView page = read(a -> a.browserTabs.active().view);
        var automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        scenario.onActivity(
                a ->
                        a.setRequestedOrientation(
                                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED));
        try {
            for (int rotation :
                    new int[] {
                        android.app.UiAutomation.ROTATION_FREEZE_0,
                        android.app.UiAutomation.ROTATION_FREEZE_90
                    }) {
                assertTrue(automation.setRotation(rotation));
                await(
                        () ->
                                read(
                                        a ->
                                                a.getWindowManager()
                                                                .getDefaultDisplay()
                                                                .getRotation()
                                                        == rotation));
                Thread.sleep(700);
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                assertSame(original, read(a -> a));
                assertSame(page, read(a -> a.browserTabs.active().view));
                assertEquals("\"physical rotation\"", js("document.getElementById('draft').value"));
                var image = automation.takeScreenshot();
                try {
                    var bounds =
                            read(
                                    a -> {
                                        var rect = new android.graphics.Rect();
                                        a.findViewById(android.R.id.content)
                                                .getGlobalVisibleRect(rect);
                                        return rect;
                                    });
                    assertTrue(
                            "Window width: " + bounds + " display " + image.getWidth(),
                            bounds.width() >= image.getWidth() * .95f);
                    assertTrue(
                            "Window height: " + bounds + " display " + image.getHeight(),
                            bounds.height() >= image.getHeight() * .9f);
                    try (var out =
                            new FileOutputStream(
                                    new File(
                                            context.getCacheDir(),
                                            "physical-rotation-" + rotation + ".png"))) {
                        image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
                    }
                } finally {
                    image.recycle();
                }
                assertEquals(1, count("/one"));
            }
        } finally {
            automation.setRotation(android.app.UiAutomation.ROTATION_UNFREEZE);
        }
    }
}

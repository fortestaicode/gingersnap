package io.frankheat.gingersnap;

import android.app.NotificationManager;
import android.content.*;
import android.widget.EditText;
import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.tabs.TabLayout;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.HttpResponseStatus;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class ProxyModeSettingsTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();
    private Session session;
    private ActivityScenario<MainActivity> scenario;
    private ServerSocket origin;
    private ExecutorService io;
    private int originalPort;
    private final Set<String> received = ConcurrentHashMap.newKeySet();

    private Context context() {
        return InstrumentationRegistry.getInstrumentation().getTargetContext();
    }

    @Before
    public void setup() throws Exception {
        session = Session.get(context());
        originalPort = session.proxyPort();
        session.changeProxyEnabled(true).get(10, TimeUnit.SECONDS);
        origin = new ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"));
        io = Executors.newCachedThreadPool();
        io.submit(
                () -> {
                    while (!origin.isClosed())
                        try {
                            Socket client = origin.accept();
                            io.submit(
                                    () -> {
                                        try (client) {
                                            client.setSoTimeout(8000);
                                            Head head = readHead(client.getInputStream());
                                            String path = head.line().split(" ")[1];
                                            received.add(path);
                                            String body =
                                                    "<!doctype html><meta name='viewport' content='width=device-width,initial-scale=1'><title>"
                                                            + path
                                                            + "</title><input id='draft' value='original'><a href='/next'>Next</a>";
                                            writeResponse(
                                                    client.getOutputStream(),
                                                    new Response(
                                                            200,
                                                            "OK",
                                                            List.of(
                                                                    new Header(
                                                                            "Content-Type",
                                                                            "text/html; charset=utf-8"),
                                                                    new Header(
                                                                            "Cache-Control",
                                                                            "no-store")),
                                                            body.getBytes(StandardCharsets.UTF_8)),
                                                    false);
                                        } catch (Exception ignored) {
                                        }
                                    });
                        } catch (IOException closed) {
                            break;
                        }
                });
        scenario = ActivityScenario.launch(MainActivity.class);
        await(() -> session.engine.running() && routeReady(true));
    }

    @After
    public void cleanup() throws Exception {
        if (scenario != null) scenario.close();
        context().stopService(new Intent(context(), ProxyService.class));
        session.changeProxyEnabled(false).get(10, TimeUnit.SECONDS);
        session.changeProxyPort(originalPort).get(10, TimeUnit.SECONDS);
        if (origin != null) origin.close();
        if (io != null) io.shutdownNow();
    }

    private <T> T read(Function<MainActivity, T> value) {
        AtomicReference<T> result = new AtomicReference<>();
        scenario.onActivity(a -> result.set(value.apply(a)));
        return result.get();
    }

    private void await(BooleanSupplier condition) throws Exception {
        long end = System.currentTimeMillis() + 15000;
        while (System.currentTimeMillis() < end) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(40);
        }
        fail("Proxy mode did not settle: " + session.error);
    }

    private boolean routeReady(boolean enabled) {
        return read(
                a -> {
                    var route = a.browserRouteStatus();
                    return route.ready() && route.enabled() == enabled;
                });
    }

    private String url(String path) {
        return "http://127.0.0.1:" + origin.getLocalPort() + path;
    }

    private void navigate(String path) throws Exception {
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_browser);
                    EditText address = a.findViewById(R.id.address);
                    address.setText(url(path));
                    address.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_GO);
                });
        await(
                () ->
                        received.contains(path)
                                && read(
                                        a ->
                                                !a.browserTabs.active().loading
                                                        && a.browserTabs
                                                                .active()
                                                                .title
                                                                .equals(path)));
    }

    private void toggle(boolean enabled) throws Exception {
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_settings);
                    SettingsTestNavigation.ensure(a, R.id.settings_proxy_enabled);
                    MaterialSwitch toggle = a.findViewById(R.id.settings_proxy_enabled);
                    assertTrue(toggle.isEnabled());
                    assertNotEquals(enabled, toggle.isChecked());
                    toggle.performClick();
                });
        await(
                () ->
                        session.proxyEnabled() == enabled
                                && !session.changingProxy()
                                && session.engine.running() == enabled
                                && routeReady(enabled));
        await(
                () ->
                        read(
                                a ->
                                        ((MaterialSwitch)
                                                        a.findViewById(R.id.settings_proxy_enabled))
                                                .isEnabled()));
    }

    private String js(String code) throws Exception {
        AtomicReference<String> result = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        scenario.onActivity(
                a ->
                        a.browserTabs
                                .active()
                                .view
                                .evaluateJavascript(
                                        code,
                                        value -> {
                                            result.set(value);
                                            done.countDown();
                                        }));
        assertTrue(done.await(5, TimeUnit.SECONDS));
        return result.get();
    }

    private boolean captured(String path) {
        return session.history().stream()
                .anyMatch(
                        x ->
                                x.request().uri().toString().equals(url(path))
                                        && x.response() != null);
    }

    @Test
    public void settingsSwitchKeepsThePageAndBrowsesDirectlyThenRestoresCapture() throws Exception {
        navigate("/captured");
        await(() -> captured("/captured"));
        js("document.getElementById('draft').value='keep this draft'");
        var web = read(a -> a.browserTabs.active().view);
        String tab = read(a -> a.browserTabs.active().id);
        int port = session.engine.port();
        toggle(false);
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_tools);
                    TabLayout tools = a.findViewById(R.id.tool_tabs);
                    for (int i = 0; i < tools.getTabCount(); i++)
                        if (tools.getTabAt(i).getTag() == ToolLayout.Tool.INTERCEPT)
                            tools.getTabAt(i).select();
                    a.findViewById(R.id.intercept_switch).performClick();
                });
        await(
                () ->
                        read(
                                a -> {
                                    android.widget.TextView notice =
                                            a.findViewById(
                                                    com.google.android.material.R.id.snackbar_text);
                                    return notice != null
                                            && a.getString(R.string.intercept_proxy_off)
                                                    .contentEquals(notice.getText());
                                }));
        scenario.onActivity(
                a ->
                        assertFalse(
                                ((MaterialSwitch) a.findViewById(R.id.intercept_switch))
                                        .isChecked()));
        assertFalse(session.engine.intercepting());
        assertFalse(session.engine.running());
        assertFalse(new AppSettings(context()).proxyEnabled());
        assertSame(web, read(a -> a.browserTabs.active().view));
        assertEquals(tab, read(a -> a.browserTabs.active().id));
        assertEquals("\"keep this draft\"", js("document.getElementById('draft').value"));
        try (Socket unexpected = new Socket()) {
            unexpected.connect(new InetSocketAddress("127.0.0.1", port), 500);
            fail("Disabled proxy still accepts connections");
        } catch (ConnectException expected) {
        }
        navigate("/direct");
        js("fetch('/direct-fetch').then(r=>r.text()).then(()=>window.fetchComplete=true)");
        await(() -> received.contains("/direct-fetch"));
        await(
                () -> {
                    try {
                        return js("window.fetchComplete===true").equals("true");
                    } catch (Exception e) {
                        return false;
                    }
                });
        session.flush().get(10, TimeUnit.SECONDS);
        assertFalse(captured("/direct"));
        assertFalse(captured("/direct-fetch"));
        toggle(true);
        navigate("/captured-again");
        await(() -> captured("/captured-again"));
        assertTrue(new AppSettings(context()).proxyEnabled());
    }

    @Test
    public void disabledStartupChoiceSurvivesRecreationProjectReopenAndServiceStart()
            throws Exception {
        toggle(false);
        scenario.recreate();
        await(() -> routeReady(false));
        assertFalse(session.engine.running());
        navigate("/after-recreate");
        new AppSettings(context()).setProxyAutoStart(false);
        String owner = session.projectId();
        scenario.close();
        scenario = null;
        session.closeProject().get(10, TimeUnit.SECONDS);
        session.openProject(owner).get(10, TimeUnit.SECONDS);
        scenario = ActivityScenario.launch(MainActivity.class);
        await(() -> routeReady(false));
        context().startService(new Intent(context(), ProxyService.class));
        Thread.sleep(300);
        assertFalse(session.engine.running());
        assertFalse(session.proxyEnabled());
        navigate("/after-reopen");
        session.flush().get(10, TimeUnit.SECONDS);
        assertFalse(captured("/after-reopen"));
        int port;
        try (ServerSocket free = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = free.getLocalPort();
        }
        session.changeProxyPort(port).get(10, TimeUnit.SECONDS);
        await(() -> routeReady(false));
        assertFalse(session.engine.running());
        toggle(true);
        assertEquals(port, session.engine.port());
        navigate("/new-port");
        await(() -> captured("/new-port"));
    }

    private android.app.PendingIntent stopNotificationAction() throws Exception {
        return stopNotificationAction(null);
    }

    private android.app.PendingIntent stopNotificationAction(android.app.PendingIntent exclude)
            throws Exception {
        var manager = context().getSystemService(NotificationManager.class);
        var action = new AtomicReference<android.app.PendingIntent>();
        await(
                () -> {
                    for (var active : manager.getActiveNotifications()) {
                        var actions = active.getNotification().actions;
                        if (active.getId() == 1
                                && actions != null
                                && actions.length == 1
                                && !actions[0].actionIntent.equals(exclude)) {
                            action.set(actions[0].actionIntent);
                            return true;
                        }
                    }
                    return false;
                });
        return action.get();
    }

    @Test
    public void stoppingFromTheNotificationInBackgroundRestartsProxyOnReturn() throws Exception {
        navigate("/before-stop");
        await(() -> captured("/before-stop"));
        var stop = stopNotificationAction();

        scenario.moveToState(Lifecycle.State.CREATED);
        stop.send();
        await(() -> !session.proxyEnabled() && !session.engine.running());
        assertTrue(new AppSettings(context()).proxyAutoStart());

        scenario.moveToState(Lifecycle.State.RESUMED);
        await(() -> session.engine.running() && routeReady(true));
        navigate("/after-notification-restart");
        await(() -> captured("/after-notification-restart"));
    }

    @Test
    public void stoppingFromTheNotificationStaysOffWhenAutoStartIsDisabled() throws Exception {
        new AppSettings(context()).setProxyAutoStart(false);
        var stop = stopNotificationAction();

        scenario.moveToState(Lifecycle.State.CREATED);
        stop.send();
        await(() -> !session.proxyEnabled() && !session.engine.running());
        scenario.moveToState(Lifecycle.State.RESUMED);
        await(() -> routeReady(false));
        assertFalse(session.engine.running());
        navigate("/notification-direct");
        session.flush().get(10, TimeUnit.SECONDS);
        assertFalse(captured("/notification-direct"));
    }

    @Test
    public void returningWhileTheNotificationStopIsQueuedKeepsTheProxyRunning() throws Exception {
        var stop = stopNotificationAction();
        scenario.moveToState(Lifecycle.State.CREATED);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        session.proxyControlExecutor()
                .execute(
                        () -> {
                            entered.countDown();
                            try {
                                release.await(10, TimeUnit.SECONDS);
                            } catch (InterruptedException error) {
                                Thread.currentThread().interrupt();
                            }
                        });
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            stop.send();
            await(() -> !session.proxyEnabled() && session.changingProxy());
            scenario.moveToState(Lifecycle.State.RESUMED);
            await(() -> session.proxyEnabled() && routeReady(true));
        } finally {
            release.countDown();
        }
        CompletableFuture.runAsync(() -> {}, session.proxyControlExecutor())
                .get(5, TimeUnit.SECONDS);
        assertTrue(session.engine.running());
        navigate("/after-queued-stop");
        await(() -> captured("/after-queued-stop"));
    }

    @Test
    public void anOldNotificationStopCannotTurnOffTheRestartedProxy() throws Exception {
        var oldStop = stopNotificationAction();
        scenario.moveToState(Lifecycle.State.CREATED);
        oldStop.send();
        await(() -> !session.proxyEnabled() && !session.engine.running());
        scenario.moveToState(Lifecycle.State.RESUMED);
        await(() -> session.engine.running() && routeReady(true));
        var currentStop = stopNotificationAction(oldStop);

        oldStop.send();
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        CompletableFuture.runAsync(() -> {}, session.proxyControlExecutor())
                .get(5, TimeUnit.SECONDS);
        assertTrue(session.proxyEnabled());
        navigate("/after-obsolete-stop");
        await(() -> captured("/after-obsolete-stop"));

        currentStop.send();
        await(() -> !session.proxyEnabled() && !session.engine.running() && routeReady(false));
    }

    @Test
    public void anOccupiedPortOnReturnLeavesTheBrowserUsableDirectly() throws Exception {
        var stop = stopNotificationAction();
        scenario.moveToState(Lifecycle.State.CREATED);
        stop.send();
        await(() -> !session.proxyEnabled() && !session.engine.running());
        try (ServerSocket occupied = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            session.changeProxyPort(occupied.getLocalPort()).get(10, TimeUnit.SECONDS);
            scenario.moveToState(Lifecycle.State.RESUMED);
            await(() -> !session.proxyEnabled() && routeReady(false));
            assertFalse(session.engine.running());
            assertTrue(new AppSettings(context()).proxyAutoStart());
            navigate("/after-autostart-failed");
            assertFalse(captured("/after-autostart-failed"));
        }
        toggle(true);
        navigate("/after-port-released");
        await(() -> captured("/after-port-released"));
    }

    @Test
    public void explicitlyDisablingTheProxyInSettingsKeepsItOffOnReturn() throws Exception {
        toggle(false);
        scenario.moveToState(Lifecycle.State.CREATED);
        scenario.moveToState(Lifecycle.State.RESUMED);
        await(() -> routeReady(false));
        assertFalse(session.engine.running());
    }

    @Test
    public void disablingWhileInterceptedReleasesPendingAndAllowsDirectNavigation()
            throws Exception {
        session.engine.setIntercept(true);
        String address = url("/paused");
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_browser);
                    EditText bar = a.findViewById(R.id.address);
                    bar.setText(address);
                    bar.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_GO);
                });
        await(() -> !session.engine.pending().isEmpty());
        assertFalse(received.contains("/paused"));
        toggle(false);
        await(() -> session.engine.pending().isEmpty());
        navigate("/after-intercept");
        assertFalse(received.contains("/paused"));
        session.flush().get(10, TimeUnit.SECONDS);
        assertFalse(captured("/after-intercept"));
    }

    @Test
    public void httpsHttp2FetchesSwitchFromDirectBackToCapturedWithoutReloadingThePage()
            throws Exception {
        try (var secure =
                new Http2Fixture(
                        session.ca.context("127.0.0.1"),
                        (ctx, request) -> {
                            byte[] body =
                                    "<!doctype html><title>Secure fixture</title><p>HTTPS mode switch</p>"
                                            .getBytes(StandardCharsets.UTF_8);
                            var response =
                                    new DefaultFullHttpResponse(
                                            HttpVersion.HTTP_1_1,
                                            HttpResponseStatus.OK,
                                            Unpooled.wrappedBuffer(body));
                            response.headers()
                                    .set("content-type", "text/html")
                                    .set("cache-control", "no-store");
                            ctx.writeAndFlush(response);
                        })) {
            String base = "https://127.0.0.1:" + secure.port();
            scenario.onActivity(
                    a -> {
                        ((BottomNavigationView) a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_browser);
                        EditText address = a.findViewById(R.id.address);
                        address.setText(base + "/secure-page");
                        address.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_GO);
                    });
            await(
                    () ->
                            read(
                                    a ->
                                            a.browserTabs.active().title.equals("Secure fixture")
                                                    && !a.browserTabs.active().loading));
            await(
                    () ->
                            session.history().stream()
                                    .anyMatch(
                                            x ->
                                                    x.request()
                                                                    .uri()
                                                                    .toString()
                                                                    .equals(base + "/secure-page")
                                                            && x.response() != null));
            toggle(false);
            js("fetch('/secure-direct').then(r=>r.text()).then(()=>window.secureDirect=true)");
            await(
                    () -> {
                        try {
                            return js("window.secureDirect===true").equals("true");
                        } catch (Exception e) {
                            return false;
                        }
                    });
            session.flush().get(10, TimeUnit.SECONDS);
            assertTrue(secure.requests.stream().anyMatch(x -> x.uri().equals("/secure-direct")));
            assertFalse(
                    session.history().stream()
                            .anyMatch(x -> x.request().uri().getPath().equals("/secure-direct")));
            toggle(true);
            js(
                    "fetch('/secure-captured-again').then(r=>r.text()).then(()=>window.secureCaptured=true)");
            await(
                    () ->
                            session.history().stream()
                                    .anyMatch(
                                            x ->
                                                    x.request()
                                                                    .uri()
                                                                    .getPath()
                                                                    .equals(
                                                                            "/secure-captured-again")
                                                            && x.response() != null
                                                            && x.response().protocol()
                                                                    == Protocol.HTTP_2));
        }
    }

    @Test
    public void stopIsNotQueuedBehindBusyToolNetworkWorkers() throws Exception {
        CountDownLatch entered = new CountDownLatch(2), release = new CountDownLatch(1);
        try {
            for (int n = 0; n < 2; n++)
                session.io.execute(
                        () -> {
                            entered.countDown();
                            try {
                                release.await();
                            } catch (InterruptedException error) {
                                Thread.currentThread().interrupt();
                            }
                        });
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            session.changeProxyEnabled(false).get(3, TimeUnit.SECONDS);
            assertFalse(session.engine.running());
            await(() -> routeReady(false));
        } finally {
            release.countDown();
        }
    }

    @Test
    public void rapidModeChangesApplyOnlyTheLatestChoice() throws Exception {
        List<CompletableFuture<Void>> changes = new ArrayList<>();
        for (int n = 0; n < 20; n++) changes.add(session.changeProxyEnabled(n % 2 == 0));
        CompletableFuture.allOf(changes.toArray(new CompletableFuture<?>[0]))
                .get(15, TimeUnit.SECONDS);
        await(() -> !session.changingProxy() && !session.engine.running() && routeReady(false));
        assertFalse(session.proxyEnabled());
        toggle(true);
        navigate("/after-rapid-changes");
        await(() -> captured("/after-rapid-changes"));
    }

    @Test
    public void failedEnableKeepsDirectBrowsingAndDoesNotSaveAnEnabledState() throws Exception {
        toggle(false);
        try (ServerSocket occupied = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            session.changeProxyPort(occupied.getLocalPort()).get(10, TimeUnit.SECONDS);
            scenario.onActivity(
                    a -> {
                        ((BottomNavigationView) a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_settings);
                        SettingsTestNavigation.click(a, R.id.settings_proxy_enabled);
                    });
            await(() -> !session.changingProxy() && !session.proxyEnabled() && routeReady(false));
            assertFalse(session.engine.running());
            navigate("/enable-failed");
            assertFalse(captured("/enable-failed"));
        }
    }
}

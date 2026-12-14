package io.frankheat.gingersnap;

import android.content.Context;
import android.content.DialogInterface;
import android.widget.EditText;
import androidx.appcompat.app.AlertDialog;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.tabs.TabLayout;
import com.google.android.material.textfield.TextInputLayout;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.junit.*;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;

@RunWith(AndroidJUnit4.class)
public class ProxyPortSettingsTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();
    private Session session;
    private int originalPort;
    private ActivityScenario<MainActivity> scenario;

    private Context context() {
        return InstrumentationRegistry.getInstrumentation().getTargetContext();
    }

    @Before
    public void setup() throws Exception {
        session = Session.get(context());
        originalPort = session.proxyPort();
        session.engine.start(originalPort);
        scenario = ActivityScenario.launch(MainActivity.class);
    }

    @After
    public void cleanup() throws Exception {
        try {
            session.engine.setIntercept(false);
            session.changeProxyPort(originalPort).get(10, TimeUnit.SECONDS);
        } finally {
            if (scenario != null) scenario.close();
            context().stopService(new android.content.Intent(context(), ProxyService.class));
        }
    }

    private AlertDialog dialog(MainActivity a) {
        try {
            var field = SettingsView.class.getDeclaredField("portDialog");
            field.setAccessible(true);
            return (AlertDialog) field.get(a.findViewById(R.id.settings_screen));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private void open() {
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_settings);
                    SettingsTestNavigation.click(a, R.id.settings_proxy_port);
                });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
    }

    private void submit(String value) {
        scenario.onActivity(
                a -> {
                    var dialog = dialog(a);
                    ((EditText) dialog.findViewById(R.id.proxy_port_value)).setText(value);
                    dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick();
                });
    }

    private void await(BooleanSupplier condition) throws Exception {
        long end = System.currentTimeMillis() + 10000;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < end) Thread.sleep(40);
        assertTrue("Port setting did not settle", condition.getAsBoolean());
    }

    private boolean closed() {
        boolean[] closed = {false};
        scenario.onActivity(a -> closed[0] = dialog(a) == null);
        return closed[0];
    }

    private boolean hasError() {
        boolean[] error = {false};
        scenario.onActivity(
                a -> {
                    AlertDialog d = dialog(a);
                    if (d != null) {
                        var field = (EditText) d.findViewById(R.id.proxy_port_value);
                        error[0] =
                                ((TextInputLayout) field.getParent().getParent()).getError() != null
                                        && d.getButton(-1).isEnabled();
                    }
                });
        return error[0];
    }

    private void awaitBrowserPort(int port) throws Exception {
        await(
                () -> {
                    boolean[] ready = {false};
                    scenario.onActivity(
                            a -> {
                                var route = a.browserRouteStatus();
                                ready[0] = route.port() == port && route.ready();
                            });
                    return ready[0] && session.engine.running() && session.engine.port() == port;
                });
    }

    private int freePort() throws Exception {
        try (var server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            return server.getLocalPort();
        }
    }

    private void awaitNotification(int port) throws Exception {
        await(
                () ->
                        Arrays.stream(
                                        context()
                                                .getSystemService(
                                                        android.app.NotificationManager.class)
                                                .getActiveNotifications())
                                .anyMatch(
                                        n ->
                                                n.getId() == 1
                                                        && Objects.toString(
                                                                        n.getNotification()
                                                                                .extras
                                                                                .getCharSequence(
                                                                                        android.app
                                                                                                .Notification
                                                                                                .EXTRA_TEXT),
                                                                        "")
                                                                .contains("127.0.0.1:" + port)));
    }

    private void tool(int index) {
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_tools);
                    ((TabLayout) a.findViewById(R.id.tool_tabs)).getTabAt(index).select();
                });
    }

    @Test
    public void invalidAndOccupiedPortsKeepTheCurrentConfigurationAndDraft() throws Exception {
        byte[] ca = session.ca.encoded();
        var engine = session.engine;
        String owner = session.projectId();
        tool(2);
        scenario.onActivity(
                a ->
                        ((EditText) a.findViewById(R.id.repeater_raw))
                                .setText("POST /keep HTTP/1.1\n\nkeep-port-draft"));
        open();
        scenario.onActivity(
                a -> {
                    EditText field = dialog(a).findViewById(R.id.proxy_port_value);
                    assertTrue(field.hasFocus());
                    assertEquals(Integer.toString(originalPort), field.getText().toString());
                    assertEquals(0, field.getSelectionStart());
                    assertEquals(field.length(), field.getSelectionEnd());
                });
        for (String invalid : List.of("0", "65536", "")) {
            submit(invalid);
            assertTrue(hasError());
            assertEquals(originalPort, session.proxyPort());
            assertEquals(originalPort, engine.port());
        }
        try (var occupied = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            submit(Integer.toString(occupied.getLocalPort()));
            await(this::hasError);
        }
        assertEquals(originalPort, session.proxyPort());
        assertEquals(originalPort, engine.port());
        assertTrue(engine.running());
        assertSame(engine, session.engine);
        assertEquals(owner, session.projectId());
        assertArrayEquals(ca, session.ca.encoded());
        scenario.onActivity(
                a -> {
                    assertTrue(
                            ((EditText) a.findViewById(R.id.repeater_raw))
                                    .getText()
                                    .toString()
                                    .endsWith("keep-port-draft"));
                    dialog(a).getButton(-2).performClick();
                });
    }

    @Test
    public void newPortReachesWebViewAndPersistsAcrossProjectReopen() throws Exception {
        int port = freePort();
        open();
        submit(Integer.toString(port));
        await(this::closed);
        awaitBrowserPort(port);
        awaitNotification(port);
        assertEquals(port, new AppSettings(context()).proxyPort());
        open();
        scenario.onActivity(
                a -> {
                    dialog(a).getButton(-3).performClick();
                    assertEquals(
                            Integer.toString(AppSettings.DEFAULT_PROXY_PORT),
                            ((EditText) dialog(a).findViewById(R.id.proxy_port_value))
                                    .getText()
                                    .toString());
                    assertEquals(port, session.proxyPort());
                    dialog(a).getButton(-2).performClick();
                });
        ExecutorService io = Executors.newSingleThreadExecutor();
        try (var origin = new ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))) {
            var received =
                    io.submit(
                            () -> {
                                try (var socket = origin.accept()) {
                                    socket.setSoTimeout(5000);
                                    Head request = readHead(socket.getInputStream());
                                    writeResponse(
                                            socket.getOutputStream(),
                                            new Response(
                                                    200,
                                                    "OK",
                                                    List.of(
                                                            new Header("Content-Type", "text/html"),
                                                            new Header(
                                                                    "Cache-Control", "no-store")),
                                                    "<html><head><title>Port fixture</title></head><body>new port</body></html>"
                                                            .getBytes(StandardCharsets.UTF_8)),
                                            false);
                                    return request;
                                }
                            });
            String url = "http://127.0.0.1:" + origin.getLocalPort() + "/new-port?x=%2B";
            scenario.onActivity(
                    a -> {
                        ((BottomNavigationView) a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_browser);
                        EditText address = a.findViewById(R.id.address);
                        address.setText(url);
                        address.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_GO);
                    });
            assertTrue(received.get(10, TimeUnit.SECONDS).line().contains("/new-port?x=%2B"));
            await(
                    () ->
                            session.history().stream()
                                    .anyMatch(
                                            e ->
                                                    e.source().equals("Browser")
                                                            && e.request()
                                                                    .uri()
                                                                    .toString()
                                                                    .equals(url)
                                                            && e.response() != null));
        } finally {
            io.shutdownNow();
        }
        scenario.recreate();
        awaitBrowserPort(port);
        assertEquals(port, session.proxyPort());
        String owner = session.projectId();
        scenario.close();
        scenario = null;
        session.closeProject().get(10, TimeUnit.SECONDS);
        session.openProject(owner).get(10, TimeUnit.SECONDS);
        scenario = ActivityScenario.launch(MainActivity.class);
        awaitBrowserPort(port);
        assertEquals(port, session.proxyPort());
    }

    @Test
    public void changingPortKeepsAWebViewRequestPausedInIntercept() throws Exception {
        ExecutorService io = Executors.newSingleThreadExecutor();
        try (var origin = new ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))) {
            var received =
                    io.submit(
                            () -> {
                                try (var socket = origin.accept()) {
                                    socket.setSoTimeout(5000);
                                    Head request = readHead(socket.getInputStream());
                                    writeResponse(
                                            socket.getOutputStream(),
                                            new Response(
                                                    200,
                                                    "OK",
                                                    List.of(
                                                            new Header(
                                                                    "Content-Type", "text/plain")),
                                                    "kept".getBytes(StandardCharsets.UTF_8)),
                                            false);
                                    return request;
                                }
                            });
            awaitBrowserPort(originalPort);
            session.engine.setIntercept(true);
            String url = "http://127.0.0.1:" + origin.getLocalPort() + "/pending";
            scenario.onActivity(
                    a -> {
                        EditText address = a.findViewById(R.id.address);
                        address.setText(url);
                        address.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_GO);
                    });
            await(() -> !session.engine.pending().isEmpty());
            String id = session.engine.pending().get(0).exchange().id();
            tool(1);
            scenario.onActivity(
                    a ->
                            ((EditText) a.findViewById(R.id.intercept_raw))
                                    .setText("GET /edited?q=%2B HTTP/1.1\n\n"));
            int next = freePort();
            open();
            submit(Integer.toString(next));
            await(this::closed);
            awaitBrowserPort(next);
            assertTrue(
                    session.engine.pending().stream().anyMatch(p -> p.exchange().id().equals(id)));
            tool(1);
            scenario.onActivity(
                    a -> {
                        assertTrue(
                                ((EditText) a.findViewById(R.id.intercept_raw))
                                        .getText()
                                        .toString()
                                        .startsWith("GET /edited?q=%2B"));
                        a.findViewById(R.id.forward).performClick();
                    });
            assertTrue(received.get(10, TimeUnit.SECONDS).line().contains("/edited?q=%2B"));
            session.engine.setIntercept(false);
            await(
                    () ->
                            session.history().stream()
                                    .anyMatch(e -> e.id().equals(id) && e.response() != null));
        } finally {
            io.shutdownNow();
        }
    }

    @Test
    public void portPreferencesValidatePersistAndRecoverInvalidStoredValues() {
        String name = "proxy-port-test-" + UUID.randomUUID();
        try {
            var settings = new AppSettings(context(), name);
            assertEquals(AppSettings.DEFAULT_PROXY_PORT, settings.proxyPort());
            settings.setProxyPort(18080);
            assertEquals(18080, new AppSettings(context(), name).proxyPort());
            for (int invalid : new int[] {0, -1, 65536})
                try {
                    settings.setProxyPort(invalid);
                    fail("Invalid port accepted");
                } catch (IllegalArgumentException expected) {
                }
            assertEquals(18080, settings.proxyPort());
            context().getSharedPreferences(name, 0).edit().putInt("proxy_port", -1).commit();
            assertEquals(
                    AppSettings.DEFAULT_PROXY_PORT, new AppSettings(context(), name).proxyPort());
        } finally {
            context().deleteSharedPreferences(name);
        }
    }
}

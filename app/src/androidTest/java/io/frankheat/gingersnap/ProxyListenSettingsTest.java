package io.frankheat.gingersnap;

import android.content.Context;
import android.widget.*;
import androidx.appcompat.app.AlertDialog;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import org.junit.*;
import org.junit.runner.RunWith;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;

@RunWith(AndroidJUnit4.class)
public class ProxyListenSettingsTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private Session session;
    private AppSettings settings;
    private ActivityScenario<MainActivity> scenario;
    private String originalAddress, originalError;
    private int originalPort;

    private Context context() {
        return InstrumentationRegistry.getInstrumentation().getTargetContext();
    }

    @Before
    public void setup() throws Exception {
        settings = new AppSettings(context());
        originalAddress = settings.proxyListenAddress();
        originalPort = settings.proxyPort();
        session = Session.get(context());
        originalError = session.error;
        session.changeProxyListenAddress(ProxyListenAddress.LOCAL).get(10, TimeUnit.SECONDS);
        session.engine.start(originalPort);
        scenario = ActivityScenario.launch(MainActivity.class);
        Thread.sleep(500);
    }

    @After
    public void cleanup() throws Exception {
        session.engine.setIntercept(false);
        session.changeProxyListenAddress(ProxyListenAddress.LOCAL).get(10, TimeUnit.SECONDS);
        session.changeProxyPort(originalPort).get(10, TimeUnit.SECONDS);
        if (scenario != null) scenario.close();
        context().stopService(new android.content.Intent(context(), ProxyService.class));
        settings.setProxyListenAddress(originalAddress);
        session.error = originalError;
    }

    private <T> T read(Function<MainActivity, T> action) {
        AtomicReference<T> result = new AtomicReference<>();
        scenario.onActivity(a -> result.set(action.apply(a)));
        return result.get();
    }

    private AlertDialog dialog(MainActivity a) {
        try {
            var f = SettingsView.class.getDeclaredField("listenDialog");
            f.setAccessible(true);
            return (AlertDialog) f.get(a.findViewById(R.id.settings_screen));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private void open() {
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_settings);
                    SettingsTestNavigation.click(a, R.id.settings_proxy_address);
                });
    }

    private void choose(String address) {
        scenario.onActivity(
                a -> {
                    var group = (RadioGroup) dialog(a).findViewById(R.id.proxy_address_choices);
                    for (int i = 0; i < group.getChildCount(); i++)
                        if (address.equals(group.getChildAt(i).getTag())) {
                            group.check(group.getChildAt(i).getId());
                            return;
                        }
                    fail("Missing listen address");
                });
    }

    private void await(BooleanSupplier condition) throws Exception {
        long end = System.currentTimeMillis() + 10000;
        while (System.currentTimeMillis() < end) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(40);
        }
        fail("Listen configuration did not settle");
    }

    private String network() {
        Assume.assumeFalse(ProxyListenAddress.available().isEmpty());
        return ProxyListenAddress.available().get(0).address();
    }

    private int freePort() throws Exception {
        try (var server = new ServerSocket(0, 1, InetAddress.getByName(ProxyListenAddress.LOCAL))) {
            return server.getLocalPort();
        }
    }

    @Test
    public void selectingWildcardKeepsLocalBrowserAndCanResetToLocal() throws Exception {
        String address = ProxyListenAddress.ALL;
        String clientAddress = network();
        byte[] ca = session.ca.encoded();
        ProxyEngine engine = session.engine;
        open();
        choose(address);
        scenario.onActivity(a -> dialog(a).getButton(-2).performClick());
        assertEquals(ProxyListenAddress.LOCAL, settings.proxyListenAddress());
        open();
        choose(address);
        scenario.onActivity(a -> dialog(a).getButton(-1).performClick());
        await(() -> address.equals(session.engine.listenAddress()) && read(a -> dialog(a) == null));
        assertEquals(address, new AppSettings(context()).proxyListenAddress());
        assertEquals(originalPort, engine.port());
        assertSame(engine, session.engine);
        assertArrayEquals(ca, session.ca.encoded());
        ExecutorService io = Executors.newSingleThreadExecutor();
        try (ServerSocket origin =
                new ServerSocket(0, 2, InetAddress.getByName(ProxyListenAddress.LOCAL))) {
            Future<Head> request =
                    io.submit(
                            () -> {
                                try (Socket connection = origin.accept()) {
                                    connection.setSoTimeout(5000);
                                    Head head = readHead(connection.getInputStream());
                                    writeResponse(
                                            connection.getOutputStream(),
                                            new Response(
                                                    200,
                                                    "OK",
                                                    List.of(
                                                            new Header(
                                                                    "Content-Type", "text/html")),
                                                    "<title>Listen fixture</title>local browser works"
                                                            .getBytes(StandardCharsets.UTF_8)),
                                            false);
                                    return head;
                                }
                            });
            String target = "http://127.0.0.1:" + origin.getLocalPort() + "/network-listen";
            try (Socket client = new Socket(clientAddress, engine.port())) {
                client.setSoTimeout(5000);
                client.getOutputStream()
                        .write(
                                ("GET "
                                                + target
                                                + " HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n")
                                        .getBytes(StandardCharsets.US_ASCII));
                Head head = readHead(client.getInputStream());
                assertTrue(head.line().contains("200"));
                assertTrue(
                        new String(
                                        readBody(client.getInputStream(), head.headers(), false),
                                        StandardCharsets.UTF_8)
                                .contains("local browser works"));
            }
            assertTrue(request.get(10, TimeUnit.SECONDS).line().contains("/network-listen"));
            Future<Head> browser =
                    io.submit(
                            () -> {
                                try (Socket connection = origin.accept()) {
                                    connection.setSoTimeout(5000);
                                    Head head = readHead(connection.getInputStream());
                                    writeResponse(
                                            connection.getOutputStream(),
                                            new Response(
                                                    200,
                                                    "OK",
                                                    List.of(
                                                            new Header(
                                                                    "Content-Type", "text/html")),
                                                    "<title>Browser</title>ok"
                                                            .getBytes(StandardCharsets.UTF_8)),
                                            false);
                                    return head;
                                }
                            });
            String url = "http://127.0.0.1:" + origin.getLocalPort() + "/listen";
            scenario.onActivity(
                    a -> {
                        ((BottomNavigationView) a.findViewById(R.id.navigation))
                                .setSelectedItemId(R.id.nav_browser);
                        EditText field = a.findViewById(R.id.address);
                        field.setText(url);
                        field.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_GO);
                    });
            assertTrue(browser.get(10, TimeUnit.SECONDS).line().contains("/listen"));
        } finally {
            io.shutdownNow();
        }
        scenario.recreate();
        Thread.sleep(600);
        await(() -> address.equals(session.engine.listenAddress()));
        assertEquals(address, settings.proxyListenAddress());
        int newPort = freePort();
        session.changeProxyPort(newPort).get(10, TimeUnit.SECONDS);
        assertEquals(newPort, engine.port());
        assertEquals(address, engine.listenAddress());
        open();
        scenario.onActivity(
                a -> {
                    var dialog = dialog(a);
                    dialog.getButton(-3).performClick();
                    assertEquals(address, settings.proxyListenAddress());
                    dialog.getButton(-1).performClick();
                });
        await(
                () ->
                        ProxyListenAddress.LOCAL.equals(session.engine.listenAddress())
                                && read(a -> dialog(a) == null));
        assertEquals(ProxyListenAddress.LOCAL, settings.proxyListenAddress());
        assertTrue(engine.running());
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(clientAddress, newPort), 500);
            fail("Network socket remains open");
        } catch (java.io.IOException expected) {
        }
    }

    @Test
    public void unavailableAddressNeverReplacesWorkingConfigAndStartupFallsBackToLocal()
            throws Exception {
        try {
            session.changeProxyListenAddress("192.0.2.254").get(10, TimeUnit.SECONDS);
            fail("Unassigned address accepted");
        } catch (ExecutionException expected) {
        }
        assertEquals(ProxyListenAddress.LOCAL, settings.proxyListenAddress());
        assertTrue(session.engine.running());
        settings.setProxyListenAddress("192.0.2.254");
        session.io
                .submit(
                        () -> {
                            try {
                                session.startProxy();
                            } catch (Exception e) {
                                throw new RuntimeException(e);
                            }
                        })
                .get(10, TimeUnit.SECONDS);
        assertTrue(session.engine.running());
        assertEquals(ProxyListenAddress.LOCAL, session.engine.listenAddress());
        assertEquals(originalPort, session.engine.port());
        assertTrue(session.error.contains("Network proxy unavailable"));
    }

    @Test
    public void preferencesPersistAndInvalidStoredAddressesRecoverToLocal() {
        String store = "proxy-listen-" + UUID.randomUUID();
        try {
            var prefs = new AppSettings(context(), store);
            assertEquals(ProxyListenAddress.LOCAL, prefs.proxyListenAddress());
            prefs.setProxyListenAddress("192.168.1.15");
            assertEquals("192.168.1.15", new AppSettings(context(), store).proxyListenAddress());
            context()
                    .getSharedPreferences(store, 0)
                    .edit()
                    .putString("proxy_listen_address", "invalid")
                    .commit();
            assertEquals(ProxyListenAddress.LOCAL, prefs.proxyListenAddress());
        } finally {
            context().deleteSharedPreferences(store);
        }
    }
}

package io.frankheat.gingersnap;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class BrowserNavigationRecreationTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;
    private ServerSocket origin;
    private ExecutorService server;

    @Before
    public void setup() throws Exception {
        origin = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
        server = Executors.newSingleThreadExecutor();
        server.submit(
                () -> {
                    while (!origin.isClosed())
                        try (Socket socket = origin.accept()) {
                            socket.setSoTimeout(5000);
                            var reader =
                                    new BufferedReader(
                                            new InputStreamReader(
                                                    socket.getInputStream(),
                                                    StandardCharsets.US_ASCII));
                            String line = reader.readLine();
                            if (line == null) continue;
                            while ((line = reader.readLine()) != null && !line.isEmpty()) {}
                            byte[] body =
                                    "<html><title>Navigation fixture</title><body>No external resources</body></html>"
                                            .getBytes(StandardCharsets.UTF_8);
                            socket.getOutputStream()
                                    .write(
                                            ("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: "
                                                            + body.length
                                                            + "\r\nConnection: close\r\n\r\n")
                                                    .getBytes(StandardCharsets.US_ASCII));
                            socket.getOutputStream().write(body);
                        } catch (IOException ignored) {
                        }
                });
        scenario = ActivityScenario.launch(MainActivity.class);
        Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext())
                .changeProxyEnabled(false)
                .get(10, TimeUnit.SECONDS);
    }

    @After
    public void cleanup() throws Exception {
        if (scenario != null) scenario.close();
        if (origin != null) origin.close();
        if (server != null) server.shutdownNow();
    }

    private String url(String path) {
        return "http://127.0.0.1:" + origin.getLocalPort() + path;
    }

    private <T> T read(Function<MainActivity, T> action) {
        var result = new AtomicReference<T>();
        scenario.onActivity(a -> result.set(action.apply(a)));
        return result.get();
    }

    private void await(BooleanSupplier predicate) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < until) {
            if (predicate.getAsBoolean()) return;
            Thread.sleep(30);
        }
        fail("Browser navigation did not settle");
    }

    private void loaded(String path) throws Exception {
        await(
                () ->
                        read(
                                a ->
                                        a.browserTabs.active() != null
                                                && a.browserTabs.active().url.equals(url(path))
                                                && !a.browserTabs.active().loading
                                                && a.browserTabs
                                                                .active()
                                                                .view
                                                                .copyBackForwardList()
                                                                .getSize()
                                                        > 0));
    }

    private void navigate(String path) throws Exception {
        await(() -> read(a -> a.browserTabs.navigate(url(path))));
        loaded(path);
    }

    @Test
    public void recreationPreservesTheCurrentHistoryIndexAndBothDirections() throws Exception {
        navigate("/one");
        navigate("/two");
        navigate("/three");
        scenario.onActivity(a -> a.browserTabs.back());
        loaded("/two");
        scenario.recreate();
        loaded("/two");
        scenario.onActivity(
                a -> {
                    var view = a.browserTabs.active().view;
                    assertTrue(view.canGoBack());
                    assertTrue(view.canGoForward());
                    assertEquals(3, view.copyBackForwardList().getSize());
                    assertEquals(1, view.copyBackForwardList().getCurrentIndex());
                    a.browserTabs.forward();
                });
        loaded("/three");
        scenario.onActivity(a -> a.browserTabs.back());
        loaded("/two");
        scenario.onActivity(a -> a.browserTabs.back());
        loaded("/one");
    }

    @Test
    public void inactiveTabsRetainTheirOwnNavigationUntilSelected() throws Exception {
        navigate("/first-one");
        navigate("/first-two");
        String first = read(a -> a.browserTabs.active().id);
        scenario.onActivity(a -> a.browserTabs.newTab("", true));
        navigate("/second-one");
        navigate("/second-two");
        String second = read(a -> a.browserTabs.active().id);
        scenario.recreate();
        loaded("/second-two");
        scenario.onActivity(
                a -> {
                    assertEquals(second, a.browserTabs.active().id);
                    assertEquals(2, a.browserTabs.active().view.copyBackForwardList().getSize());
                    assertNotNull(a.browserTabs.find(first).history);
                    a.browserTabs.select(first);
                });
        loaded("/first-two");
        scenario.onActivity(
                a -> {
                    assertEquals(2, a.browserTabs.active().view.copyBackForwardList().getSize());
                    a.browserTabs.back();
                });
        loaded("/first-one");
        scenario.onActivity(a -> a.browserTabs.select(second));
        loaded("/second-two");
        scenario.onActivity(a -> assertTrue(a.browserTabs.active().view.canGoBack()));
    }

    @Test
    public void anotherProjectCannotConsumeRetainedNavigation() throws Exception {
        navigate("/one");
        navigate("/two");
        scenario.onActivity(
                a -> {
                    var state = a.browserTabs.snapshot();
                    var wrong = a.browserTabs.recreationState("another-project");
                    a.browserTabs.restore(state, wrong);
                });
        loaded("/two");
        scenario.onActivity(
                a -> {
                    assertFalse(a.browserTabs.active().view.canGoBack());
                    assertEquals(1, a.browserTabs.active().view.copyBackForwardList().getSize());
                });
    }

    @Test
    public void normalProjectRestorationStillUsesOnlyTheDurableSnapshot() throws Exception {
        navigate("/one");
        navigate("/two");
        scenario.onActivity(a -> a.browserTabs.restore(a.browserTabs.snapshot()));
        loaded("/two");
        scenario.onActivity(a -> assertFalse(a.browserTabs.active().view.canGoBack()));
    }

    @Test
    public void blankTabsCanBeRecreatedWithoutLoadingAnAddress() {
        scenario.recreate();
        scenario.onActivity(
                a -> {
                    assertNotNull(a.browserTabs.active());
                    assertFalse(a.browserTabs.active().hasPage);
                    assertFalse(a.browserTabs.active().view.canGoBack());
                });
    }
}

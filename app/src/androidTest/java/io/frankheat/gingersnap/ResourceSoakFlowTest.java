package io.frankheat.gingersnap;

import android.os.Debug;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.*;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.util.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static org.junit.Assert.*;

/** Repeated editor/browser lifecycles in a disposable project; measurements include warmed WebView. */
@RunWith(AndroidJUnit4.class)
public class ResourceSoakFlowTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();

    private static long heap() {
        var runtime = Runtime.getRuntime();
        return runtime.totalMemory() - runtime.freeMemory();
    }

    private static int descriptors() {
        String[] names = new File("/proc/self/fd").list();
        assertNotNull(names);
        return names.length;
    }

    private void collect() throws Exception {
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        for (int i = 0; i < 3; i++) {
            Runtime.getRuntime().gc();
            Runtime.getRuntime().runFinalization();
            Thread.sleep(150);
        }
    }

    private void report(String value) {
        var bundle = new android.os.Bundle();
        bundle.putString("stream", value + "\n");
        InstrumentationRegistry.getInstrumentation().sendStatus(2, bundle);
    }

    @Test
    public void repeatedMessageAndBrowserTabClosuresReleaseViewsAndBodyReaders() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File fixture = File.createTempFile("editor-soak-", ".body", context.getCacheDir());
        Files.write(
                fixture.toPath(),
                ("{\"padding\":\"" + "x".repeat(512 * 1024) + "\"}")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        List<WeakReference<?>> closed = new ArrayList<>();
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            // Warm Chromium, fonts, dialog and syntax paths before measuring retained resources.
            cycle(scenario, fixture, closed, 6);
            closed.clear();
            collect();
            int beforeFd = descriptors();
            long beforeHeap = heap(), beforeNative = Debug.getNativeHeapAllocatedSize();
            cycle(scenario, fixture, closed, 30);
            collect();
            long end = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
            while ((descriptors() > beforeFd + 12
                            || closed.stream().filter(ref -> ref.get() != null).count() > 2)
                    && System.nanoTime() < end) collect();
            long live = closed.stream().filter(ref -> ref.get() != null).count(),
                    heapDelta = heap() - beforeHeap,
                    nativeDelta = Debug.getNativeHeapAllocatedSize() - beforeNative;
            report(
                    "Resource soak: 30 editor + browser tab cycles; fd "
                            + beforeFd
                            + " -> "
                            + descriptors()
                            + ", retained views "
                            + live
                            + "/"
                            + closed.size()
                            + ", Java heap delta "
                            + heapDelta
                            + ", native heap delta "
                            + nativeDelta);
            assertTrue("Closed editor/WebView objects remained retained", live <= 2);
            assertTrue(
                    "Captured file readers did not return to a bounded baseline",
                    descriptors() <= beforeFd + 12);
            assertTrue("Unbounded retained Java message data", heapDelta < 32L * 1024 * 1024);
            scenario.onActivity(
                    a ->
                            assertEquals(
                                    "Temporary browser tabs were not removed",
                                    1,
                                    a.browserTabs.tabs().size()));
        } finally {
            fixture.delete();
        }
    }

    @Test
    public void closingNativeWebViewReleasesItsEventSourceConnection() throws Exception {
        var workers = java.util.concurrent.Executors.newCachedThreadPool();
        var sockets = java.util.concurrent.ConcurrentHashMap.<java.net.Socket>newKeySet();
        var released = new java.util.concurrent.CountDownLatch(1);
        try (var server =
                        new java.net.ServerSocket(
                                0, 8, java.net.InetAddress.getByName("127.0.0.1"));
                var scenario = ActivityScenario.launch(MainActivity.class)) {
            workers.submit(
                    () -> {
                        while (!Thread.currentThread().isInterrupted())
                            try {
                                var socket = server.accept();
                                sockets.add(socket);
                                workers.submit(
                                        () -> {
                                            boolean event = false;
                                            try (socket) {
                                                var head = readHead(socket.getInputStream());
                                                event = head.line().contains("/events");
                                                var out = socket.getOutputStream();
                                                if (event) {
                                                    out.write(
                                                            "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nTransfer-Encoding: chunked\r\n\r\n"
                                                                    .getBytes(
                                                                            java.nio.charset
                                                                                    .StandardCharsets
                                                                                    .US_ASCII));
                                                    byte[] chunk =
                                                            "data: ready\n\n"
                                                                    .getBytes(
                                                                            java.nio.charset
                                                                                    .StandardCharsets
                                                                                    .US_ASCII);
                                                    while (!Thread.currentThread()
                                                            .isInterrupted()) {
                                                        out.write(
                                                                (Integer.toHexString(chunk.length)
                                                                                + "\r\n")
                                                                        .getBytes(
                                                                                java.nio.charset
                                                                                        .StandardCharsets
                                                                                        .US_ASCII));
                                                        out.write(chunk);
                                                        out.write(
                                                                "\r\n"
                                                                        .getBytes(
                                                                                java.nio.charset
                                                                                        .StandardCharsets
                                                                                        .US_ASCII));
                                                        out.flush();
                                                        Thread.sleep(30);
                                                    }
                                                } else {
                                                    byte[] html =
                                                            "<!doctype html><script>window.events=new EventSource('/events');events.onmessage=()=>document.title='Resource event ready';</script>"
                                                                    .getBytes(
                                                                            java.nio.charset
                                                                                    .StandardCharsets
                                                                                    .UTF_8);
                                                    out.write(
                                                            ("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: "
                                                                            + html.length
                                                                            + "\r\nConnection: close\r\n\r\n")
                                                                    .getBytes(
                                                                            java.nio.charset
                                                                                    .StandardCharsets
                                                                                    .US_ASCII));
                                                    out.write(html);
                                                    out.flush();
                                                }
                                            } catch (Exception ignored) {
                                            } finally {
                                                sockets.remove(socket);
                                                if (event) released.countDown();
                                            }
                                        });
                            } catch (IOException stopped) {
                                break;
                            }
                    });
            scenario.onActivity(
                    a ->
                            assertTrue(
                                    a.browserTabs.navigate(
                                            "http://127.0.0.1:" + server.getLocalPort() + "/")));
            var ready = new java.util.concurrent.atomic.AtomicBoolean();
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10);
            while (!ready.get() && System.nanoTime() < deadline) {
                scenario.onActivity(
                        a ->
                                ready.set(
                                        "Resource event ready"
                                                .equals(a.browserTabs.active().view.getTitle())));
                Thread.sleep(30);
            }
            assertTrue("Native EventSource did not receive events", ready.get());
            scenario.onActivity(a -> a.browserTabs.close(a.browserTabs.active().id));
            assertTrue(
                    "Destroying WebView left its event stream connected",
                    released.await(4, java.util.concurrent.TimeUnit.SECONDS));
        } finally {
            for (var socket : sockets) socket.close();
            workers.shutdownNow();
        }
    }

    private void cycle(
            ActivityScenario<MainActivity> scenario,
            File fixture,
            List<WeakReference<?>> closed,
            int count)
            throws Exception {
        for (int i = 0; i < count; i++) {
            var dialog = new java.util.concurrent.atomic.AtomicReference<ExchangeDetailsDialog>();
            scenario.onActivity(
                    a -> {
                        try {
                            var tab = a.browserTabs.newTab("", true);
                            assertNotNull(tab);
                            closed.add(new WeakReference<>(tab.view));
                            a.browserTabs.close(tab.id);
                            var response =
                                    new Response(
                                            200,
                                            "OK",
                                            List.of(new Header("Content-Type", "application/json")),
                                            MessageBody.file(fixture),
                                            Protocol.HTTP_1_1,
                                            List.of());
                            var request =
                                    new Request(
                                            "GET",
                                            uri("https://resource.test/large"),
                                            List.of(),
                                            new byte[0]);
                            var view =
                                    new ExchangeDetailsDialog(
                                            a,
                                            new ProxyEngine.Exchange(
                                                    "resource-soak",
                                                    1,
                                                    "Browser",
                                                    request,
                                                    response,
                                                    "Completed",
                                                    1,
                                                    ""),
                                            Map.of());
                            dialog.set(view);
                            closed.add(new WeakReference<>(view));
                            view.show();
                            ((com.google.android.material.tabs.TabLayout)
                                            view.findViewById(R.id.exchange_tabs))
                                    .getTabAt(1)
                                    .select();
                        } catch (Exception error) {
                            throw new RuntimeException(error);
                        }
                    });
            Thread.sleep(70);
            scenario.onActivity(
                    a -> {
                        var view = dialog.getAndSet(null);
                        view.dismiss();
                    });
        }
    }
}

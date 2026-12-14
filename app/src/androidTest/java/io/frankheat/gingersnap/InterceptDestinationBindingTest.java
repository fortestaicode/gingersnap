package io.frankheat.gingersnap;

import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import androidx.appcompat.app.AlertDialog;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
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

@RunWith(AndroidJUnit4.class)
public class InterceptDestinationBindingTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();
    private ActivityScenario<MainActivity> scenario;
    private Session session;
    private ServerSocket origin;
    private final List<Socket> clients = new ArrayList<>();

    @Before
    public void setup() throws Exception {
        session = Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        origin = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
        scenario = ActivityScenario.launch(MainActivity.class);
        session.changeProxyEnabled(true).get(10, TimeUnit.SECONDS);
        session.engine.setInterceptionPolicy(InterceptPolicy.defaults());
        session.engine.setIntercept(true);
        scenario.onActivity(
                a -> {
                    ((BottomNavigationView) a.findViewById(R.id.navigation))
                            .setSelectedItemId(R.id.nav_tools);
                    TabLayout tabs = a.findViewById(R.id.tool_tabs);
                    for (int i = 0; i < tabs.getTabCount(); i++)
                        if (tabs.getTabAt(i).getTag() == ToolLayout.Tool.INTERCEPT)
                            tabs.getTabAt(i).select();
                });
    }

    @After
    public void cleanup() throws Exception {
        for (Socket client : clients) client.close();
        if (session != null && session.engine != null) session.engine.setIntercept(false);
        if (scenario != null) scenario.close();
        if (origin != null) origin.close();
    }

    private <T> T read(Function<MainActivity, T> action) {
        var value = new AtomicReference<T>();
        scenario.onActivity(a -> value.set(action.apply(a)));
        return value.get();
    }

    private void await(BooleanSupplier predicate) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < until) {
            if (predicate.getAsBoolean()) return;
            Thread.sleep(30);
        }
        fail("Intercept UI did not settle");
    }

    private String url(String path) {
        return "http://127.0.0.1:" + origin.getLocalPort() + path;
    }

    private Socket enqueue(String path, String marker) throws Exception {
        Socket socket = new Socket("127.0.0.1", session.engine.port());
        socket.setSoTimeout(10000);
        clients.add(socket);
        socket.getOutputStream()
                .write(
                        ("GET "
                                        + url(path)
                                        + " HTTP/1.1\r\nHost: 127.0.0.1:"
                                        + origin.getLocalPort()
                                        + "\r\nX-Message: "
                                        + marker
                                        + "\r\n\r\n")
                                .getBytes(StandardCharsets.US_ASCII));
        socket.getOutputStream().flush();
        return socket;
    }

    private RequestDestinationView destination(MainActivity a) {
        return a.findViewById(R.id.intercept_url);
    }

    private AlertDialog dialog(RequestDestinationView view) {
        try {
            var field = RequestDestinationView.class.getDeclaredField("dialog");
            field.setAccessible(true);
            return (AlertDialog) field.get(view);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private AlertDialog open() throws Exception {
        scenario.onActivity(a -> destination(a).findViewById(R.id.destination_edit).performClick());
        await(
                () ->
                        read(
                                a ->
                                        dialog(destination(a)) != null
                                                && dialog(destination(a)).isShowing()));
        return read(a -> dialog(destination(a)));
    }

    private void replacedMessage(boolean sameUrl) throws Exception {
        Socket first = enqueue(sameUrl ? "/shared" : "/first", "A");
        await(() -> session.engine.pending().size() == 1);
        Socket second = enqueue(sameUrl ? "/shared" : "/second", "B");
        await(() -> session.engine.pending().size() == 2);
        await(
                () ->
                        read(
                                a ->
                                        ((EditText) a.findViewById(R.id.intercept_raw))
                                                .getText()
                                                .toString()
                                                .contains("X-Message: A")));
        AlertDialog stale = open();
        var oldSave = stale.getButton(AlertDialog.BUTTON_POSITIVE);
        EditText oldPort = stale.findViewById(R.id.destination_port);
        scenario.onActivity(
                a ->
                        ((EditText) stale.findViewById(R.id.destination_host))
                                .setText("wrong-target.test"));
        first.close();
        await(() -> session.engine.pending().size() == 1);
        await(
                () ->
                        read(
                                a ->
                                        ((EditText) a.findViewById(R.id.intercept_raw))
                                                .getText()
                                                .toString()
                                                .contains("X-Message: B")));
        assertFalse(read(a -> stale.isShowing()));
        assertEquals(url(sameUrl ? "/shared" : "/second"), read(a -> destination(a).getText()));
        AlertDialog current = open();
        scenario.onActivity(
                a -> {
                    oldSave.performClick();
                    oldPort.onEditorAction(EditorInfo.IME_ACTION_DONE);
                    assertTrue(current.isShowing());
                    assertSame(current, dialog(destination(a)));
                    assertEquals(
                            "127.0.0.1",
                            ((EditText) current.findViewById(R.id.destination_host))
                                    .getText()
                                    .toString());
                    assertEquals(url(sameUrl ? "/shared" : "/second"), destination(a).getText());
                    current.dismiss();
                });
        var upstream =
                new FutureTask<Request>(
                        () -> {
                            try (Socket socket = origin.accept()) {
                                socket.setSoTimeout(10000);
                                Head head = readHead(socket.getInputStream());
                                Request request =
                                        request(
                                                head,
                                                readBody(
                                                        socket.getInputStream(),
                                                        head.headers(),
                                                        false),
                                                null);
                                writeResponse(
                                        socket.getOutputStream(),
                                        new Response(
                                                200,
                                                "OK",
                                                List.of(),
                                                "unchanged".getBytes(StandardCharsets.US_ASCII)),
                                        false);
                                return request;
                            }
                        });
        var worker = new Thread(upstream, "destination-fixture");
        worker.setDaemon(true);
        worker.start();
        scenario.onActivity(a -> a.findViewById(R.id.forward).performClick());
        Request sent = upstream.get(10, TimeUnit.SECONDS);
        assertEquals(sameUrl ? "/shared" : "/second", sent.uri().getPath());
        assertEquals("B", header(sent.headers(), "X-Message"));
        assertEquals("127.0.0.1:" + origin.getLocalPort(), header(sent.headers(), "Host"));
        var bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int count;
        while ((count = second.getInputStream().read(buffer)) != -1) bytes.write(buffer, 0, count);
        String response = bytes.toString(StandardCharsets.US_ASCII.name());
        assertTrue(response, response.contains("200 OK"));
        assertTrue(response.contains("unchanged"));
    }

    @Test
    public void closedRequestCannotRetargetTheNextRequest() throws Exception {
        replacedMessage(false);
    }

    @Test
    public void identicalUrlsStillHaveDifferentEditorBindings() throws Exception {
        replacedMessage(true);
    }

    @Test
    public void closingTheLastPendingRequestInvalidatesSaveAndIme() throws Exception {
        Socket only = enqueue("/last", "A");
        await(() -> session.engine.pending().size() == 1);
        await(() -> read(a -> destination(a).isShown()));
        AlertDialog stale = open();
        View save = stale.getButton(AlertDialog.BUTTON_POSITIVE);
        EditText port = stale.findViewById(R.id.destination_port);
        only.close();
        await(() -> session.engine.pending().isEmpty());
        await(() -> read(a -> !destination(a).isShown()));
        scenario.onActivity(
                a -> {
                    assertFalse(stale.isShowing());
                    save.performClick();
                    port.onEditorAction(EditorInfo.IME_ACTION_DONE);
                    assertEquals("", destination(a).getText());
                    assertFalse(a.findViewById(R.id.forward).isEnabled());
                });
    }

    @Test
    public void refreshingTheSameMessageKeepsItsUnsavedHostEdit() throws Exception {
        enqueue("/first", "A");
        await(() -> session.engine.pending().size() == 1);
        await(() -> read(a -> destination(a).isShown()));
        AlertDialog opened = open();
        scenario.onActivity(
                a ->
                        ((EditText) opened.findViewById(R.id.destination_host))
                                .setText("edited.test"));
        enqueue("/second", "B");
        await(() -> session.engine.pending().size() == 2);
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        Thread.sleep(300);
        scenario.onActivity(
                a -> {
                    assertSame(opened, dialog(destination(a)));
                    assertTrue(opened.isShowing());
                    assertEquals(
                            "edited.test",
                            ((EditText) opened.findViewById(R.id.destination_host))
                                    .getText()
                                    .toString());
                    opened.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                    assertEquals(
                            "http://edited.test:" + origin.getLocalPort() + "/",
                            destination(a).getText());
                });
        for (var pending : session.engine.pending()) session.engine.decide(pending.key(), null);
    }

    @Test
    public void recreationKeepsTheSelectedPendingMessageAndItsDraft() throws Exception {
        enqueue("/first", "A");
        await(() -> session.engine.pending().size() == 1);
        enqueue("/second", "B");
        await(() -> session.engine.pending().size() == 2);
        await(
                () ->
                        read(
                                a ->
                                        ((EditText) a.findViewById(R.id.intercept_raw))
                                                .getText()
                                                .toString()
                                                .contains("X-Message: A")));
        RepeaterUi.pending(scenario, 2);
        await(
                () ->
                        read(
                                a ->
                                        ((EditText) a.findViewById(R.id.intercept_raw))
                                                .getText()
                                                .toString()
                                                .contains("X-Message: B")));
        String edited =
                read(a -> ((EditText) a.findViewById(R.id.intercept_raw)).getText().toString())
                        .replace("X-Message: B", "X-Message: edited");
        scenario.onActivity(a -> ((EditText) a.findViewById(R.id.intercept_raw)).setText(edited));
        scenario.recreate();
        await(
                () ->
                        read(
                                a ->
                                        ((EditText) a.findViewById(R.id.intercept_raw))
                                                .getText()
                                                .toString()
                                                .equals(edited)));
        scenario.onActivity(
                a ->
                        assertEquals(
                                "Request 2",
                                ((android.widget.TextView)
                                                a.findViewById(R.id.intercept_queue_picker))
                                        .getText()
                                        .toString()));
        RepeaterUi.pending(scenario, 1);
        await(
                () ->
                        read(
                                a ->
                                        ((EditText) a.findViewById(R.id.intercept_raw))
                                                .getText()
                                                .toString()
                                                .contains("X-Message: A")));
        RepeaterUi.pending(scenario, 2);
        await(
                () ->
                        read(
                                a ->
                                        ((EditText) a.findViewById(R.id.intercept_raw))
                                                .getText()
                                                .toString()
                                                .equals(edited)));
    }

    @Test
    public void repeatedDropActionsDoNotKeepACompletedMessageEditable() throws Exception {
        enqueue("/first", "A");
        await(() -> session.engine.pending().size() == 1);
        enqueue("/second", "B");
        await(() -> session.engine.pending().size() == 2);
        await(() -> read(a -> a.findViewById(R.id.drop).isEnabled()));
        scenario.onActivity(
                a -> {
                    for (int i = 0; i < 6; i++) a.findViewById(R.id.drop).performClick();
                    assertFalse(a.findViewById(R.id.forward).isEnabled());
                    assertFalse(a.findViewById(R.id.intercept_raw).isEnabled());
                    assertFalse(a.findViewById(R.id.intercept_raw).hasFocus());
                });
        await(() -> session.engine.pending().isEmpty());
    }
}

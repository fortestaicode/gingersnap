package io.frankheat.gingersnap;

import android.widget.EditText;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.tabs.TabLayout;
import org.junit.*;
import org.junit.runner.RunWith;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;

@RunWith(AndroidJUnit4.class)
public class RepeaterHistoryFlowTest {
    @Rule public final IsolatedProjectRule project = new IsolatedProjectRule();

    private void tool(MainActivity a) {
        ((BottomNavigationView) a.findViewById(R.id.navigation)).setSelectedItemId(R.id.nav_tools);
        ((TabLayout) a.findViewById(R.id.tool_tabs)).getTabAt(2).select();
    }

    @Test
    public void arrowsRestorePairsAndDraftWithoutNetworkAndSurviveReopeningTheProject()
            throws Exception {
        Session session =
                Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        String owner = session.projectId();
        var calls = new AtomicInteger();
        var executor = Executors.newSingleThreadExecutor();
        try (var server = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
                var scenario = ActivityScenario.launch(MainActivity.class)) {
            executor.submit(
                    () -> {
                        try {
                            while (!Thread.currentThread().isInterrupted())
                                try (var socket = server.accept()) {
                                    var head = readHead(socket.getInputStream());
                                    int number = calls.incrementAndGet();
                                    writeResponse(
                                            socket.getOutputStream(),
                                            new Response(
                                                    200,
                                                    "OK",
                                                    List.of(
                                                            new Header(
                                                                    "Content-Type",
                                                                    "application/octet-stream")),
                                                    new byte[] {(byte) number, 0, (byte) 255}),
                                            false);
                                }
                        } catch (Exception ignored) {
                        }
                        return null;
                    });
            for (int i = 1; i <= 2; i++) {
                final int n = i;
                scenario.onActivity(
                        a -> {
                            tool(a);
                            assertFalse(a.findViewById(R.id.repeater_history_forward).isEnabled());
                            ((RequestDestinationView) a.findViewById(R.id.repeater_url))
                                    .setText("http://127.0.0.1:" + server.getLocalPort() + "/");
                            ((EditText) a.findViewById(R.id.repeater_raw))
                                    .setText("GET /send-" + n + " HTTP/1.1\nHost: 127.0.0.1\n\n");
                            a.findViewById(R.id.replay_send).performClick();
                            assertFalse(a.findViewById(R.id.repeater_history_back).isEnabled());
                        });
                long end = System.currentTimeMillis() + 10000;
                while (session.repeaterTabs().selected().busy && System.currentTimeMillis() < end)
                    Thread.sleep(30);
                assertFalse(session.repeaterTabs().selected().busy);
                assertEquals(n, session.repeaterTabs().selected().history.size());
            }
            scenario.onActivity(
                    a -> {
                        ((EditText) a.findViewById(R.id.repeater_raw)).setText("unfinished draft");
                        a.findViewById(R.id.repeater_history_back).performClick();
                        assertTrue(
                                ((EditText) a.findViewById(R.id.repeater_raw))
                                        .getText()
                                        .toString()
                                        .contains("/send-2"));
                        a.findViewById(R.id.repeater_history_back).performClick();
                        assertTrue(
                                ((EditText) a.findViewById(R.id.repeater_raw))
                                        .getText()
                                        .toString()
                                        .contains("/send-1"));
                        assertFalse(a.findViewById(R.id.repeater_history_back).isEnabled());
                    });
            session.flush().get(10, TimeUnit.SECONDS);
            session.clearHistory().get(10, TimeUnit.SECONDS);
            session.flush().get(10, TimeUnit.SECONDS);
            String other = session.createProject("History navigation fixture").get().id();
            try {
                session.openProject(other).get();
                session.openProject(owner).get();
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                scenario.recreate();
                scenario.onActivity(
                        a -> {
                            tool(a);
                            assertTrue(
                                    ((EditText) a.findViewById(R.id.repeater_raw))
                                            .getText()
                                            .toString()
                                            .contains("/send-1"));
                        });
                var entry = session.repeaterTabs().selected();
                assertArrayEquals(
                        new byte[] {1, 0, (byte) 255},
                        session.repeaterResponse(owner, entry.responseStorage(), entry.responseId)
                                .get()
                                .body());
                scenario.onActivity(
                        a -> {
                            a.findViewById(R.id.repeater_history_forward).performClick();
                            assertTrue(
                                    ((EditText) a.findViewById(R.id.repeater_raw))
                                            .getText()
                                            .toString()
                                            .contains("/send-2"));
                            a.findViewById(R.id.repeater_history_forward).performClick();
                            assertEquals(
                                    "unfinished draft",
                                    ((EditText) a.findViewById(R.id.repeater_raw))
                                            .getText()
                                            .toString());
                            assertFalse(a.findViewById(R.id.repeater_history_forward).isEnabled());
                        });
                entry = session.repeaterTabs().selected();
                assertArrayEquals(
                        new byte[] {2, 0, (byte) 255},
                        session.repeaterResponse(owner, entry.responseStorage(), entry.responseId)
                                .get()
                                .body());
                assertEquals("Navigation sent a network request", 2, calls.get());
            } finally {
                session.deleteProject(other).get();
            }
        } finally {
            executor.shutdownNow();
        }
    }
}

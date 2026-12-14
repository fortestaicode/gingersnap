package io.frankheat.gingersnap;

import android.content.Context;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import org.junit.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.Assert.*;

public class WebSocketFlowTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();

    @Test
    public void actualWebViewUsesWsAndWssAndPersistsHandshake() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Session session = Session.get(context);
        String owner = session.projectId();
        try (var plain = new WebSocketFixture(null);
                var secure = new WebSocketFixture(session.ca.context("127.0.0.1"));
                var scenario = ActivityScenario.launch(MainActivity.class)) {
            for (var origin : new WebSocketFixture[] {plain, secure}) {
                boolean tls = origin == secure;
                String base = (tls ? "https" : "http") + "://127.0.0.1:" + origin.port();
                scenario.onActivity(
                        a -> {
                            ((BottomNavigationView) a.findViewById(R.id.navigation))
                                    .setSelectedItemId(R.id.nav_browser);
                            EditText address = a.findViewById(R.id.address);
                            address.setText(base + "/page");
                            address.onEditorAction(EditorInfo.IME_ACTION_GO);
                        });
                var ready = new AtomicBoolean();
                long end = System.currentTimeMillis() + 15000;
                while (System.currentTimeMillis() < end) {
                    scenario.onActivity(
                            a ->
                                    ready.set(
                                            a.browserTabs.active().view != null
                                                    && !a.browserTabs.active().loading
                                                    && "WebSocket fixture"
                                                            .equals(a.browserTabs.active().title)));
                    if (ready.get()) break;
                    Thread.sleep(50);
                }
                assertTrue("Fixture failed to load: " + session.error, ready.get());
                String target = (tls ? "wss" : "ws") + "://127.0.0.1:" + origin.port() + "/native";
                scenario.onActivity(
                        a ->
                                a.browserTabs
                                        .active()
                                        .view
                                        .evaluateJavascript(
                                                "(()=>{window.testSocket=new WebSocket('"
                                                        + target
                                                        + "','chat');testSocket.onopen=()=>testSocket.send('native echo');testSocket.onmessage=e=>{if(e.data==='native echo'){document.title='Socket passed';testSocket.close(1000,'done')}};testSocket.onerror=()=>document.title='Socket failed'})()",
                                                null));
                ready.set(false);
                end = System.currentTimeMillis() + 15000;
                while (System.currentTimeMillis() < end) {
                    scenario.onActivity(
                            a -> ready.set("Socket passed".equals(a.browserTabs.active().title)));
                    if (ready.get()) break;
                    Thread.sleep(50);
                }
                assertTrue("Native " + target + " failed: " + session.error, ready.get());
                session.flush().get(20, TimeUnit.SECONDS);
                var saved =
                        session.history().stream()
                                .filter(
                                        e ->
                                                e.request().uri().getPort() == origin.port()
                                                        && e.request()
                                                                .uri()
                                                                .getPath()
                                                                .equals("/native")
                                                        && e.response() != null
                                                        && e.response().status() == 101)
                                .findFirst()
                                .orElseThrow();
                assertEquals(saved.error(), "Completed", saved.state());
                var stored = session.exchange(owner, saved.id()).get(10, TimeUnit.SECONDS);
                assertEquals(101, stored.response().status());
                assertEquals("websocket", HttpCodec.header(stored.request().headers(), "Upgrade"));
            }
        }
    }
}

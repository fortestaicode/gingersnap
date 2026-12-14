package io.frankheat.gingersnap;

import android.content.Context;
import android.widget.EditText;
import android.view.inputmethod.EditorInfo;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import org.junit.runner.RunWith;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;

@RunWith(AndroidJUnit4.class)
public class LargeUploadFlowTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();

    @Test
    public void largeRequestSurvivesHistoryClearProjectReopenAndRepeaterDuplication()
            throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Session session = Session.get(context);
        String owner = session.projectId();
        long size = 12L * 1024 * 1024 + 23;
        byte[] expected = LargeResponseFixture.expected(size);
        try (var origin = new UploadFixture()) {
            var result =
                    session.engine.replay(
                            new Request(
                                    "POST",
                                    uri(origin.url()),
                                    List.of(),
                                    UploadFixture.body(size),
                                    Protocol.HTTP_1_1,
                                    List.of()));
            assertEquals(result.error(), "Completed", result.state());
            session.flush().get(30, TimeUnit.SECONDS);
            Request request =
                    session.exchange(owner, result.id()).get(10, TimeUnit.SECONDS).request();
            assertTrue(request.content().onDisk());
            assertEquals(size, request.content().length());
            RepeaterTabs tabs = session.repeaterTabs();
            var original = tabs.add(request);
            var copy = tabs.duplicate(original.id);
            session.saveWorkspace(owner, session.workspace().withRepeater(tabs.snapshot()));
            session.flush().get(30, TimeUnit.SECONDS);
            HistoryStore store = new HistoryStore(context);
            try {
                assertTrue(
                        "Large body must not be embedded into workspace JSON",
                        store.workspace(owner).encode(store.bodyDirectory(), owner).length < 65536);
                long files =
                        Arrays.stream(Objects.requireNonNull(store.bodyDirectory().listFiles()))
                                .filter(f -> f.getName().startsWith(owner + "-workspace-body-"))
                                .count();
                assertEquals(1, files);
            } finally {
                store.close();
            }
            session.clearHistory().get(30, TimeUnit.SECONDS);
            session.closeProject().get(10, TimeUnit.SECONDS);
            session.openProject(owner).get(10, TimeUnit.SECONDS);
            var restored = session.repeaterTabs().find(copy.id);
            assertNotNull(restored);
            assertEquals(size, restored.original.content().length());
            try (InputStream input = restored.original.content().open()) {
                assertArrayEquals(expected, LargeResponseFixture.hash(input));
            }
            var sent =
                    session.engine.replay(
                            RequestDraft.resolve(
                                    restored.original,
                                    restored.url,
                                    restored.raw,
                                    HttpMessageDocument.Mode.PRETTY));
            assertEquals(sent.error(), "Completed", sent.state());
            var first = origin.received.poll(5, TimeUnit.SECONDS);
            var second = origin.received.poll(5, TimeUnit.SECONDS);
            assertNotNull(first);
            assertNotNull(second);
            assertEquals(size, second.bytes());
            assertArrayEquals(expected, second.hash());
        }
    }

    @Test
    public void intruderDraftAndRunRetainLargeOriginalBodyAcrossRecoveryAndHistoryClear()
            throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Session session = Session.get(context);
        String owner = session.projectId();
        long size = 12L * 1024 * 1024 + 5;
        try (var origin = new UploadFixture()) {
            Request request =
                    new Request(
                            "POST",
                            uri(origin.url()),
                            List.of(),
                            UploadFixture.body(size),
                            Protocol.HTTP_1_1,
                            List.of());
            var spec =
                    IntruderSpec.from(request)
                            .payload(
                                    0,
                                    new IntruderSpec.Payload(
                                            IntruderSpec.Kind.NULL,
                                            "",
                                            "",
                                            "1",
                                            "1",
                                            "1",
                                            1,
                                            1,
                                            List.of()));
            var tab = session.intruder.create(owner, spec).get(20, TimeUnit.SECONDS);
            var run = session.intruder.start(owner, tab.id(), spec).get(20, TimeUnit.SECONDS);
            long end = System.currentTimeMillis() + 30000;
            while (System.currentTimeMillis() < end) {
                if (session.intruder.runs(owner, tab.id()).get().get(0).state().equals("Completed"))
                    break;
                Thread.sleep(50);
            }
            assertEquals("Completed", session.intruder.runs(owner, tab.id()).get().get(0).state());
            session.clearHistory().get(30, TimeUnit.SECONDS);
            HistoryStore history = new HistoryStore(context);
            try {
                IntruderStore store = new IntruderStore(history);
                store.recover();
                Request restored = store.spec(owner, run.id()).original();
                assertEquals(size, restored.content().length());
                try (InputStream input = restored.content().open()) {
                    assertArrayEquals(
                            LargeResponseFixture.expected(size), LargeResponseFixture.hash(input));
                }
                assertEquals(size, store.draft(owner, tab.id()).original().content().length());
                store.deleteTab(owner, tab.id());
                File folder = new File(new File(history.bodyDirectory(), "intruder"), owner);
                assertEquals(
                        0,
                        Arrays.stream(Objects.requireNonNull(folder.listFiles()))
                                .filter(f -> f.getName().startsWith("body-"))
                                .count());
            } finally {
                history.close();
            }
        }
    }

    @Test
    public void actualWebViewCanUploadTwelveMiBThroughTheProxy() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Session session = Session.get(context);
        long size = 12L * 1024 * 1024;
        try (var origin = new UploadFixture();
                var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(
                    a -> {
                        EditText address = a.findViewById(R.id.address);
                        address.setText(origin.url());
                        address.onEditorAction(EditorInfo.IME_ACTION_GO);
                    });
            assertNotNull(origin.received.poll(15, TimeUnit.SECONDS));
            long readyBy = System.currentTimeMillis() + 15000;
            var ready = new java.util.concurrent.atomic.AtomicBoolean();
            do {
                scenario.onActivity(
                        a ->
                                ready.set(
                                        a.browserTabs.active().view != null
                                                && !a.browserTabs.active().loading
                                                && a.browserTabs.active().view.getUrl() != null
                                                && a.browserTabs
                                                        .active()
                                                        .view
                                                        .getUrl()
                                                        .startsWith(origin.url())));
                if (ready.get()) break;
                Thread.sleep(50);
            } while (System.currentTimeMillis() < readyBy);
            assertTrue("Fixture page did not finish loading", ready.get());
            scenario.onActivity(
                    a ->
                            a.browserTabs
                                    .active()
                                    .view
                                    .evaluateJavascript(
                                            "(()=>{let data=new Uint8Array("
                                                    + size
                                                    + ");for(let i=0;i<data.length;i++)data[i]=(i*37+11)&255;fetch('/upload',{method:'POST',body:data}).then(r=>r.text()).then(v=>document.title=v).catch(e=>document.title='failed '+e)})()",
                                            null));
            UploadFixture.Received got = null;
            long end = System.currentTimeMillis() + 30000;
            while (System.currentTimeMillis() < end) {
                var next = origin.received.poll(100, TimeUnit.MILLISECONDS);
                if (next != null && next.head().line().startsWith("POST ")) {
                    got = next;
                    break;
                }
            }
            assertNotNull("No upload reached the origin", got);
            assertEquals(size, got.bytes());
            assertArrayEquals(LargeResponseFixture.expected(size), got.hash());
            session.flush().get(30, TimeUnit.SECONDS);
        }
    }
}

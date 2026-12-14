package io.frankheat.gingersnap;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.*;
import org.junit.runner.RunWith;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import static io.frankheat.gingersnap.HttpCodec.*;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class RepeaterCompletionRaceTest {
    @Rule public final IsolatedProjectRule isolated = new IsolatedProjectRule();
    private Session session;
    private String owner, other;

    @Before
    public void open() throws Exception {
        session = Session.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        owner = session.projectId();
        other =
                session.createProject("Repeater race " + UUID.randomUUID())
                        .get(10, TimeUnit.SECONDS)
                        .id();
        session.saveWorkspace(
                owner, session.workspace().withRepeater(session.repeaterTabs().snapshot()));
        session.flush().get(10, TimeUnit.SECONDS);
    }

    @After
    public void close() throws Exception {
        session.openProject(owner).get(10, TimeUnit.SECONDS);
        session.deleteProject(other).get(10, TimeUnit.SECONDS);
    }

    private ProxyEngine.Exchange reply(String id, String value) {
        return new ProxyEngine.Exchange(
                id,
                System.currentTimeMillis(),
                "Repeater",
                new Request("GET", URI.create("https://race.test/"), List.of(), new byte[0]),
                new Response(200, "OK", List.of(), value.getBytes(StandardCharsets.UTF_8)),
                "Completed",
                1,
                "");
    }

    private void open(String id) throws Exception {
        session.openProject(id).get(10, TimeUnit.SECONDS);
    }

    @Test
    public void aLateReplyFromAnEarlierProjectSessionCannotReplaceANewerSend() throws Exception {
        var old = session.repeaterTabs();
        var previous = old.selected();
        String older = session.beginRepeaterSend(owner, previous.id);
        open(other);
        open(owner);
        var current = session.repeaterTabs();
        var latest = current.find(previous.id);
        assertNotSame(old, current);
        latest.busy = true;
        String newer = session.beginRepeaterSend(owner, latest.id);
        var stale = reply("old-result", "old body");
        assertFalse(
                session.completeRepeaterSend(owner, old, previous, stale, "old preview", older));
        assertTrue(latest.busy);
        assertEquals("", latest.responseId);
        var fresh = reply("new-result", "new body");
        assertTrue(
                session.completeRepeaterSend(owner, current, latest, fresh, "new preview", newer));
        session.flush().get(10, TimeUnit.SECONDS);
        assertFalse(latest.busy);
        assertEquals("new-result", latest.responseId);
        assertEquals("new preview", latest.response);
        assertFalse(
                session.completeRepeaterSend(
                        owner, old, previous, stale, "late old preview", older));
        assertArrayEquals(
                "new body".getBytes(StandardCharsets.UTF_8),
                session.repeaterResponse(owner, latest.id, "new-result")
                        .get(10, TimeUnit.SECONDS)
                        .body());
        open(other);
        open(owner);
        assertEquals("new-result", session.repeaterTabs().find(latest.id).responseId);
    }

    @Test
    public void aReplyWithoutANewerSendStillPersistsToItsOriginalProject() throws Exception {
        var source = session.repeaterTabs();
        var entry = source.selected();
        String token = session.beginRepeaterSend(owner, entry.id);
        open(other);
        var response = reply("background-result", "background body");
        assertTrue(
                session.completeRepeaterSend(
                        owner, source, entry, response, "background preview", token));
        session.flush().get(10, TimeUnit.SECONDS);
        assertEquals("", session.repeaterTabs().selected().responseId);
        open(owner);
        assertEquals("background-result", session.repeaterTabs().find(entry.id).responseId);
        assertArrayEquals(
                "background body".getBytes(StandardCharsets.UTF_8),
                session.repeaterResponse(owner, entry.id, "background-result")
                        .get(10, TimeUnit.SECONDS)
                        .body());
    }

    @Test
    public void queuedPersistenceKeepsTheResponseIdentityFromBeforeTheNextSend() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        session.intruderJob(
                () -> {
                    entered.countDown();
                    assertTrue(release.await(10, TimeUnit.SECONDS));
                    return null;
                });
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        var model = session.repeaterTabs();
        var entry = model.selected();
        var old = reply("snapshot-old", "old body");
        try {
            entry.responseId = old.id();
            entry.response = "old preview";
            session.saveRepeaterResult(owner, model, entry, old.response());
            entry.responseId = "snapshot-new";
            entry.response = "new preview";
            entry.busy = true;
        } finally {
            release.countDown();
        }
        session.flush().get(10, TimeUnit.SECONDS);
        assertArrayEquals(
                "old body".getBytes(StandardCharsets.UTF_8),
                session.repeaterResponse(owner, entry.id, "snapshot-old")
                        .get(10, TimeUnit.SECONDS)
                        .body());
        assertNull(
                session.repeaterResponse(owner, entry.id, "snapshot-new")
                        .get(10, TimeUnit.SECONDS));
    }

    @Test
    public void dispatchBindsTheEngineAndTabModelAtomicallyToTheirProject() throws Exception {
        var model = session.repeaterTabs();
        var entry = model.selected();
        var engine = session.engine;
        var dispatch = session.prepareRepeaterSend(owner, model, entry.id);
        assertNotNull(dispatch);
        assertSame(engine, dispatch.engine());
        open(other);
        assertNull(session.prepareRepeaterSend(owner, model, entry.id));
        assertNull(session.prepareRepeaterSend(other, model, entry.id));
        assertSame(engine, dispatch.engine());
        assertNotSame(engine, session.engine);
        var result = reply("bound-result", "bound body");
        assertTrue(
                session.completeRepeaterSend(
                        owner, model, entry, result, "bound preview", dispatch.token()));
        session.flush().get(10, TimeUnit.SECONDS);
    }
}

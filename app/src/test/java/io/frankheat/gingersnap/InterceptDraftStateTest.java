package io.frankheat.gingersnap;

import org.junit.Test;
import java.util.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static org.junit.Assert.*;

public class InterceptDraftStateTest {
    private InterceptDraftState.Draft draft() throws Exception {
        Request request =
                new Request("GET", uri("https://example.test/path"), List.of(), new byte[0]);
        return new InterceptDraftState.Draft(
                request,
                null,
                "https://edited.test/",
                "GET /edited HTTP/1.1\n\n",
                HttpMessageDocument.Mode.RAW);
    }

    @Test
    public void draftsRetainTheirTypedBaselineAndDisplayMode() throws Exception {
        var state = new InterceptDraftState();
        state.reset("a");
        var draft = draft();
        assertTrue(state.put("a", "1", draft));
        assertSame(draft, state.get("a", "1"));
        assertEquals(HttpMessageDocument.Mode.RAW, state.get("a", "1").mode());
        assertNull(state.get("a", "1").response());
    }

    @Test
    public void projectChangesRejectStaleReadersAndWriters() throws Exception {
        var state = new InterceptDraftState();
        state.reset("a");
        state.put("a", "1", draft());
        state.reset("b");
        assertNull(state.get("a", "1"));
        assertNull(state.get("b", "1"));
        assertFalse(state.put("a", "1", draft()));
        assertTrue(state.put("b", "2", draft()));
        state.retain("a", Set.of());
        assertNotNull(state.get("b", "2"));
    }

    @Test
    public void completedMessagesReleaseTheirDrafts() throws Exception {
        var state = new InterceptDraftState();
        state.reset("a");
        state.put("a", "1", draft());
        state.put("a", "2", draft());
        state.retain("a", Set.of("2"));
        assertNull(state.get("a", "1"));
        assertNotNull(state.get("a", "2"));
        state.reset("");
        assertFalse(state.put("", "3", draft()));
        state.reset("a");
        assertFalse(state.put("a", "", draft()));
        assertNull(state.get("a", "2"));
    }
}

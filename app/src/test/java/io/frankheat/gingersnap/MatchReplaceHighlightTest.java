package io.frankheat.gingersnap;

import org.junit.Test;
import java.net.URI;
import java.util.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.MatchReplace.*;

public class MatchReplaceHighlightTest {
    private Request request() {
        return new Request(
                "GET",
                URI.create("https://example.com/"),
                List.of(
                        new Header("X-Requested-With", "io.frankheat.gingersnap"),
                        new Header("X-Test", "before")),
                new byte[0]);
    }

    private Rule replace(String match) {
        return new Rule(
                "custom",
                "Custom",
                true,
                Set.of(Tool.PROXY),
                Direction.BOTH,
                Location.HEADERS,
                Field.VALUE,
                Operation.REPLACE,
                "X-Test",
                match,
                "after",
                true,
                false);
    }

    private MatchReplace rules(Rule... values) {
        return new MatchReplace(List.of(values), ScopeRules.EMPTY);
    }

    @Test
    public void privacyStillChangesTheMessageWithoutHighlighting() {
        Request before = request();
        var edit = rules(privacyHeaderRule()).request(Tool.PROXY, before);
        assertFalse(edit.highlighted());
        assertEquals("", header(edit.value().headers(), "X-Requested-With"));
        assertEquals("io.frankheat.gingersnap", header(before.headers(), "X-Requested-With"));
        assertFalse(privacyHeaderRule().enabled(false).highlightChanges());
        assertTrue(Rule.create().highlightChanges());
    }

    @Test
    public void highlightedNoopDoesNotOverrideQuietChange() {
        assertFalse(
                rules(privacyHeaderRule(), replace("absent"))
                        .request(Tool.PROXY, request())
                        .highlighted());
        assertFalse(
                rules(privacyHeaderRule(), replace("before").enabled(false))
                        .request(Tool.PROXY, request())
                        .highlighted());
    }

    @Test
    public void actualHighlightedChangesWinInEitherOrder() {
        for (List<Rule> order :
                List.of(
                        List.of(privacyHeaderRule(), replace("before")),
                        List.of(replace("before"), privacyHeaderRule()))) {
            var edit = new MatchReplace(order, ScopeRules.EMPTY).request(Tool.PROXY, request());
            assertTrue(edit.highlighted());
            assertEquals("after", header(edit.value().headers(), "X-Test"));
            assertEquals("", header(edit.value().headers(), "X-Requested-With"));
        }
    }

    @Test
    public void responseHighlightIsIndependentAndStreamingKeepsIt() throws Exception {
        Rule quiet =
                new Rule(
                        "response",
                        "Quiet response",
                        true,
                        Set.of(Tool.PROXY),
                        Direction.RESPONSE,
                        Location.HEADERS,
                        Field.VALUE,
                        Operation.REPLACE,
                        "X-Test",
                        "before",
                        "after",
                        true,
                        false,
                        false);
        Response original =
                new Response(
                        200, "OK", List.of(new Header("X-Test", "before")), new byte[] {1, 2, 3});
        var downstream =
                new HttpTransport.ResponseStream() {
                    public boolean started() {
                        return false;
                    }

                    public java.util.concurrent.CompletableFuture<Void> start(Response response) {
                        return java.util.concurrent.CompletableFuture.completedFuture(null);
                    }

                    public java.util.concurrent.CompletableFuture<Void> content(
                            byte[] bytes, List<Header> trailers, boolean last) {
                        return java.util.concurrent.CompletableFuture.completedFuture(null);
                    }
                };
        try (var stream = new MatchReplaceStream(rules(quiet), request().uri(), downstream)) {
            stream.start(original).get();
            stream.content(original.body(), List.of(), true).get();
            var edit = stream.finish(original);
            assertFalse(edit.highlighted());
            assertEquals("after", header(edit.value().headers(), "X-Test"));
            assertArrayEquals(original.body(), edit.value().body());
        }
        assertTrue(
                rules(replace("before"))
                        .response(Tool.PROXY, request().uri(), original, true)
                        .highlighted());
    }

    @Test
    public void captureAndSequenceUpdatesPreservePresentationMetadata() {
        var original = request();
        var sent = rules(privacyHeaderRule()).request(Tool.PROXY, original).value();
        var exchange =
                new ProxyEngine.Exchange("id", 1, "Browser", sent, null, "Completed", 2, "")
                        .originals(original, null)
                        .quiet(true, false);
        var stored = CapturePolicy.DEFAULT.apply(exchange.withSequenceNumber(7));
        assertTrue(stored.quietRequest());
        assertFalse(stored.quietResponse());
        assertNotNull(stored.originalRequest());
        assertEquals(7, stored.sequenceNumber());
    }
}

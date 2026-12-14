package io.frankheat.gingersnap;

import org.junit.Test;
import java.net.URI;
import java.util.*;
import java.io.*;
import java.util.concurrent.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.MatchReplace.*;
import static io.frankheat.gingersnap.MatchReplaceTest.*;

public class MatchReplaceStreamTest {
    static class Sink implements HttpTransport.ResponseStream {
        volatile Response head;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        boolean last;

        public boolean started() {
            return head != null;
        }

        public CompletableFuture<Void> start(Response h) {
            head = h;
            return CompletableFuture.completedFuture(null);
        }

        public CompletableFuture<Void> content(byte[] b, List<Header> t, boolean end) {
            bytes.write(b, 0, b.length);
            last = end;
            return CompletableFuture.completedFuture(null);
        }
    }

    @Test
    public void replacementAcrossChunksIsDeliveredAndCapturedOnce() throws Exception {
        Sink sink = new Sink();
        try (var stream =
                new MatchReplaceStream(
                        rules(
                                rule(
                                        Operation.REPLACE,
                                        Location.BODY,
                                        Field.VALUE,
                                        "",
                                        "abc",
                                        "replaced")),
                        URI.create("http://example.com"),
                        sink)) {
            Response original = response("abc");
            stream.start(new Response(200, "OK", original.headers(), new byte[0])).get();
            assertNull(sink.head);
            stream.content("a".getBytes(), List.of(), false).get();
            assertNull(sink.head);
            stream.content("bc".getBytes(), List.of(), true).get();
            assertEquals("replaced", sink.bytes.toString("UTF-8"));
            assertTrue(sink.last);
            assertEquals("replaced", new String(stream.finish(original).value().body(), "UTF-8"));
        }
    }

    @Test
    public void emptyReplacementDoesNotRestoreOriginalBody() throws Exception {
        Sink sink = new Sink();
        Response original = response("abc");
        try (var stream =
                new MatchReplaceStream(
                        rules(rule(Operation.REPLACE, Location.BODY, Field.VALUE, "", "abc", "")),
                        URI.create("http://example.com"),
                        sink)) {
            stream.start(new Response(200, "OK", original.headers(), new byte[0])).get();
            stream.content(original.body(), List.of(), true).get();
            assertEquals(0, sink.bytes.size());
            assertEquals(0, stream.finish(original).value().body().length);
        }
    }

    @Test
    public void overflowForwardsEveryByteAndStillAppliesHeaders() throws Exception {
        Sink sink = new Sink();
        var rules =
                rules(
                        rule(Operation.REPLACE, Location.BODY, Field.VALUE, "", "a", "b"),
                        rule(
                                Operation.SET_HEADER,
                                Location.HEADERS,
                                Field.VALUE,
                                "X-Test",
                                "",
                                "ok"));
        byte[] bytes = new byte[LIMIT + 23];
        Arrays.fill(bytes, (byte) 'a');
        Response original =
                new Response(200, "OK", List.of(new Header("Content-Type", "text/plain")), bytes);
        try (var stream = new MatchReplaceStream(rules, URI.create("http://example.com"), sink)) {
            stream.start(new Response(200, "OK", original.headers(), new byte[0])).get();
            stream.content(Arrays.copyOf(bytes, 100), List.of(), false).get();
            stream.content(Arrays.copyOfRange(bytes, 100, bytes.length), List.of(), true).get();
            assertArrayEquals(bytes, sink.bytes.toByteArray());
            var result = stream.finish(original);
            assertArrayEquals(bytes, result.value().body());
            assertEquals("ok", header(sink.head.headers(), "X-Test"));
            assertTrue(result.note().contains("skipped"));
        }
    }

    @Test
    public void eventStreamsNeverWaitForEndOfBody() throws Exception {
        Sink sink = new Sink();
        try (var stream =
                new MatchReplaceStream(
                        rules(rule(Operation.REPLACE, Location.BODY, Field.VALUE, "", "a", "b")),
                        URI.create("http://example.com"),
                        sink)) {
            Response head =
                    new Response(
                            200,
                            "OK",
                            List.of(new Header("Content-Type", "text/event-stream")),
                            new byte[0]);
            stream.start(head).get();
            assertNotNull(sink.head);
            stream.content("data: a\n\n".getBytes(), List.of(), false).get();
            assertEquals("data: a\n\n", sink.bytes.toString("UTF-8"));
        }
    }

    @Test
    public void unknownContinuousStreamFlushesOnDeadlineWithoutReorderingWrites() throws Exception {
        CompletableFuture<Void> opening = new CompletableFuture<>();
        Sink sink =
                new Sink() {
                    public CompletableFuture<Void> start(Response head) {
                        super.start(head);
                        return opening;
                    }
                };
        try (var stream =
                new MatchReplaceStream(
                        rules(rule(Operation.REPLACE, Location.BODY, Field.VALUE, "", "a", "b")),
                        URI.create("http://example.com"),
                        sink)) {
            stream.start(new Response(200, "OK", List.of(), new byte[0])).get();
            stream.content("prefix".getBytes(), List.of(), false).get();
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (sink.head == null && System.nanoTime() < end) Thread.sleep(10);
            assertNotNull(sink.head);
            CompletableFuture<Void> last = stream.content("tail".getBytes(), List.of(), true);
            assertEquals(0, sink.bytes.size());
            opening.complete(null);
            last.get(3, TimeUnit.SECONDS);
            assertEquals("prefixtail", sink.bytes.toString("UTF-8"));
        }
    }

    @Test
    public void bufferBudgetFallsBackAndReturnsAfterCancellation() throws Exception {
        List<MatchReplaceStream> active = new ArrayList<>();
        var rules = rules(rule(Operation.REPLACE, Location.BODY, Field.VALUE, "", "a", "b"));
        Response head = new Response(200, "OK", List.of(), new byte[0]);
        try {
            for (int i = 0; i < 8; i++) {
                var s = new MatchReplaceStream(rules, URI.create("http://example.com"), new Sink());
                active.add(s);
                s.start(head).get();
            }
            Sink exhausted = new Sink();
            try (var ninth =
                    new MatchReplaceStream(rules, URI.create("http://example.com"), exhausted)) {
                ninth.start(head).get();
                assertNotNull(exhausted.head);
            }
            active.forEach(MatchReplaceStream::close);
            Sink recovered = new Sink();
            try (var stream =
                    new MatchReplaceStream(rules, URI.create("http://example.com"), recovered)) {
                stream.start(head).get();
                assertNull(recovered.head);
            }
        } finally {
            active.forEach(MatchReplaceStream::close);
        }
    }
}

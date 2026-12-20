package io.frankheat.gingersnap;

import org.junit.Test;
import java.io.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.IntruderSpec.*;
import static io.frankheat.gingersnap.HttpCodec.*;

public class IntruderPlanTest {
    @Test
    public void sessionPreviewUsesTheEditedPathAndOmitsQueryAndBody() {
        assertEquals(
                "POST api.example:8443/users/42",
                IntruderSpec.preview(
                        "https://api.example:8443/old",
                        "POST /users/§42§?token=hidden HTTP/1.1\r\nHost: elsewhere\r\n\r\nprivate"));
        assertNull(IntruderSpec.preview("https://api.example/", "GET "));
    }

    private Payload list(String text) {
        var p = Payload.defaults();
        return new Payload(
                Kind.LIST,
                text,
                "",
                p.start(),
                p.end(),
                p.step(),
                p.digits(),
                p.count(),
                List.of());
    }

    private IntruderSpec spec(Strategy strategy, List<Payload> payloads) {
        return new IntruderSpec(
                "https://example.test/",
                "POST /?x=§original-x§&y=§original-y§ HTTP/1.1\nHost: example.test\n\n",
                null,
                strategy,
                payloads,
                List.of(),
                2,
                0,
                false);
    }

    private IntruderPlan plan(Strategy strategy, Payload... payloads) throws Exception {
        return new IntruderPlan(
                spec(strategy, List.of(payloads)),
                id -> {
                    throw new IOException("Not a file");
                });
    }

    @Test
    public void allAndSequentialMatchCaidoOrderingAndPreserveOtherValues() throws Exception {
        try (var all = plan(Strategy.ALL, list("a\nb"))) {
            assertEquals(2, all.total);
            assertTrue(all.candidate(0).raw().contains("x=a&y=a"));
            assertTrue(all.candidate(1).raw().contains("x=b&y=b"));
        }
        try (var sequential = plan(Strategy.SEQUENTIAL, list("a\nb"))) {
            assertEquals(4, sequential.total);
            assertTrue(sequential.candidate(0).raw().contains("x=a&y=original-y"));
            assertTrue(sequential.candidate(1).raw().contains("x=original-x&y=a"));
            assertTrue(sequential.candidate(2).raw().contains("x=b&y=original-y"));
        }
    }

    @Test
    public void parallelRequiresEqualLengthsAndMatrixIndexesEveryCombinationLazily()
            throws Exception {
        try (var parallel = plan(Strategy.PARALLEL, list("a\nb"), list("1\n2"))) {
            assertEquals(2, parallel.total);
            assertTrue(parallel.candidate(1).raw().contains("x=b&y=2"));
        }
        assertThrows(
                IllegalArgumentException.class,
                () -> plan(Strategy.PARALLEL, list("a"), list("1\n2")));
        try (var matrix = plan(Strategy.MATRIX, list("a\nb"), list("1\n2\n3"))) {
            assertEquals(6, matrix.total);
            assertTrue(matrix.candidate(0).raw().contains("x=a&y=1"));
            assertTrue(matrix.candidate(2).raw().contains("x=a&y=3"));
            assertTrue(matrix.candidate(3).raw().contains("x=b&y=1"));
            assertTrue(matrix.candidate(5).raw().contains("x=b&y=3"));
        }
    }

    @Test
    public void numbersSupportDecimalsDescendingRangesZeroPaddingAndHugeLazyCounts()
            throws Exception {
        var number = new Payload(Kind.NUMBERS, "", "", "-2", "2", "0.5", 3, 0, List.of());
        try (var values = IntruderPlan.values(number, id -> null)) {
            assertEquals(9, values.size());
            assertEquals("-002", values.get(0));
            assertEquals("-001.5", values.get(1));
            assertEquals("002", values.get(8));
        }
        var descending = new Payload(Kind.NUMBERS, "", "", "10", "1", "-3", 1, 0, List.of());
        try (var values = IntruderPlan.values(descending, id -> null)) {
            assertEquals(4, values.size());
            assertEquals("1", values.get(3));
        }
        var huge = new Payload(Kind.NUMBERS, "", "", "0", "999999999", "1", 1, 0, List.of());
        try (var matrix = plan(Strategy.MATRIX, huge, huge)) {
            assertEquals(1_000_000_000_000_000_000L, matrix.total);
            assertTrue(matrix.candidate(matrix.total - 1).raw().contains("999999999&y=999999999"));
        }
    }

    @Test
    public void nullRepeatsWithoutChangingPositionsOrNeedingOne() throws Exception {
        var payload = new Payload(Kind.NULL, "", "", "1", "1", "1", 1, 12, List.of());
        try (var marked = plan(Strategy.ALL, payload)) {
            assertEquals(12, marked.total);
            assertTrue(marked.candidate(0).raw().contains("x=original-x&y=original-y"));
        }
        IntruderSpec plain =
                spec(Strategy.ALL, List.of(payload))
                        .draft("https://example.test/", "GET / HTTP/2\nHost: example.test\n\n");
        try (var plan = new IntruderPlan(plain, id -> null)) {
            assertEquals(12, plan.total);
            assertEquals(Protocol.HTTP_2, plan.request(plan.candidate(5)).protocol());
        }
    }

    @Test
    public void processorsAreOrderedAndUtf8UrlEncodingIsConfigurable() {
        assertEquals(
                "x a%20%C3%A8!",
                new Payload(
                                Kind.LIST,
                                "",
                                "",
                                "1",
                                "1",
                                "1",
                                1,
                                1,
                                List.of(
                                        new Processor(Operation.URL_ENCODE, " ", true),
                                        new Processor(Operation.PREFIX, "x ", false),
                                        new Processor(Operation.SUFFIX, "!", false)))
                        .process("a è"));
        assertEquals("è%20x", new Processor(Operation.URL_ENCODE, " ", false).apply("è x"));
        assertEquals("hello", new Processor(Operation.BASE64_DECODE, "", false).apply("aGVsbG8="));
    }

    @Test
    public void binaryOriginalBodiesSurviveHeaderPositionsAndContentLengthNormalizesOnWire()
            throws Exception {
        Request original =
                new Request(
                        "POST",
                        java.net.URI.create("http://example.test/"),
                        List.of(new Header("X-ID", "original")),
                        new byte[] {0, 1, 2, (byte) 255});
        IntruderSpec base = IntruderSpec.from(original);
        IntruderSpec marked =
                base.draft(
                                base.url(),
                                base.template().replace("X-ID: original", "X-ID: §original§"))
                        .payload(0, list("next"));
        try (var plan = new IntruderPlan(marked, id -> null)) {
            Request request = plan.request(plan.candidate(0));
            assertArrayEquals(original.body(), request.body());
            assertEquals("next", header(request.headers(), "X-ID"));
        }
    }

    @Test
    public void invalidMarkersRangesAndCountsAreRejectedBeforeStarting() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> IntruderPlan.positions("§oops"));
        assertThrows(IllegalArgumentException.class, () -> plan(Strategy.ALL, list("")));
        var bad = new Payload(Kind.NUMBERS, "", "", "1", "5", "0", 1, 1, List.of());
        assertThrows(IllegalArgumentException.class, () -> plan(Strategy.ALL, bad));
    }

    @Test
    public void wordlistFilesUseUtf8OffsetsAndPreserveRealBlankLines() throws Exception {
        File file = File.createTempFile("intruder-words", "txt");
        try {
            Files.write(
                    file.toPath(), "\uFEFFone\r\n東京\n\nlast\n".getBytes(StandardCharsets.UTF_8));
            try (var words = new IntruderWordlist(file)) {
                assertEquals(4, words.size());
                assertEquals("last", words.get(3));
                assertEquals("東京", words.get(1));
                assertEquals("", words.get(2));
                assertEquals("one", words.get(0));
            }
        } finally {
            file.delete();
        }
    }

    @Test
    public void extractorsSupportGroupsTransformsAndBoundedBacktracking() {
        var extractor = new Extractor("Token", "token=(\\w+)", 1, true, true, Operation.UPPERCASE);
        assertEquals("ABC", IntruderExtractor.test(extractor, "TOKEN=abc"));
        assertEquals("", IntruderExtractor.test(extractor, "none"));
        assertThrows(
                IllegalArgumentException.class,
                () -> IntruderExtractor.validate(new Extractor("x", "(x)", 2, true, false, null)));
        long start = System.nanoTime();
        String result =
                IntruderExtractor.test(
                        new Extractor("slow", "^(a+)+$", 0, true, false, null),
                        "a".repeat(20000) + "!");
        assertTrue(result.isEmpty() || result.equals("[Regex timed out]"));
        assertTrue((System.nanoTime() - start) / 1_000_000 < 2000);
    }
}

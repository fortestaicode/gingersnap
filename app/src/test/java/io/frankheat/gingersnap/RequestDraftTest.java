package io.frankheat.gingersnap;

import org.junit.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static org.junit.Assert.*;

public class RequestDraftTest {
    private Request request(String body, List<Header> extra) throws IOException {
        var headers =
                new ArrayList<>(
                        List.of(
                                new Header("Host", "example.com"),
                                new Header("Content-Type", "application/json")));
        headers.addAll(extra);
        return new Request(
                "POST",
                uri("https://example.com/"),
                headers,
                body.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void viewingAndChangingOnlyHeadersKeepsOriginalBodyWhitespaceAndTrailers()
            throws Exception {
        var original =
                request("{\"a\":1,  \"b\": 2}", List.of())
                        .withTrailers(List.of(new Header("x-end", "yes")));
        String pretty = RequestDraft.display(original, HttpMessageDocument.Mode.PRETTY);
        assertTrue(pretty.contains("\n  \"a\": 1"));
        assertSame(
                original,
                RequestDraft.resolve(
                        original,
                        original.uri().toString(),
                        pretty,
                        HttpMessageDocument.Mode.PRETTY));
        Request edited =
                RequestDraft.resolve(
                        original,
                        original.uri().toString(),
                        pretty.replace("Host: example.com", "X-Test: yes\r\nHost: example.com"),
                        HttpMessageDocument.Mode.PRETTY);
        assertArrayEquals(original.body(), edited.body());
        assertEquals(original.trailers(), edited.trailers());
    }

    @Test
    public void prettyEditsAreRetainedAndRawDoesNotAddFormatting() throws Exception {
        var original = request("{\"a\":1}", List.of());
        String pretty = RequestDraft.display(original, HttpMessageDocument.Mode.PRETTY);
        var edited =
                RequestDraft.resolve(
                        original,
                        original.uri().toString(),
                        pretty.replace("\"a\": 1", "\"a\": 5"),
                        HttpMessageDocument.Mode.PRETTY);
        assertTrue(new String(edited.body(), StandardCharsets.UTF_8).contains("\"a\": 5"));
        assertSame(
                edited,
                RequestDraft.resolve(
                        edited,
                        edited.uri().toString(),
                        RequestDraft.display(edited, HttpMessageDocument.Mode.RAW),
                        HttpMessageDocument.Mode.RAW));
    }

    @Test
    public void compressedBodiesArePreservedUntilEditedThenReencoded() throws Exception {
        for (String encoding : List.of("gzip", "deflate")) {
            var bytes = new ByteArrayOutputStream();
            try (OutputStream out =
                    encoding.equals("gzip")
                            ? new GZIPOutputStream(bytes)
                            : new DeflaterOutputStream(bytes)) {
                out.write("{\"a\":1}".getBytes(StandardCharsets.UTF_8));
            }
            var original =
                    new Request(
                            "POST",
                            uri("https://example.com/"),
                            List.of(
                                    new Header("Content-Type", "application/json"),
                                    new Header("Content-Encoding", encoding)),
                            bytes.toByteArray());
            String pretty = RequestDraft.display(original, HttpMessageDocument.Mode.PRETTY);
            assertTrue(RequestDraft.bodyEditable(original));
            assertSame(
                    original,
                    RequestDraft.resolve(
                            original,
                            original.uri().toString(),
                            pretty,
                            HttpMessageDocument.Mode.PRETTY));
            var edited =
                    RequestDraft.resolve(
                            original,
                            original.uri().toString(),
                            pretty.replace("\"a\": 1", "\"a\": 5"),
                            HttpMessageDocument.Mode.PRETTY);
            assertEquals(encoding, header(edited.headers(), "Content-Encoding"));
            assertTrue(
                    new String(
                                    BodyContent.decode(edited.body(), edited.headers(), MAX_BODY),
                                    StandardCharsets.UTF_8)
                            .contains("\"a\": 5"));
        }
    }

    @Test
    public void binaryAndLargeBodiesKeepExactBytesWhenHeadersAreEdited() throws Exception {
        for (byte[] body :
                List.of(
                        new byte[] {0, (byte) 255, 1},
                        "x".repeat(RequestDraft.EDIT_LIMIT + 1).getBytes(StandardCharsets.UTF_8))) {
            var original =
                    new Request(
                            "POST",
                            uri("https://example.com/"),
                            List.of(new Header("Content-Type", "application/octet-stream")),
                            body);
            assertFalse(RequestDraft.bodyEditable(original));
            String display = RequestDraft.display(original, HttpMessageDocument.Mode.RAW);
            var edited =
                    RequestDraft.resolve(
                            original,
                            original.uri().toString(),
                            display.replace("POST", "PUT"),
                            HttpMessageDocument.Mode.RAW);
            assertEquals("PUT", edited.method());
            assertArrayEquals(body, edited.body());
        }
    }

    @Test
    public void declaredCharsetIsUsedForEditedText() throws Exception {
        var original =
                new Request(
                        "POST",
                        uri("https://example.com/"),
                        List.of(new Header("Content-Type", "text/plain; charset=ISO-8859-1")),
                        "café".getBytes(StandardCharsets.ISO_8859_1));
        String display = RequestDraft.display(original, HttpMessageDocument.Mode.RAW);
        var edited =
                RequestDraft.resolve(
                        original,
                        original.uri().toString(),
                        display.replace("café", "déjà"),
                        HttpMessageDocument.Mode.RAW);
        assertArrayEquals("déjà".getBytes(StandardCharsets.ISO_8859_1), edited.body());
    }
}

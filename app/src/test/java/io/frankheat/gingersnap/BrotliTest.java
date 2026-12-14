package io.frankheat.gingersnap;

import org.junit.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.GZIPOutputStream;
import static io.frankheat.gingersnap.HttpCodec.*;
import static org.junit.Assert.*;

public class BrotliTest {
    private final List<Header> headers =
            List.of(new Header("Content-Type", "text/css"), new Header("Content-Encoding", "br"));

    @Test
    public void decodedPrettyRawPreviewAndSearchUseTextWhileHexKeepsCapturedBytes()
            throws Exception {
        byte[] bytes = BrotliFixture.css(), copy = bytes.clone();
        Response response = new Response(200, "OK", headers, bytes);
        assertEquals(
                BrotliFixture.CSS,
                new String(BodyContent.decode(bytes, headers, MAX_BODY), StandardCharsets.UTF_8));
        for (HttpMessageDocument.Mode mode :
                List.of(HttpMessageDocument.Mode.PRETTY, HttpMessageDocument.Mode.RAW)) {
            String text = HttpMessageDocument.response(response, mode).allText();
            assertTrue(text.contains("font-family: sans-serif"));
            assertFalse(text.contains("Content decoding unavailable"));
            assertTrue(text.contains("Content-Encoding: br"));
        }
        assertTrue(response.preview().contains("font-family: sans-serif"));
        assertArrayEquals(copy, bytes);
        ByteArrayOutputStream wire = new ByteArrayOutputStream();
        wire.write(
                ("HTTP/1.1 200 OK\r\n" + headerText(headers).replace("\n", "\r\n") + "\r\n")
                        .getBytes(StandardCharsets.ISO_8859_1));
        wire.write(bytes);
        assertEquals(
                BodyContent.hex(wire.toByteArray(), 0, 1024),
                HttpMessageDocument.response(response, HttpMessageDocument.Mode.HEX).chunk(0));
        assertTrue(
                HistorySearch.part(
                                new ProxyEngine.Exchange(
                                        "fixture",
                                        0,
                                        "Browser",
                                        new Request(
                                                "GET",
                                                uri("https://example.com/"),
                                                List.of(),
                                                new byte[0]),
                                        response,
                                        "Completed",
                                        0,
                                        ""),
                                3)
                        .contains("font-family: sans-serif"));
    }

    @Test
    public void corruptedTruncatedAndOversizedBodiesFailWithoutChangingCapturedBytes()
            throws Exception {
        byte[] bytes = BrotliFixture.css(), copy = bytes.clone();
        for (byte[] bad : List.of(new byte[] {0, (byte) 255}, Arrays.copyOf(bytes, 5)))
            try {
                BodyContent.decode(bad, headers, MAX_BODY);
                fail("Invalid Brotli must fail");
            } catch (IOException expected) {
            }
        try {
            BodyContent.decode(bytes, headers, BrotliFixture.CSS.length() - 1);
            fail("Decoded limit must be enforced");
        } catch (IOException expected) {
        }
        try (InputStream input = BodyContent.decodedStream(bytes, headers)) {
            assertEquals(':', input.read());
            assertEquals(
                    BrotliFixture.CSS.substring(1),
                    new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
        assertEquals(
                BrotliFixture.CSS.length(),
                BodyContent.decode(bytes, headers, BrotliFixture.CSS.length()).length);
        assertArrayEquals(copy, bytes);
        assertTrue(
                HttpMessageDocument.response(
                                new Response(200, "OK", headers, new byte[] {0, (byte) 255}),
                                HttpMessageDocument.Mode.RAW)
                        .allText()
                        .contains("Content decoding unavailable"));
    }

    @Test
    public void unmodifiedAndHeaderOnlyEditsKeepExactBrotliWhileBodyEditsNormalizeEncoding()
            throws Exception {
        for (Protocol protocol : Protocol.values()) {
            Response original =
                    new Response(
                            200,
                            "OK",
                            headers,
                            BrotliFixture.css(),
                            protocol,
                            List.of(new Header("x-end", "kept")));
            for (HttpMessageDocument.Mode mode :
                    List.of(HttpMessageDocument.Mode.PRETTY, HttpMessageDocument.Mode.RAW)) {
                String text = ResponseDraft.display(original, mode);
                assertTrue(ResponseDraft.bodyEditable(original));
                assertSame(original, ResponseDraft.resolve(original, text, mode, false));
                Response headerOnly =
                        ResponseDraft.resolve(original, text.replace("200", "202"), mode, false);
                assertArrayEquals(original.body(), headerOnly.body());
                assertEquals("br", header(headerOnly.headers(), "Content-Encoding"));
                Response edited =
                        ResponseDraft.resolve(
                                original, text.replace("color: blue", "color: red"), mode, false);
                assertEquals("", header(edited.headers(), "Content-Encoding"));
                assertEquals(
                        BrotliFixture.CSS.replace("color: blue", "color: red"),
                        new String(edited.body(), StandardCharsets.UTF_8));
                assertEquals(
                        Integer.toString(edited.body().length),
                        header(edited.headers(), "Content-Length"));
                assertEquals(original.trailers(), edited.trailers());
            }
        }
        Request request =
                new Request("POST", uri("https://example.com/"), headers, BrotliFixture.css());
        String raw = RequestDraft.display(request, HttpMessageDocument.Mode.RAW);
        assertSame(
                request,
                RequestDraft.resolve(
                        request, request.uri().toString(), raw, HttpMessageDocument.Mode.RAW));
        Request edited =
                RequestDraft.resolve(
                        request,
                        request.uri().toString(),
                        raw.replace("color: blue", "color: red"),
                        HttpMessageDocument.Mode.RAW);
        assertEquals("", header(edited.headers(), "Content-Encoding"));
        assertTrue(new String(edited.body(), StandardCharsets.UTF_8).contains("color: red"));
    }

    @Test
    public void minifiedCssLargerThan256KiBIsEditableWithoutTruncation() throws Exception {
        Response original = new Response(200, "OK", headers, BrotliFixture.largeCss());
        assertTrue(BrotliFixture.LARGE_CSS.length() > 256 * 1024);
        assertTrue(ResponseDraft.bodyEditable(original));
        String raw = ResponseDraft.display(original, HttpMessageDocument.Mode.RAW);
        assertTrue(raw.endsWith(BrotliFixture.LARGE_CSS));
        Response edited =
                ResponseDraft.resolve(
                        original, raw + "/* end edit */", HttpMessageDocument.Mode.RAW, false);
        assertEquals(
                BrotliFixture.LARGE_CSS + "/* end edit */",
                new String(edited.body(), StandardCharsets.UTF_8));
        var tooLarge =
                new Response(
                        200,
                        "OK",
                        List.of(new Header("Content-Type", "text/plain")),
                        "x".repeat(RequestDraft.EDIT_LIMIT + 1).getBytes(StandardCharsets.UTF_8));
        assertFalse(ResponseDraft.bodyEditable(tooLarge));
    }

    @Test
    public void stackedBrotliAndGzipDecodeInReverseAndRetainGzipWhenEdited() throws Exception {
        ByteArrayOutputStream wrapped = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(wrapped)) {
            gzip.write(BrotliFixture.css());
        }
        for (var entry :
                Map.of("gzip, br", BrotliFixture.gzipBr(), "br, gzip", wrapped.toByteArray())
                        .entrySet()) {
            var stacked =
                    List.of(
                            new Header("Content-Type", "text/css"),
                            new Header("Content-Encoding", entry.getKey()));
            assertEquals(
                    BrotliFixture.CSS,
                    new String(
                            BodyContent.decode(entry.getValue(), stacked, MAX_BODY),
                            StandardCharsets.UTF_8));
            Response original = new Response(200, "OK", stacked, entry.getValue());
            String raw = ResponseDraft.display(original, HttpMessageDocument.Mode.RAW);
            Response edited =
                    ResponseDraft.resolve(
                            original,
                            raw.replace("color: blue", "color: red"),
                            HttpMessageDocument.Mode.RAW,
                            false);
            assertEquals("gzip", header(edited.headers(), "Content-Encoding"));
            assertEquals(
                    BrotliFixture.CSS.replace("color: blue", "color: red"),
                    new String(
                            BodyContent.decode(edited.body(), edited.headers(), MAX_BODY),
                            StandardCharsets.UTF_8));
        }
    }
}

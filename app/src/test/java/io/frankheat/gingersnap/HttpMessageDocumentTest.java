package io.frankheat.gingersnap;

import org.junit.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.GZIPOutputStream;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.HttpMessageDocument.*;
import static org.junit.Assert.*;

public class HttpMessageDocumentTest {
    private String full(HttpMessageDocument doc) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < doc.count(); i++) out.append(doc.chunk(i));
        return out.toString();
    }

    @Test
    public void binaryFileIsInlineBelowHeadersInPrettyAndRaw() {
        byte[] bytes = {31, (byte) 139, 8, 0, (byte) 255, 65};
        var response =
                new Response(
                        200,
                        "OK",
                        List.of(new Header("Content-Type", "application/x-gzip")),
                        bytes);
        String pretty = full(response(response, Mode.PRETTY)),
                raw = full(response(response, Mode.RAW));
        assertEquals(raw, pretty);
        assertTrue(raw.startsWith("HTTP/1.1 200 OK\r\nContent-Type: application/x-gzip\r\n\r\n"));
        assertTrue(raw.endsWith("····ÿA"));
        assertFalse(raw.contains("preview"));
        assertTrue(full(response(response, Mode.HEX)).contains("48 54 54 50 2F 31 2E 31"));
        assertArrayEquals(new byte[] {31, (byte) 139, 8, 0, (byte) 255, 65}, bytes);
    }

    @Test
    public void entireLargeDownloadRemainsAccessibleAndHexEndsWithCapturedBytes() {
        byte[] bytes = new byte[3023114];
        new Random(7).nextBytes(bytes);
        bytes[bytes.length - 1] = (byte) 255;
        var response = new Response(200, "OK", List.of(), bytes);
        String raw = full(response(response, Mode.RAW));
        assertEquals(
                HttpMessageDocument.readable(bytes, List.of()),
                raw.substring(raw.indexOf("\r\n\r\n") + 4));
        var hex = response(response, Mode.HEX);
        assertTrue(hex.count() > 2900);
        String last = hex.chunk(hex.count() - 1);
        assertTrue(last.contains("FF"));
        assertFalse(last.contains("limited"));
    }

    @Test
    public void prettyJsonPreservesEscapedStringsAndNumbersWhileRawIsUnchanged() {
        String json = "{\"text\":\"a \\\" b\",\"n\":1.2300,\"list\":[true,{},[]]}";
        var response =
                new Response(
                        200,
                        "OK",
                        List.of(new Header("Content-Type", "application/json")),
                        json.getBytes(StandardCharsets.UTF_8));
        String pretty = full(response(response, Mode.PRETTY));
        assertTrue(pretty.contains("\n  \"text\": \"a \\\" b\""));
        assertTrue(pretty.contains("1.2300"));
        assertTrue(full(response(response, Mode.RAW)).endsWith(json));
    }

    @Test
    public void contentEncodingDecodedInBothTextModesWithoutChangingCapturedBytes()
            throws Exception {
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(compressed)) {
            gzip.write("decoded-body".getBytes());
        }
        var response =
                new Response(
                        200,
                        "OK",
                        List.of(new Header("Content-Encoding", "gzip")),
                        compressed.toByteArray());
        assertTrue(full(response(response, Mode.PRETTY)).endsWith("decoded-body"));
        assertTrue(full(response(response, Mode.RAW)).endsWith("decoded-body"));
        assertArrayEquals(compressed.toByteArray(), response.body());
    }

    @Test
    public void
            compressedHtmlRawPreservesSourceAndHeadersWhilePrettyFormatsAndHexKeepsOriginalBytes()
                    throws Exception {
        String source = "<html><body>\n\t<div><p>one</p><p>two</p></div>\n</body></html>";
        byte[] plain = source.getBytes(StandardCharsets.UTF_8);
        for (String encoding : List.of("gzip", "deflate")) {
            ByteArrayOutputStream compressed = new ByteArrayOutputStream();
            try (OutputStream zip =
                    encoding.equals("gzip")
                            ? new GZIPOutputStream(compressed)
                            : new java.util.zip.DeflaterOutputStream(compressed)) {
                zip.write(plain);
            }
            byte[] captured = compressed.toByteArray();
            var headers =
                    List.of(
                            new Header("Content-Type", "text/html"),
                            new Header("Content-Encoding", encoding),
                            new Header("Content-Length", Integer.toString(captured.length)));
            var response = new Response(200, "OK", headers, captured);
            String raw = full(response(response, Mode.RAW));
            assertTrue(raw.endsWith(source));
            assertTrue(raw.contains("Content-Encoding: " + encoding + "\r\n"));
            assertTrue(raw.contains("Content-Length: " + captured.length + "\r\n"));
            assertNotEquals(raw, full(response(response, Mode.PRETTY)));
            byte[] prefix =
                    ("HTTP/1.1 200 OK\r\n" + headerText(headers).replace("\n", "\r\n") + "\r\n")
                            .getBytes(StandardCharsets.ISO_8859_1);
            byte[] expected = new byte[prefix.length + captured.length];
            System.arraycopy(prefix, 0, expected, 0, prefix.length);
            System.arraycopy(captured, 0, expected, prefix.length, captured.length);
            assertEquals(
                    BodyContent.hex(expected, 0, expected.length),
                    full(response(response, Mode.HEX)));
            assertArrayEquals(captured, response.body());
        }
    }

    @Test
    public void gzipArchiveWithoutContentEncodingRemainsBinaryInRawAndPretty() throws Exception {
        ByteArrayOutputStream archive = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(archive)) {
            gzip.write("file content".getBytes(StandardCharsets.UTF_8));
        }
        byte[] bytes = archive.toByteArray();
        var response =
                new Response(
                        200, "OK", List.of(new Header("Content-Type", "application/gzip")), bytes);
        assertEquals(full(response(response, Mode.RAW)), full(response(response, Mode.PRETTY)));
        assertFalse(full(response(response, Mode.RAW)).endsWith("file content"));
        assertArrayEquals(bytes, response.body());
    }

    @Test
    public void compressedRequestRawDecodesWithoutPrettifyingTheJson() throws Exception {
        String json = "{\"x\":1,  \"y\":2}";
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(compressed)) {
            gzip.write(json.getBytes(StandardCharsets.UTF_8));
        }
        var request =
                new Request(
                        "POST",
                        uri("https://example.org/"),
                        List.of(
                                new Header("Content-Type", "application/json"),
                                new Header("Content-Encoding", "gzip")),
                        compressed.toByteArray());
        assertTrue(full(request(request, Mode.RAW)).endsWith(json));
        assertTrue(full(request(request, Mode.PRETTY)).contains("\n  \"x\": 1"));
        assertArrayEquals(compressed.toByteArray(), request.body());
    }

    @Test
    public void malformedJsonRemainsUntouchedInPretty() {
        for (String value :
                List.of(
                        "{\"n\":1 2}",
                        "{\"n\":1,}",
                        "{unquoted:1}",
                        "{\"n\":01}",
                        "{\"n\":1e}",
                        "{\"n\":1}garbage"))
            assertEquals(value, HttpMessageDocument.prettyJson(value));
    }

    @Test
    public void markupFormattingChangesOnlyPrettyWhileCapturedDataAndHexStayExact() {
        for (String type :
                List.of("text/html; charset=utf-8", "application/xml", "image/svg+xml")) {
            String source =
                    type.startsWith("text/html")
                            ? "<div><p>one</p><p>two</p></div>"
                            : "<root><child>one</child><child>two</child></root>";
            byte[] original = source.getBytes(StandardCharsets.UTF_8);
            var response =
                    new Response(200, "OK", List.of(new Header("Content-Type", type)), original);
            assertTrue(full(response(response, Mode.PRETTY)).contains("\n  <"));
            assertTrue(full(response(response, Mode.RAW)).endsWith(source));
            assertArrayEquals(original, response.body());
            byte[] expected =
                    ("HTTP/1.1 200 OK\r\nContent-Type: " + type + "\r\n\r\n" + source)
                            .getBytes(StandardCharsets.UTF_8);
            assertEquals(
                    BodyContent.hex(expected, 0, expected.length),
                    full(response(response, Mode.HEX)));
        }
    }

    @Test
    public void unsupportedContentAndMislabelledBinaryDoNotGetFormatted() {
        for (String type :
                List.of("text/plain", "application/octet-stream", "application/notjson")) {
            var response =
                    new Response(
                            200,
                            "OK",
                            List.of(new Header("Content-Type", type)),
                            "{\"x\":1}".getBytes(StandardCharsets.UTF_8));
            assertEquals(full(response(response, Mode.RAW)), full(response(response, Mode.PRETTY)));
        }
        byte[] bytes = {0, 60, 97, 62, 60, 98, 47, 62, 60, 47, 97, 62};
        var binary =
                new Response(
                        200, "OK", List.of(new Header("Content-Type", "application/xml")), bytes);
        assertEquals(full(response(binary, Mode.RAW)), full(response(binary, Mode.PRETTY)));
    }

    @Test
    public void unsupportedEncodingRetainsCapturedBytesAndJsonSuffixIsSupported() {
        var unsupported =
                new Response(
                        200,
                        "OK",
                        List.of(new Header("Content-Encoding", "unknown")),
                        new byte[] {1, 2, 3});
        String pretty = full(response(unsupported, Mode.PRETTY));
        assertTrue(pretty.contains("Content decoding unavailable"));
        assertTrue(pretty.endsWith("···"));
        assertTrue(full(response(unsupported, Mode.RAW)).contains("Content decoding unavailable"));
        var encodedJson =
                new Response(
                        200,
                        "OK",
                        List.of(
                                new Header("Content-Encoding", "unknown"),
                                new Header("Content-Type", "application/json")),
                        "{\"x\":1}".getBytes(StandardCharsets.UTF_8));
        assertTrue(full(response(encodedJson, Mode.PRETTY)).endsWith("{\"x\":1}"));
        var json =
                new Response(
                        200,
                        "OK",
                        List.of(new Header("Content-Type", "application/problem+json")),
                        "{\"n\":1.2300}".getBytes(StandardCharsets.UTF_8));
        assertTrue(full(response(json, Mode.PRETTY)).contains("\n  \"n\": 1.2300"));
    }

    @Test
    public void unicodeAcrossChunkBoundaryAndTrailersRemainInMessage() {
        String body = "a".repeat(4076) + "😀" + "b".repeat(9000);
        var response =
                new Response(
                        200,
                        "OK",
                        List.of(),
                        body.getBytes(StandardCharsets.UTF_8),
                        Protocol.HTTP_1_1,
                        List.of(new Header("x-end", "kept")));
        String all = full(response(response, Mode.RAW));
        assertTrue(all.contains(body));
        assertTrue(all.endsWith("x-end: kept\r\n"));
    }

    @Test
    public void chunkLineNumbersContinueAcrossLongLinesAndSurrogateBoundaries() {
        String source =
                "X-Long: "
                        + "x".repeat(9000)
                        + "\r\n\r\n"
                        + "{\n  \"text\": \""
                        + "value ".repeat(1000)
                        + "\"\n}\n";
        var doc = HttpMessageDocument.text(source);
        int offset = 0;
        for (int n = 0; n < doc.count(); n++) {
            String before = source.substring(0, offset);
            assertEquals(1 + before.chars().filter(c -> c == '\n').count(), doc.firstLine(n));
            assertEquals(offset == 0 || source.charAt(offset - 1) == '\n', doc.startsLine(n));
            offset += doc.chunk(n).length();
        }
        assertEquals(source.length(), offset);
        assertFalse(doc.startsLine(1));
        assertEquals(1, doc.firstLine(1));
        assertEquals(6, doc.lineCount());
        String emoji = "a".repeat(4095) + "🚀\nnext";
        doc = HttpMessageDocument.text(emoji);
        assertEquals(emoji, full(doc));
        assertFalse(doc.startsLine(1));
        assertEquals(1, doc.firstLine(1));
    }

    @Test
    public void prettyNumbersUseFormattedLinesAndReadOnlyBodyContinuesAfterHeaders()
            throws Exception {
        var request =
                new Request(
                        "POST",
                        uri("https://example.test/"),
                        List.of(new Header("Content-Type", "application/json")),
                        "{\"a\":1,\"b\":2}".getBytes(StandardCharsets.UTF_8));
        var raw = request(request, Mode.RAW);
        var pretty = request(request, Mode.PRETTY);
        assertEquals(4, raw.lineCount());
        assertEquals(7, pretty.lineCount());
        assertEquals(4, HttpMessageDocument.requestBody(request, Mode.RAW).firstLine(0));
    }
}

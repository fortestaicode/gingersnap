package io.frankheat.gingersnap;

import org.junit.Test;
import java.io.*;
import java.nio.charset.*;
import java.util.*;
import java.util.zip.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;

public class BodyContentTest {
    @Test
    public void hexShowsEveryByteIncludingNullAndNonAsciiWithAbsoluteOffsets() {
        byte[] bytes = new byte[5000];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) i;
        String first = BodyContent.hex(bytes, 0, 16);
        assertTrue(first.contains("00000000  00 01 02 03 04 05 06 07  | ........"));
        assertTrue(BodyContent.hex(bytes, 4096, 8).startsWith("00001000  00 01 02 03"));
        String last = BodyContent.hex(bytes, 4096, 4096);
        assertTrue(last.contains("00001380"));
        assertTrue(last.contains("80 81 82 83 84 85 86 87"));
    }

    @Test
    public void declaredCharsetAndOctetStreamTextAreUsable() {
        var headers = List.of(new Header("Content-Type", "text/plain; charset=\"ISO-8859-1\""));
        assertEquals(StandardCharsets.ISO_8859_1, BodyContent.charset(headers));
        assertEquals("café", BodyContent.preview(new byte[] {99, 97, 102, (byte) 233}, headers));
        assertEquals(
                "download",
                new Response(
                                200,
                                "OK",
                                List.of(new Header("Content-Type", "application/octet-stream")),
                                "download".getBytes())
                        .preview()
                        .split("\n\n", 2)[1]);
    }

    @Test
    public void binaryAndUnknownEncodingShowActualBytes() {
        var response =
                new Response(
                        200,
                        "OK",
                        List.of(new Header("Content-Type", "application/pdf")),
                        new byte[] {0, 1, 37, 80, 68, 70});
        assertTrue(response.preview().contains("··%PDF"));
        assertTrue(
                new Response(
                                200,
                                "OK",
                                List.of(new Header("Content-Encoding", "br")),
                                new byte[] {0, (byte) 255})
                        .preview()
                        .contains("·ÿ"));
        assertTrue(
                new Response(
                                200,
                                "OK",
                                List.of(new Header("Content-Encoding", "gzip")),
                                new byte[] {0, (byte) 255})
                        .preview()
                        .contains("·ÿ"));
    }

    @Test
    public void deflateAndStackedEncodingsDecodeInReverseOrder() throws Exception {
        byte[] original = {0, 1, 2, (byte) 255, 65};
        ByteArrayOutputStream gzip = new ByteArrayOutputStream();
        try (var out = new GZIPOutputStream(gzip)) {
            out.write(original);
        }
        ByteArrayOutputStream packed = new ByteArrayOutputStream();
        try (var out = new DeflaterOutputStream(packed)) {
            out.write(gzip.toByteArray());
        }
        assertArrayEquals(
                original,
                BodyContent.decode(
                        packed.toByteArray(),
                        List.of(new Header("Content-Encoding", "gzip, deflate")),
                        100));
        ByteArrayOutputStream deflated = new ByteArrayOutputStream();
        try (var out = new DeflaterOutputStream(deflated)) {
            out.write(original);
        }
        assertArrayEquals(
                original,
                BodyContent.decode(
                        deflated.toByteArray(),
                        List.of(new Header("Content-Encoding", "deflate")),
                        100));
    }

    @Test
    public void decodingIsBoundedAndCapturedBytesAreUnchanged() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(out)) {
            gzip.write("hello".getBytes());
        }
        byte[] captured = out.toByteArray(), copy = captured.clone();
        var headers = List.of(new Header("Content-Encoding", "gzip"));
        assertEquals("hello", new String(BodyContent.decode(captured, headers, 5)));
        assertArrayEquals(copy, captured);
        try {
            BodyContent.decode(captured, headers, 4);
            fail();
        } catch (IOException expected) {
        }
        assertEquals("", BodyContent.hex(new byte[0], 0, 4096));
    }

    @Test
    public void readOnlyReasonsDistinguishSizeTextEncodingAndDamagedData() throws Exception {
        byte[] large = "x".repeat(RequestDraft.EDIT_LIMIT + 1).getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream packed = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(packed)) {
            gzip.write(large);
        }
        assertEquals(
                RequestDraft.BodyRestriction.TOO_LARGE,
                RequestDraft.bodyAccess(
                                packed.toByteArray(),
                                List.of(new Header("Content-Encoding", "gzip")))
                        .restriction());
        var binary = RequestDraft.bodyAccess(new byte[] {0, (byte) 255}, List.of());
        assertEquals(RequestDraft.BodyRestriction.NON_TEXT, binary.restriction());
        assertEquals("UTF-8", binary.detail());
        var unsupported =
                RequestDraft.bodyAccess(
                        new byte[] {1, 2}, List.of(new Header("Content-Encoding", "zstd")));
        assertEquals(RequestDraft.BodyRestriction.UNSUPPORTED_ENCODING, unsupported.restriction());
        assertEquals("zstd", unsupported.detail());
        var damaged =
                RequestDraft.bodyAccess(
                        new byte[] {1, 2}, List.of(new Header("Content-Encoding", "gzip")));
        assertEquals(RequestDraft.BodyRestriction.DECODING_FAILED, damaged.restriction());
        assertEquals("gzip", damaged.detail());
        assertTrue(
                RequestDraft.bodyAccess("hello".getBytes(StandardCharsets.UTF_8), List.of())
                        .editable());
        assertTrue(
                RequestDraft.bodyAccess(
                                BrotliFixture.css(), List.of(new Header("Content-Encoding", "br")))
                        .editable());
    }

    @Test
    public void readerExplainsTheSpecificContentDecodingFailure() {
        for (String encoding : List.of("zstd", "gzip")) {
            String text =
                    HttpMessageDocument.response(
                                    new Response(
                                            200,
                                            "OK",
                                            List.of(new Header("Content-Encoding", encoding)),
                                            new byte[] {1, 2}),
                                    HttpMessageDocument.Mode.RAW)
                            .allText();
            assertTrue(text.contains(encoding));
            assertTrue(
                    text.contains(
                            encoding.equals("zstd")
                                    ? "Unsupported Content-Encoding"
                                    : "invalid or incomplete data"));
            assertTrue(text.endsWith("··"));
        }
        assertEquals(
                "Decoded body exceeds the 8 MiB display limit",
                BodyContent.decodingFailure(
                        new BodyContent.DecodedLimitException(MAX_BODY), List.of()));
    }
}

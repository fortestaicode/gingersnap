package io.frankheat.gingersnap;

import org.junit.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.GZIPOutputStream;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;

public class HttpCodecTest {
    @Test
    public void downstreamHttp1KeepsCustomReasonAndHttp2GetsAValidFallback() {
        var custom =
                NettyMessages.outbound(
                        new Response(499, "Custom status", List.of(), new byte[0]),
                        false,
                        Protocol.HTTP_1_1);
        try {
            assertEquals("Custom status", custom.status().reasonPhrase());
        } finally {
            custom.release();
        }
        var converted =
                NettyMessages.outbound(
                        new Response(200, "", List.of(), new byte[0], Protocol.HTTP_2),
                        false,
                        Protocol.HTTP_1_1);
        try {
            assertEquals("OK", converted.status().reasonPhrase());
        } finally {
            converted.release();
        }
    }

    private InputStream input(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.ISO_8859_1));
    }

    @Test
    public void chunkedBodyAndTrailersAreDecoded() throws Exception {
        assertArrayEquals(
                "Wikipedia".getBytes(),
                readBody(
                        input("4\r\nWiki\r\n5;ext=value\r\npedia\r\n0\r\nX-Trailer: yes\r\n\r\n"),
                        List.of(new Header("Transfer-Encoding", "chunked")),
                        false));
    }

    @Test(expected = IOException.class)
    public void ambiguousFramingIsRejected() throws Exception {
        readBody(
                input(""),
                List.of(
                        new Header("Transfer-Encoding", "chunked"),
                        new Header("Content-Length", "3")),
                false);
    }

    @Test(expected = IOException.class)
    public void duplicateLengthsAreRejected() throws Exception {
        readBody(
                input(""),
                List.of(new Header("Content-Length", "3"), new Header("content-length", "3")),
                false);
    }

    @Test(expected = EOFException.class)
    public void truncatedBodyIsRejected() throws Exception {
        readBody(input("ab"), List.of(new Header("Content-Length", "3")), false);
    }

    @Test(expected = IOException.class)
    public void hugeBodyIsRejectedBeforeAllocation() throws Exception {
        readBody(input(""), List.of(new Header("Content-Length", "999999999")), false);
    }

    @Test(expected = IOException.class)
    public void missingChunkTerminatorIsRejected() throws Exception {
        readBody(
                input("1\r\naX\r\n0\r\n\r\n"),
                List.of(new Header("Transfer-Encoding", "chunked")),
                false);
    }

    @Test
    public void encodedPathAndQueryArePreserved() throws Exception {
        assertEquals(
                "/a%2Fb?q=a%20b&x=%2B", target(uri("https://example.com/a%2Fb?q=a%20b&x=%2B")));
    }

    @Test
    public void requestEditingUsesConnectionHostAndRequestLinePathWithUtf8Body() throws Exception {
        Request request =
                edit(
                        "https://example.org:8443/new?q=1",
                        "POST /new?q=1 HTTP/1.1\nHost: example.com\nContent-Length: 999\n\n{\"nome\":\"città\"}");
        assertEquals("/new?q=1", target(request.uri()));
        assertEquals("example.org:8443", header(request.headers(), "Host"));
        assertEquals("", header(request.headers(), "Content-Length"));
        assertEquals("{\"nome\":\"città\"}", new String(request.body(), StandardCharsets.UTF_8));
    }

    @Test
    public void duplicateSetCookiesArePreserved() throws Exception {
        Head head =
                readHead(input("HTTP/1.1 200 OK\r\nSet-Cookie: a=1\r\nSet-Cookie: b=2\r\n\r\n"));
        assertEquals(2, head.headers().size());
    }

    @Test
    public void connectionNominatedHeadersAreRemoved() {
        List<Header> clean =
                endToEnd(
                        List.of(
                                new Header("Connection", "X-Hop, close"),
                                new Header("X-Hop", "secret"),
                                new Header("X-End", "ok")));
        assertEquals(List.of(new Header("X-End", "ok")), clean);
    }

    @Test
    public void headResponseDoesNotSendBodyAndRetainsLength() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeResponse(
                out,
                new Response(
                        200,
                        "OK",
                        List.of(new Header("Content-Length", "999")),
                        "ignored".getBytes()),
                true);
        assertTrue(out.toString().contains("Content-Length: 999\r\n"));
        assertFalse(out.toString().contains("ignored"));
    }

    @Test
    public void gzipPreviewIsDecodedWithoutChangingWireBytes() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
            gzip.write("hello".getBytes());
        }
        Response response =
                new Response(
                        200,
                        "OK",
                        List.of(
                                new Header("Content-Encoding", "gzip"),
                                new Header("Content-Type", "text/plain")),
                        out.toByteArray());
        assertTrue(response.preview().endsWith("hello"));
        assertArrayEquals(out.toByteArray(), response.body());
    }

    @Test
    public void binaryAndCompressedRequestsCannotBeEditedAsText() throws Exception {
        assertFalse(
                new Request("POST", uri("https://example.com/"), List.of(), new byte[] {0, 1, 2})
                        .editable());
        assertFalse(
                new Request(
                                "POST",
                                uri("https://example.com/"),
                                List.of(new Header("Content-Encoding", "gzip")),
                                new byte[0])
                        .editable());
    }

    @Test(expected = IOException.class)
    public void credentialsInUrlsAreRejected() throws Exception {
        uri("https://name:password@example.com/");
    }

    @Test(expected = IOException.class)
    public void nonHttpSchemesAreRejected() throws Exception {
        uri("file:///etc/passwd");
    }

    @Test(expected = IOException.class)
    public void foldedHeadersAreRejected() throws Exception {
        readHead(input("GET / HTTP/1.1\r\n x: folded\r\n\r\n"));
    }

    @Test
    public void ipv6HostFormattingIsNotDoubleBracketed() throws Exception {
        assertEquals("[::1]:8443", host(uri("https://[::1]:8443/")));
    }

    @Test
    public void http2TextEditingSelectsProtocolAndBinaryBodyStaysIntact() throws Exception {
        Request original =
                new Request(
                        "POST",
                        uri("https://example.com/old"),
                        List.of(),
                        new byte[] {0, 1, (byte) 255},
                        Protocol.HTTP_2,
                        List.of(new Header("x-end", "yes")));
        Request edited =
                edit(
                        "https://example.com/new",
                        "GET /new HTTP/2\nHost: ignored\n\n[body preserved]",
                        original);
        assertEquals(Protocol.HTTP_2, edited.protocol());
        assertEquals("GET", edited.method());
        assertArrayEquals(original.body(), edited.body());
        assertEquals(original.trailers(), edited.trailers());
        assertTrue(edited.raw().startsWith("GET /new HTTP/2\n"));
        assertEquals(
                Protocol.HTTP_1_1, edit("https://example.com/", "GET / HTTP/1.1\n\n").protocol());
        try {
            edit("https://example.com/", "GET / HTTP/3\n\n");
            fail("Unknown protocol accepted");
        } catch (IOException expected) {
        }
    }
}

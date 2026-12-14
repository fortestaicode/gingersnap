package io.frankheat.gingersnap;

import org.junit.Test;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;

public class LargeResponseTest {
    @Test
    public void aHundredMiBStreamsToTheBrowserAndIsCapturedWithoutAWholeBodyArray()
            throws Exception {
        long size = 100L * 1024 * 1024;
        MessageDigest delivered = MessageDigest.getInstance("SHA-256");
        AtomicLong count = new AtomicLong();
        try (var origin = new LargeResponseFixture(size, false, false);
                var transport = new HttpTransport()) {
            Response response =
                    transport.executeStreaming(
                            new Request("GET", uri(origin.url()), List.of(), new byte[0]),
                            true,
                            new HttpTransport.ResponseStream() {
                                boolean started;

                                public boolean started() {
                                    return started;
                                }

                                public CompletableFuture<Void> start(Response head) {
                                    assertEquals(200, head.status());
                                    started = true;
                                    return CompletableFuture.completedFuture(null);
                                }

                                public CompletableFuture<Void> content(
                                        byte[] bytes, List<Header> trailers, boolean last) {
                                    delivered.update(bytes);
                                    count.addAndGet(bytes.length);
                                    return CompletableFuture.completedFuture(null);
                                }
                            });
            assertEquals(size, count.get());
            assertEquals(size, response.content().length());
            assertTrue(response.content().onDisk());
            byte[] expected = LargeResponseFixture.expected(size);
            assertArrayEquals(expected, delivered.digest());
            try (InputStream input = response.content().open()) {
                assertArrayEquals(expected, LargeResponseFixture.hash(input));
            }
            assertThrows(IllegalStateException.class, response::body);
        }
    }

    @Test
    public void chunkedLargeDownloadTracksProgressAndKeepsTrailers() throws Exception {
        long size = 12L * 1024 * 1024 + 7;
        AtomicLong received = new AtomicLong();
        try (var origin = new LargeResponseFixture(size, true, false);
                var transport = new HttpTransport()) {
            Response response =
                    transport.executeDownload(
                            new Request("GET", uri(origin.url()), List.of(), new byte[0]),
                            (bytes, total) -> received.set(bytes));
            assertEquals(size, received.get());
            assertEquals(size, response.content().length());
            assertEquals("kept", header(response.trailers(), "X-Checksum"));
            try (InputStream input = response.content().open()) {
                assertArrayEquals(
                        LargeResponseFixture.expected(size), LargeResponseFixture.hash(input));
            }
        }
    }

    @Test
    public void interruptedLargeResponseKeepsTheEntirePartialCapture() throws Exception {
        long size = 12L * 1024 * 1024 + 9;
        for (boolean chunked : List.of(false, true))
            try (var origin = new LargeResponseFixture(size, chunked, true);
                    var transport = new HttpTransport()) {
                try {
                    transport.execute(
                            new Request("GET", uri(origin.url()), List.of(), new byte[0]));
                    fail("Expected incomplete response");
                } catch (IOException failure) {
                    Response partial = HttpTransport.partialResponse(failure);
                    assertNotNull(partial);
                    assertEquals(size, partial.content().length());
                    assertTrue(partial.content().onDisk());
                    try (InputStream input = partial.content().open()) {
                        assertArrayEquals(
                                LargeResponseFixture.expected(size),
                                LargeResponseFixture.hash(input));
                    }
                }
            }
    }

    @Test
    public void interruptingOneReaderDoesNotCloseTheCapturedFileForOtherReaders() throws Exception {
        try (var origin = new LargeResponseFixture(1024 * 1024, false, false);
                var transport = new HttpTransport()) {
            Response response =
                    transport.execute(
                            new Request("GET", uri(origin.url()), List.of(), new byte[0]));
            Thread.currentThread().interrupt();
            try {
                assertEquals(32, response.content().preview(32).length);
            } finally {
                Thread.interrupted();
            }
            try (InputStream input = response.content().open()) {
                assertArrayEquals(
                        LargeResponseFixture.expected(1024 * 1024),
                        LargeResponseFixture.hash(input));
            }
        }
    }

    @Test
    public void largeHexUsesRandomAccessAndHeaderEditsPreserveAllOriginalBytes() throws Exception {
        long size = 12L * 1024 * 1024;
        try (var origin = new LargeResponseFixture(size, false, false);
                var transport = new HttpTransport()) {
            Response response =
                    transport.execute(
                            new Request("GET", uri(origin.url()), List.of(), new byte[0]));
            HttpMessageDocument hex =
                    HttpMessageDocument.response(response, HttpMessageDocument.Mode.HEX);
            assertTrue(hex.count() > size / 1024);
            assertTrue(hex.chunk(hex.count() - 1).contains("|"));
            String headers = ResponseDraft.display(response, HttpMessageDocument.Mode.RAW);
            assertFalse(ResponseDraft.bodyEditable(response));
            Response edited =
                    ResponseDraft.resolve(
                            response,
                            headers.replace("200 OK", "201 Created"),
                            HttpMessageDocument.Mode.RAW,
                            false);
            assertEquals(201, edited.status());
            assertSame(response.content(), edited.content());
            assertEquals(size, edited.content().length());
            HttpMessageDocument raw =
                    HttpMessageDocument.response(response, HttpMessageDocument.Mode.RAW);
            assertTrue(raw.allText().contains("all " + size + " captured bytes are saved"));
        }
    }
}

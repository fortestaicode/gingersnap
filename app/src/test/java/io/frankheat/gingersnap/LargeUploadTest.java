package io.frankheat.gingersnap;

import org.junit.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.*;

public class LargeUploadTest {
    private ProxyEngine engine;
    private final BlockingQueue<Exchange> events = new LinkedBlockingQueue<>();

    @After
    public void stop() {
        if (engine != null) engine.close();
    }

    private ProxyEngine proxy() throws Exception {
        engine =
                new ProxyEngine(
                        new CertificateAuthority(Files.createTempDirectory("upload-ca-").toFile()),
                        new Listener() {
                            public void exchange(Exchange value) {
                                events.add(value);
                            }

                            public void changed() {}

                            public void error(String value) {}
                        });
        engine.start(0);
        return engine;
    }

    @Test
    public void hundredMiBRequestIsSentFromDiskWithCorrectLengthAndHash() throws Exception {
        long size = 100L * 1024 * 1024;
        MessageBody body = UploadFixture.body(size);
        try (var origin = new UploadFixture();
                var transport = new HttpTransport()) {
            Response reply =
                    transport.execute(
                            new Request(
                                    "POST",
                                    uri(origin.url()),
                                    List.of(new Header("Content-Type", "application/octet-stream")),
                                    body,
                                    Protocol.HTTP_1_1,
                                    List.of()));
            assertEquals(200, reply.status());
            var got = origin.received.poll(5, TimeUnit.SECONDS);
            assertNotNull(got);
            assertEquals(size, got.bytes());
            assertTrue(got.complete());
            assertEquals(Long.toString(size), got.head().get("Content-Length"));
            assertArrayEquals(LargeResponseFixture.expected(size), got.hash());
        }
    }

    @Test
    public void hundredMiBBrowserUploadDoesNotExhaustTheInMemoryRequestQueueBudget()
            throws Exception {
        long size = 100L * 1024 * 1024;
        ProxyEngine proxy = proxy();
        MessageBody body = UploadFixture.body(size);
        try (var origin = new UploadFixture();
                Socket browser = new Socket("127.0.0.1", proxy.port())) {
            browser.setSoTimeout(15000);
            OutputStream output = browser.getOutputStream();
            output.write(
                    ("POST "
                                    + origin.url()
                                    + " HTTP/1.1\r\nHost: ignored\r\nContent-Length: "
                                    + size
                                    + "\r\n\r\n")
                            .getBytes(StandardCharsets.US_ASCII));
            body.copyTo(output);
            output.flush();
            Head response = readHead(browser.getInputStream());
            assertTrue(response.line(), response.line().contains("200"));
            readBody(browser.getInputStream(), response.headers(), false);
            var got = origin.received.poll(5, TimeUnit.SECONDS);
            assertNotNull(got);
            assertEquals(size, got.bytes());
            assertArrayEquals(LargeResponseFixture.expected(size), got.hash());
            Exchange completed = null;
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < end) {
                Exchange next = events.poll(100, TimeUnit.MILLISECONDS);
                if (next != null && next.state().equals("Completed")) {
                    completed = next;
                    break;
                }
            }
            assertNotNull(completed);
            assertTrue(completed.request().content().onDisk());
            assertEquals(size, completed.request().content().length());
        }
    }

    @Test
    public void earlyHttp413IsKeptAndTheNextRequestStillWorks() throws Exception {
        MessageBody body = UploadFixture.body(100L * 1024 * 1024);
        try (var origin = new UploadFixture();
                var transport = new HttpTransport(true)) {
            Response reply =
                    transport.execute(
                            new Request(
                                    "POST",
                                    uri(origin.url() + "/reject"),
                                    List.of(),
                                    body,
                                    Protocol.HTTP_1_1,
                                    List.of()));
            assertEquals(413, reply.status());
            assertEquals(
                    "rejected before body", new String(reply.body(), StandardCharsets.US_ASCII));
            assertEquals(
                    200,
                    transport
                            .execute(new Request("GET", uri(origin.url()), List.of(), new byte[0]))
                            .status());
            assertEquals(0, origin.received.poll(5, TimeUnit.SECONDS).bytes());
        }
    }

    @Test
    public void chunkedBrowserUploadCanBeInterceptedEditedAndForwardedWithTrailers()
            throws Exception {
        long size = 12L * 1024 * 1024 + 7;
        ProxyEngine proxy = proxy();
        proxy.setIntercept(true);
        try (var origin = new UploadFixture();
                Socket browser = new Socket("127.0.0.1", proxy.port())) {
            browser.setSoTimeout(10000);
            OutputStream out = browser.getOutputStream();
            out.write(
                    ("POST "
                                    + origin.url()
                                    + " HTTP/1.1\r\nHost: ignored\r\nTransfer-Encoding: chunked\r\nTrailer: X-End\r\nExpect: 100-continue\r\n\r\n")
                            .getBytes(StandardCharsets.US_ASCII));
            out.flush();
            assertTrue(readHead(browser.getInputStream()).line().contains("100"));
            for (long at = 0; at < size; ) {
                int n = (int) Math.min(LargeResponseFixture.BLOCK.length, size - at);
                out.write((Integer.toHexString(n) + "\r\n").getBytes(StandardCharsets.US_ASCII));
                out.write(LargeResponseFixture.BLOCK, 0, n);
                out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
                at += n;
            }
            out.write("0\r\nX-End: kept\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            out.flush();
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (proxy.pending().isEmpty() && System.nanoTime() < end) Thread.sleep(10);
            assertEquals(1, proxy.pending().size());
            Pending item = proxy.pending().get(0);
            Request original = item.exchange().request();
            assertTrue(original.content().onDisk());
            assertEquals(size, original.content().length());
            assertTrue(origin.received.isEmpty());
            Request edited =
                    RequestDraft.resolve(
                            original,
                            origin.url(),
                            RequestDraft.display(original, HttpMessageDocument.Mode.RAW)
                                    .replace("Host: ignored", "X-Test: edited"),
                            HttpMessageDocument.Mode.RAW);
            assertSame(original.content(), edited.content());
            assertTrue(proxy.decide(item.key(), edited));
            Head response = readHead(browser.getInputStream());
            assertTrue(response.line(), response.line().contains("200"));
            readBody(browser.getInputStream(), response.headers(), false);
            var got = origin.received.poll(5, TimeUnit.SECONDS);
            assertNotNull(got);
            assertEquals(size, got.bytes());
            assertArrayEquals(LargeResponseFixture.expected(size), got.hash());
            assertEquals("kept", header(got.trailers(), "X-End"));
            assertEquals("edited", got.head().get("X-Test"));
        }
    }

    @Test
    public void http2LargeUploadObeysFlowControlAndKeepsTrailers() throws Exception {
        long size = 12L * 1024 * 1024 + 3;
        MessageBody body = UploadFixture.body(size);
        try (var origin = new Http2UploadFixture();
                var transport = new HttpTransport()) {
            Response reply =
                    transport.execute(
                            new Request(
                                    "POST",
                                    uri(origin.url()),
                                    List.of(),
                                    body,
                                    Protocol.HTTP_2,
                                    List.of(new Header("x-end", "kept"))));
            assertEquals(200, reply.status());
            var got = origin.received.poll(5, TimeUnit.SECONDS);
            assertNotNull(got);
            assertEquals(size, got.bytes());
            assertArrayEquals(LargeResponseFixture.expected(size), got.hash());
            assertEquals("kept", got.trailer());
        }
    }

    @Test
    public void http2EarlyResponseDoesNotLoseItsBodyOrBreakOtherStreams() throws Exception {
        MessageBody body = UploadFixture.body(12L * 1024 * 1024);
        try (var origin = new Http2UploadFixture();
                var transport = new HttpTransport()) {
            Response reply =
                    transport.execute(
                            new Request(
                                    "POST",
                                    uri(origin.url() + "/reject"),
                                    List.of(),
                                    body,
                                    Protocol.HTTP_2,
                                    List.of()));
            assertEquals(413, reply.status());
            assertEquals("rejected", new String(reply.body(), StandardCharsets.US_ASCII));
            assertEquals(
                    200,
                    transport
                            .execute(
                                    new Request(
                                            "GET",
                                            uri(origin.url()),
                                            List.of(),
                                            new byte[0],
                                            Protocol.HTTP_2))
                            .status());
            assertEquals(1, origin.connections.get());
            assertEquals(2, origin.requests.get());
        }
    }

    @Test
    public void unsupportedExpectationIsRejectedBeforeWaitingForTheUpload() throws Exception {
        ProxyEngine proxy = proxy();
        try (var origin = new UploadFixture();
                Socket browser = new Socket("127.0.0.1", proxy.port())) {
            browser.setSoTimeout(3000);
            browser.getOutputStream()
                    .write(
                            ("POST "
                                            + origin.url()
                                            + " HTTP/1.1\r\nHost: ignored\r\nContent-Length: 12000000\r\nExpect: something-else\r\n\r\n")
                                    .getBytes(StandardCharsets.US_ASCII));
            browser.getOutputStream().flush();
            assertTrue(
                    readHead(browser.getInputStream()).line().contains("417 Expectation Failed"));
            assertTrue(origin.received.isEmpty());
        }
    }

    @Test
    public void abandonedUploadIsCapturedAsPartialAndNeverForwarded() throws Exception {
        ProxyEngine proxy = proxy();
        try (var origin = new UploadFixture()) {
            try (Socket browser = new Socket("127.0.0.1", proxy.port())) {
                OutputStream out = browser.getOutputStream();
                out.write(
                        ("POST "
                                        + origin.url()
                                        + " HTTP/1.1\r\nHost: ignored\r\nContent-Length: 12000000\r\n\r\n")
                                .getBytes(StandardCharsets.US_ASCII));
                out.write(LargeResponseFixture.BLOCK);
                out.flush();
            }
            Exchange partial = events.poll(5, TimeUnit.SECONDS);
            assertNotNull(partial);
            assertEquals("Client disconnected", partial.state());
            assertEquals(65536, partial.request().content().length());
            assertNull(partial.response());
            assertTrue(partial.error(), partial.error().contains("65536 of 12000000"));
            assertNull(origin.received.poll(150, TimeUnit.MILLISECONDS));
            assertTrue(proxy.pending().isEmpty());
        }
    }
}

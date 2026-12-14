package io.frankheat.gingersnap;

import io.netty.buffer.Unpooled;
import io.netty.channel.*;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.*;
import org.junit.Test;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static org.junit.Assert.*;

public class UpstreamResponseCaptureTest {
    private record Outcome(Response response, Throwable error) {}

    private Outcome decode(String method, String raw) {
        var response = new AtomicReference<Response>();
        var error = new AtomicReference<Throwable>();
        var capture = new UpstreamResponseCapture(Protocol.HTTP_1_1, method.equals("HEAD"));
        EmbeddedChannel channel =
                new EmbeddedChannel(
                        new HttpClientCodec(),
                        capture,
                        new SimpleChannelInboundHandler<HttpObject>() {
                            boolean finalResponse;

                            protected void channelRead0(
                                    ChannelHandlerContext context, HttpObject message) {
                                if (message instanceof HttpResponse head
                                        && head.status().code() >= 200) finalResponse = true;
                                if (finalResponse && message instanceof LastHttpContent)
                                    try {
                                        response.set(capture.response());
                                    } catch (Exception failure) {
                                        error.set(capture.failure(failure));
                                    }
                            }

                            public void channelInactive(ChannelHandlerContext context) {
                                if (response.get() == null && error.get() == null)
                                    error.set(
                                            capture.failure(
                                                    new java.io.EOFException(
                                                            "Upstream stream closed before the response completed")));
                            }

                            public void exceptionCaught(
                                    ChannelHandlerContext context, Throwable failure) {
                                error.compareAndSet(null, capture.failure(failure));
                            }
                        });
        try {
            channel.writeOutbound(
                    new DefaultFullHttpRequest(
                            HttpVersion.HTTP_1_1, HttpMethod.valueOf(method), "/"));
            Object outbound;
            while ((outbound = channel.readOutbound()) != null)
                io.netty.util.ReferenceCountUtil.release(outbound);
            channel.writeInbound(Unpooled.copiedBuffer(raw, StandardCharsets.US_ASCII));
            channel.finish();
            return new Outcome(response.get(), error.get());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    public void truncatedContentLengthIncludesTheActualReceivedBodyAndExpectedLength() {
        Outcome result = decode("GET", "HTTP/1.1 200 OK\r\nContent-Length: 20\r\n\r\nshort");
        assertNull(result.response());
        assertNotNull(result.error());
        Response partial = HttpTransport.partialResponse(result.error());
        assertNotNull(partial);
        assertEquals(200, partial.status());
        assertEquals("20", header(partial.headers(), "Content-Length"));
        assertArrayEquals("short".getBytes(StandardCharsets.US_ASCII), partial.body());
        assertTrue(
                result.error().getMessage(),
                result.error().getMessage().contains("5 of 20 body bytes"));
    }

    @Test
    public void chunkedClosureDoesNotInventTheMissingTerminatingChunk() {
        Outcome result =
                decode("GET", "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n3\r\nabc\r\n");
        assertNull(result.response());
        assertNotNull(result.error());
        assertArrayEquals(
                "abc".getBytes(StandardCharsets.US_ASCII),
                HttpTransport.partialResponse(result.error()).body());
        assertTrue(
                result.error().getMessage(),
                result.error().getMessage().contains("terminating chunk"));
    }

    @Test
    public void malformedChunkStillPreservesThePreviouslyReceivedBody() {
        Outcome result =
                decode(
                        "GET",
                        "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n3\r\nabc\r\nnot-a-size\r\n");
        assertNull(result.response());
        assertNotNull(result.error());
        assertArrayEquals(
                "abc".getBytes(StandardCharsets.US_ASCII),
                HttpTransport.partialResponse(result.error()).body());
    }

    @Test
    public void closeDelimitedAndProperlyTerminatedResponsesRemainSuccessful() {
        for (String raw :
                new String[] {
                    "HTTP/1.0 200 OK\r\nContent-Type: text/plain\r\n\r\nabc",
                    "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n3\r\nabc\r\n0\r\n\r\n",
                    "HTTP/1.1 200 OK\r\nContent-Length: 3\r\n\r\nabc"
                }) {
            Outcome result = decode("GET", raw);
            assertNull(String.valueOf(result.error()), result.error());
            assertArrayEquals("abc".getBytes(StandardCharsets.US_ASCII), result.response().body());
        }
    }

    @Test
    public void bodylessResponsesDoNotRequireTheDeclaredRepresentationLength() {
        Outcome result = decode("HEAD", "HTTP/1.1 200 OK\r\nContent-Length: 1200\r\n\r\n");
        assertNull(result.error());
        assertEquals(0, result.response().body().length);
    }

    @Test
    public void totalDeadlinePreservesThePartialResponseBeforeClosing() {
        var result = new CompletableFuture<Response>();
        var capture = new UpstreamResponseCapture(Protocol.HTTP_1_1);
        EmbeddedChannel channel =
                new EmbeddedChannel(
                        capture,
                        new ChannelInboundHandlerAdapter() {
                            @Override
                            public void exceptionCaught(
                                    ChannelHandlerContext context, Throwable error) {
                                if (!result.isDone())
                                    result.completeExceptionally(capture.failure(error));
                            }
                        });
        try {
            var head = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK);
            head.headers().set("Content-Length", 100);
            channel.writeInbound(head);
            channel.writeInbound(
                    new DefaultHttpContent(
                            Unpooled.copiedBuffer("received", StandardCharsets.US_ASCII)));
            capture.deadline(channel, result, 40);
            channel.advanceTimeBy(40, TimeUnit.SECONDS);
            channel.runScheduledPendingTasks();
            try {
                result.join();
                fail("Expected deadline");
            } catch (CompletionException error) {
                Response partial = HttpTransport.partialResponse(error);
                assertNotNull(partial);
                assertEquals(200, partial.status());
                assertArrayEquals("received".getBytes(StandardCharsets.US_ASCII), partial.body());
                assertTrue(
                        error.getCause()
                                .getMessage()
                                .contains("Gingersnap response time limit exceeded (40 seconds)"));
            }
            assertFalse(channel.isActive());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    public void successfulResponseCancelsItsDeadlineAndKeepsTheConnectionUsable() {
        var result = new CompletableFuture<Response>();
        var capture = new UpstreamResponseCapture(Protocol.HTTP_1_1);
        EmbeddedChannel channel = new EmbeddedChannel(capture);
        try {
            capture.deadline(channel, result, 40);
            result.complete(new Response(204, "No Content", java.util.List.of(), new byte[0]));
            channel.advanceTimeBy(41, TimeUnit.SECONDS);
            channel.runScheduledPendingTasks();
            assertTrue(channel.isActive());
            assertEquals(204, result.join().status());
        } finally {
            channel.finishAndReleaseAll();
        }
    }
}

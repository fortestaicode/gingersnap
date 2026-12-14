package io.frankheat.gingersnap;

import org.junit.Test;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static org.junit.Assert.*;

/** Socket regressions for response metadata versus actual body size. */
public class HttpTransportResponseTest {
    private Response local(String method, String raw, boolean streaming) throws Exception {
        try (ServerSocket origin = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
                HttpTransport transport = new HttpTransport()) {
            CompletableFuture<Void> served =
                    CompletableFuture.runAsync(
                            () -> {
                                try (Socket socket = origin.accept()) {
                                    socket.setSoTimeout(4000);
                                    readHead(socket.getInputStream());
                                    socket.getOutputStream()
                                            .write(raw.getBytes(StandardCharsets.US_ASCII));
                                    socket.getOutputStream().flush();
                                } catch (Exception e) {
                                    throw new CompletionException(e);
                                }
                            });
            Request request =
                    new Request(
                            method,
                            uri("http://127.0.0.1:" + origin.getLocalPort() + "/"),
                            List.of(),
                            new byte[0]);
            try {
                return streaming
                        ? transport.executeStreaming(
                                request,
                                true,
                                new HttpTransport.ResponseStream() {
                                    boolean begun;

                                    public boolean started() {
                                        return begun;
                                    }

                                    public CompletableFuture<Void> start(Response response) {
                                        begun = true;
                                        return CompletableFuture.completedFuture(null);
                                    }

                                    public CompletableFuture<Void> content(
                                            byte[] bytes, List<Header> trailers, boolean last) {
                                        return CompletableFuture.completedFuture(null);
                                    }
                                })
                        : transport.execute(request);
            } finally {
                served.get(5, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    public void largeHeadMetadataMustNotCountAsBodyBuffered() throws Exception {
        assertEquals(
                200,
                local("HEAD", "HTTP/1.1 200 OK\r\nContent-Length: 10000000\r\n\r\n", false)
                        .status());
    }

    @Test
    public void largeHeadMetadataMustNotCountAsBodyStreaming() throws Exception {
        assertEquals(
                200,
                local("HEAD", "HTTP/1.1 200 OK\r\nContent-Length: 10000000\r\n\r\n", true)
                        .status());
    }

    @Test
    public void large304MetadataMustNotCountAsBody() throws Exception {
        assertEquals(
                304,
                local("GET", "HTTP/1.1 304 Not Modified\r\nContent-Length: 10000000\r\n\r\n", false)
                        .status());
    }

    @Test
    public void ordinaryEmptyResponsesAreResponses() throws Exception {
        assertEquals(204, local("GET", "HTTP/1.1 204 No Content\r\n\r\n", true).status());
        assertEquals(
                200, local("GET", "HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n", true).status());
    }

    @Test
    public void largeDeclaredBodyStillRequiresAllBytesToBeDelivered() throws Exception {
        try {
            local("GET", "HTTP/1.1 200 OK\r\nContent-Length: 10000000\r\n\r\n", true);
            fail("Expected incomplete body");
        } catch (IOException error) {
            assertTrue(error.toString(), error.getMessage().contains("0 of 10000000 body bytes"));
            assertNotNull(HttpTransport.partialResponse(error));
        }
    }
}

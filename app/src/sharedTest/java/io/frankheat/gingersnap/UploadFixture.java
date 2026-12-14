package io.frankheat.gingersnap;

import java.io.*;
import io.netty.buffer.Unpooled;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import static io.frankheat.gingersnap.HttpCodec.*;

/** Independent blocking origin: checks streaming lengths/hashes without buffering an upload. */
final class UploadFixture implements AutoCloseable {
    record Received(Head head, long bytes, byte[] hash, List<Header> trailers, boolean complete) {}

    final BlockingQueue<Received> received = new LinkedBlockingQueue<>();
    private final ServerSocket server;
    private final ExecutorService io = Executors.newCachedThreadPool();

    UploadFixture() throws Exception {
        server = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
        io.submit(
                () -> {
                    while (!server.isClosed())
                        try {
                            Socket socket = server.accept();
                            io.submit(() -> serve(socket));
                        } catch (IOException stopped) {
                            break;
                        }
                });
    }

    String url() {
        return "http://127.0.0.1:" + server.getLocalPort() + "/upload";
    }

    private void serve(Socket socket) {
        try (socket) {
            socket.setSoTimeout(10000);
            InputStream input = socket.getInputStream();
            Head head = readHead(input);
            if (head.line().contains("/reject")) {
                writeResponse(
                        socket.getOutputStream(),
                        new Response(
                                413,
                                "Content Too Large",
                                List.of(),
                                "rejected before body".getBytes(StandardCharsets.US_ASCII)),
                        false);
                return;
            }
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long count = 0;
            List<Header> trailers = new ArrayList<>();
            byte[] buffer = new byte[64 * 1024];
            boolean complete = false;
            try {
                if (head.get("Transfer-Encoding").equalsIgnoreCase("chunked")) {
                    while (true) {
                        long length = Long.parseLong(line(input).split(";", 2)[0], 16);
                        if (length == 0) {
                            String tail;
                            while (!(tail = line(input)).isEmpty()) {
                                int colon = tail.indexOf(':');
                                trailers.add(
                                        new Header(
                                                tail.substring(0, colon),
                                                tail.substring(colon + 1).trim()));
                            }
                            break;
                        }
                        long left = length;
                        while (left > 0) {
                            int n = input.read(buffer, 0, (int) Math.min(buffer.length, left));
                            if (n < 0) throw new EOFException();
                            digest.update(buffer, 0, n);
                            count += n;
                            left -= n;
                        }
                        if (!line(input).isEmpty())
                            throw new IOException("Invalid chunk terminator");
                    }
                } else {
                    long left =
                            Long.parseLong(
                                    head.get("Content-Length").isEmpty()
                                            ? "0"
                                            : head.get("Content-Length"));
                    while (left > 0) {
                        int n = input.read(buffer, 0, (int) Math.min(buffer.length, left));
                        if (n < 0) throw new EOFException();
                        digest.update(buffer, 0, n);
                        count += n;
                        left -= n;
                    }
                }
                complete = true;
            } finally {
                received.add(
                        new Received(
                                head, count, digest.digest(), List.copyOf(trailers), complete));
            }
            writeResponse(
                    socket.getOutputStream(),
                    new Response(
                            200,
                            "OK",
                            List.of(),
                            ("received " + count).getBytes(StandardCharsets.US_ASCII)),
                    false);
        } catch (Exception ignored) {
        }
    }

    static MessageBody body(long length) throws Exception {
        try (MessageBody.Builder builder = new MessageBody.Builder()) {
            for (long at = 0; at < length; ) {
                int n = (int) Math.min(LargeResponseFixture.BLOCK.length, length - at);
                var bytes = Unpooled.wrappedBuffer(LargeResponseFixture.BLOCK, 0, n);
                try {
                    builder.append(bytes);
                } finally {
                    bytes.release();
                }
                at += n;
            }
            return builder.finish();
        }
    }

    public void close() throws Exception {
        server.close();
        io.shutdownNow();
    }
}

package io.frankheat.gingersnap;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.concurrent.*;
import static io.frankheat.gingersnap.HttpCodec.*;

/** Generates a large deterministic body in fixed-size blocks, without allocating the whole response. */
final class LargeResponseFixture implements AutoCloseable {
    static final byte[] BLOCK = new byte[64 * 1024];

    static {
        for (int i = 0; i < BLOCK.length; i++) BLOCK[i] = (byte) (i * 37 + 11);
    }

    final long length;
    final boolean chunked, truncated;
    private final ServerSocket server;
    private final ExecutorService io = Executors.newCachedThreadPool();

    LargeResponseFixture(long length, boolean chunked, boolean truncated) throws Exception {
        this.length = length;
        this.chunked = chunked;
        this.truncated = truncated;
        server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        io.submit(
                () -> {
                    while (!server.isClosed())
                        try {
                            Socket socket = server.accept();
                            io.submit(() -> serve(socket));
                        } catch (IOException closed) {
                            break;
                        }
                });
    }

    String url() {
        return "http://127.0.0.1:" + server.getLocalPort() + "/large.bin";
    }

    private void serve(Socket socket) {
        try (socket) {
            socket.setSoTimeout(10000);
            readHead(socket.getInputStream());
            OutputStream out = socket.getOutputStream();
            out.write(
                    ("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\n"
                                    + (chunked
                                            ? "Transfer-Encoding: chunked\r\nTrailer: X-Checksum\r\n"
                                            : "Content-Length: "
                                                    + (length + (truncated ? 17 : 0))
                                                    + "\r\n")
                                    + "\r\n")
                            .getBytes(StandardCharsets.US_ASCII));
            for (long offset = 0; offset < length; ) {
                int size = (int) Math.min(BLOCK.length, length - offset);
                if (chunked)
                    out.write(
                            (Integer.toHexString(size) + "\r\n")
                                    .getBytes(StandardCharsets.US_ASCII));
                out.write(BLOCK, 0, size);
                if (chunked) out.write("\r\n".getBytes(StandardCharsets.US_ASCII));
                offset += size;
            }
            if (chunked && !truncated)
                out.write("0\r\nX-Checksum: kept\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            out.flush();
        } catch (IOException ignored) {
        }
    }

    static byte[] hash(InputStream input) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[64 * 1024];
        int n;
        while ((n = input.read(buffer)) != -1) digest.update(buffer, 0, n);
        return digest.digest();
    }

    static byte[] expected(long size) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (long offset = 0; offset < size; ) {
            int n = (int) Math.min(BLOCK.length, size - offset);
            digest.update(BLOCK, 0, n);
            offset += n;
        }
        return digest.digest();
    }

    public void close() throws Exception {
        server.close();
        io.shutdownNow();
    }
}

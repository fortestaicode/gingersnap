package io.frankheat.gingersnap;

import java.io.*;
import static io.frankheat.gingersnap.HttpCodec.*;

/** Compare the actual message, not its Pretty/Raw presentation or object identity. */
final class MessageVersions {
    private MessageVersions() {}

    static boolean same(Request a, Request b) {
        return a == b
                || a != null
                        && b != null
                        && a.method().equals(b.method())
                        && a.uri().equals(b.uri())
                        && a.protocol() == b.protocol()
                        && a.headers().equals(b.headers())
                        && a.trailers().equals(b.trailers())
                        && same(a.content(), b.content());
    }

    static boolean same(Response a, Response b) {
        return a == b
                || a != null
                        && b != null
                        && a.status() == b.status()
                        && a.reason().equals(b.reason())
                        && a.protocol() == b.protocol()
                        && a.headers().equals(b.headers())
                        && a.trailers().equals(b.trailers())
                        && same(a.content(), b.content());
    }

    private static int read(InputStream input, byte[] buffer) throws IOException {
        int count = 0, n;
        while (count < buffer.length
                && (n = input.read(buffer, count, buffer.length - count)) != -1) {
            if (n == 0) {
                int value = input.read();
                if (value == -1) break;
                buffer[count++] = (byte) value;
            } else count += n;
        }
        return count;
    }

    private static boolean same(MessageBody a, MessageBody b) {
        if (a == b) return true;
        if (a.length() != b.length()) return false;
        try (InputStream left = a.open();
                InputStream right = b.open()) {
            byte[] x = new byte[8192], y = new byte[8192];
            while (true) {
                int n = read(left, x), m = read(right, y);
                if (n != m) return false;
                for (int i = 0; i < n; i++) if (x[i] != y[i]) return false;
                if (n == 0) return true;
            }
        } catch (IOException unavailable) {
            return false;
        }
    }
}

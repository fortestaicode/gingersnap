package io.frankheat.gingersnap;

import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import java.util.*;
import java.util.zip.*;
import static io.frankheat.gingersnap.HttpCodec.*;

/** Byte-oriented, bounded formatting. Never converts display text back into network data. */
final class BodyContent {
    static final class DecodedLimitException extends IOException {
        final int limit;

        DecodedLimitException(int limit) {
            super(
                    "Decoded body exceeds "
                            + limit
                            + " bytes. Use Hex to inspect the captured bytes.");
            this.limit = limit;
        }
    }

    static final class UnsupportedEncodingException extends IOException {
        final String encoding;

        UnsupportedEncodingException(String encoding) {
            super(
                    "Unsupported content encoding: "
                            + encoding
                            + ". Use Hex to inspect the captured bytes.");
            this.encoding = encoding;
        }
    }

    private static final char[] HEX = "0123456789ABCDEF".toCharArray();

    static String hex(byte[] data, int offset, int length) {
        return hex(data, offset, length, 0);
    }

    static String hexRange(byte[] data, int base) {
        return hex(data, 0, data.length, base);
    }

    private static String hex(byte[] data, int offset, int length, int base) {
        int end = Math.min(data.length, offset + length);
        StringBuilder out = new StringBuilder();
        for (int row = offset; row < end; row += 8) {
            for (int shift = 28; shift >= 0; shift -= 4)
                out.append(HEX[((base + row) >>> shift) & 15]);
            out.append("  ");
            for (int col = 0; col < 8; col++) {
                int i = row + col;
                if (i < end) {
                    int b = data[i] & 255;
                    out.append(HEX[b >>> 4]).append(HEX[b & 15]).append(' ');
                } else out.append("   ");
            }
            out.append(" | ");
            for (int i = row; i < Math.min(row + 8, end); i++) {
                int b = data[i] & 255;
                out.append(b >= 32 && b < 127 ? (char) b : '.');
            }
            out.append('\n');
        }
        return out.toString();
    }

    static Charset charset(List<Header> headers) {
        for (String part : header(headers, "Content-Type").split(";")) {
            String[] pair = part.trim().split("=", 2);
            if (pair.length == 2 && pair[0].trim().equalsIgnoreCase("charset"))
                try {
                    return Charset.forName(pair[1].trim().replace("\"", ""));
                } catch (IllegalArgumentException ignored) {
                }
        }
        return StandardCharsets.UTF_8;
    }

    static boolean textual(byte[] body, Charset charset) {
        try {
            String value =
                    charset.newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(ByteBuffer.wrap(body))
                            .toString();
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (Character.isISOControl(c) && c != '\n' && c != '\r' && c != '\t') return false;
            }
            return true;
        } catch (CharacterCodingException e) {
            return false;
        }
    }

    static byte[] decode(byte[] body, List<Header> headers, int limit) throws IOException {
        try (InputStream input = decodedStream(body, headers)) {
            byte[] decoded = readAtMost(input, limit + 1);
            if (decoded.length > limit) throw new DecodedLimitException(limit);
            return decoded;
        }
    }

    static byte[] decode(MessageBody body, List<Header> headers, int limit) throws IOException {
        try (InputStream input = decodedStream(body.open(), headers)) {
            byte[] bytes = readAtMost(input, limit + 1);
            if (bytes.length > limit) throw new DecodedLimitException(limit);
            return bytes;
        }
    }

    static InputStream decodedStream(byte[] body, List<Header> headers) throws IOException {
        return decodedStream(new ByteArrayInputStream(body), headers);
    }

    static InputStream decodedStream(InputStream input, List<Header> headers) throws IOException {
        List<String> encodings =
                Arrays.asList(
                        header(headers, "Content-Encoding").toLowerCase(Locale.ROOT).split(","));
        try {
            for (int i = encodings.size() - 1; i >= 0; i--) {
                String encoding = encodings.get(i).trim();
                // Buffer Brotli so callers mixing single-byte and bulk reads (e.g. gzip)
                // never exercise the decoder's internal single-byte read-ahead buffer.
                input =
                        switch (encoding) {
                            case "gzip", "x-gzip" -> new GZIPInputStream(input);
                            case "deflate" -> new InflaterInputStream(input);
                            case "br" ->
                                    new BufferedInputStream(
                                            new org.brotli.dec.BrotliInputStream(input));
                            case "", "identity" -> input;
                            default -> throw new UnsupportedEncodingException(encoding);
                        };
            }
            return input;
        } catch (IOException | RuntimeException failure) {
            try {
                input.close();
            } catch (IOException close) {
                failure.addSuppressed(close);
            }
            throw failure;
        }
    }

    static String encodingLabel(String encoding) {
        String value = encoding.replaceAll("[\\p{Cntrl}]", " ").trim();
        return value.length() > 80 ? value.substring(0, 80) + "…" : value;
    }

    static String decodingFailure(IOException error, List<Header> headers) {
        if (error instanceof DecodedLimitException large)
            return "Decoded body exceeds the "
                    + (large.limit / (1024 * 1024))
                    + " MiB display limit";
        if (error instanceof UnsupportedEncodingException unsupported)
            return "Unsupported Content-Encoding: " + encodingLabel(unsupported.encoding);
        return "Could not decode "
                + encodingLabel(header(headers, "Content-Encoding"))
                + " content (invalid or incomplete data)";
    }

    static String preview(byte[] body, List<Header> headers) {
        int limit = Math.min(body.length, 256 * 1024);
        return HttpMessageDocument.readable(Arrays.copyOf(body, limit), headers)
                + (body.length > limit
                        ? "\n[Editor preview limited to 256 KiB; the complete captured message is available in History]"
                        : "");
    }
}

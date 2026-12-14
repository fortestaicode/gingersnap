package io.frankheat.gingersnap;

import java.io.*;
import java.nio.charset.*;
import java.util.*;

/** A compact line-offset index; workers read only the requested line, not an entire file per payload. */
final class IntruderWordlist implements IntruderPlan.Values {
    static final int MAX_BYTES = 16 * 1024 * 1024, MAX_LINES = 200_000, MAX_LINE = 64 * 1024;
    private final RandomAccessFile file;
    private final long[] offsets;

    IntruderWordlist(File source) throws IOException {
        if (source.length() > MAX_BYTES) throw new IOException("Wordlist exceeds 16 MiB");
        file = new RandomAccessFile(source, "r");
        try {
            long[] positions = new long[1024];
            int count = 0, line = 0;
            long offset = 0, start = 0;
            try (InputStream in = new BufferedInputStream(new FileInputStream(source))) {
                int c;
                while ((c = in.read()) != -1) {
                    offset++;
                    if (++line > MAX_LINE) throw new IOException("A wordlist line exceeds 64 KiB");
                    if (c == '\n') {
                        if (count == MAX_LINES)
                            throw new IOException("Wordlist exceeds 200000 items");
                        if (count == positions.length)
                            positions =
                                    Arrays.copyOf(
                                            positions, Math.min(MAX_LINES, positions.length * 2));
                        positions[count++] = start;
                        start = offset;
                        line = 0;
                    }
                }
            }
            if (start < offset) {
                if (count == MAX_LINES) throw new IOException("Wordlist exceeds 200000 items");
                if (count == positions.length) positions = Arrays.copyOf(positions, count + 1);
                positions[count++] = start;
            }
            offsets = Arrays.copyOf(positions, count);
        } catch (Exception e) {
            file.close();
            throw e;
        }
    }

    public long size() {
        return offsets.length;
    }

    public synchronized String get(long index) throws IOException {
        int i = Math.toIntExact(index);
        file.seek(offsets[i]);
        long end = i + 1 < offsets.length ? offsets[i + 1] : file.length();
        byte[] bytes = new byte[Math.toIntExact(end - offsets[i])];
        file.readFully(bytes);
        int length = bytes.length;
        if (length > 0 && bytes[length - 1] == '\n') length--;
        if (length > 0 && bytes[length - 1] == '\r') length--;
        String line;
        try {
            line =
                    StandardCharsets.UTF_8
                            .newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .decode(java.nio.ByteBuffer.wrap(bytes, 0, length))
                            .toString();
        } catch (CharacterCodingException e) {
            throw new IOException("Wordlists must use UTF-8", e);
        }
        return i == 0 && line.startsWith("\uFEFF") ? line.substring(1) : line;
    }

    public void close() throws IOException {
        file.close();
    }
}

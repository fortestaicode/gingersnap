package io.frankheat.gingersnap;

import java.io.*;
import java.nio.charset.*;
import java.util.*;
import static io.frankheat.gingersnap.HttpCodec.*;

/** Lazily formatted chunks of a complete message; Hex never allocates a full-body dump. */
final class HttpMessageDocument {
    enum Mode {
        PRETTY("Pretty"),
        RAW("Raw"),
        HEX("Hex");
        final String label;

        Mode(String label) {
            this.label = label;
        }
    }

    private static final int TEXT_CHUNK = 4096, HEX_CHUNK = 1024;
    private final String text;
    private final Wire wire;

    private static final class Wire {
        final byte[] head, tail;
        final MessageBody body;
        final int length;

        Wire(byte[] head, MessageBody body, byte[] tail) {
            this.head = head;
            this.body = body;
            this.tail = tail;
            length =
                    (int)
                            Math.min(
                                    (long) Integer.MAX_VALUE / 46 * 8,
                                    head.length + body.length() + tail.length);
        }

        int length() {
            return length;
        }

        byte[] range(int offset, int count) throws IOException {
            int size = Math.min(count, length - offset);
            byte[] result = new byte[size];
            int used = 0;
            long at = offset;
            if (at < head.length) {
                int n = (int) Math.min(size, head.length - at);
                System.arraycopy(head, (int) at, result, 0, n);
                used += n;
                at += n;
            }
            if (used < size && at < head.length + body.length()) {
                byte[] part =
                        body.range(
                                Math.max(0, at - head.length),
                                (int) Math.min(size - used, head.length + body.length() - at));
                System.arraycopy(part, 0, result, used, part.length);
                used += part.length;
                at += part.length;
            }
            if (used < size)
                System.arraycopy(
                        tail, (int) (at - head.length - body.length()), result, used, size - used);
            return result;
        }
    }

    private final int[] chunkLines;
    private final int lineCount;

    private HttpMessageDocument(String text, Wire wire) {
        this(text, wire, 1);
    }

    private HttpMessageDocument(String text, Wire wire, int firstLine) {
        this.text = text;
        this.wire = wire;
        if (wire != null) {
            chunkLines = null;
            lineCount = 0;
            return;
        }
        chunkLines = new int[count()];
        int offset = 0, line = firstLine;
        for (int i = 0; i < chunkLines.length; i++) {
            int start = textStart(i);
            while (offset < start) if (text.charAt(offset++) == '\n') line++;
            chunkLines[i] = line;
        }
        while (offset < text.length()) if (text.charAt(offset++) == '\n') line++;
        lineCount = line;
    }

    int firstLine(int position) {
        return chunkLines == null ? 0 : chunkLines[position];
    }

    int lineCount() {
        return lineCount;
    }

    boolean startsLine(int position) {
        int start = textStart(position);
        return start == 0 || text.charAt(start - 1) == '\n';
    }

    private int textStart(int position) {
        int start = position * TEXT_CHUNK;
        if (start > 0
                && start < text.length()
                && Character.isLowSurrogate(text.charAt(start))
                && Character.isHighSurrogate(text.charAt(start - 1))) start++;
        return start;
    }

    static HttpMessageDocument text(String value) {
        return new HttpMessageDocument(value, null);
    }

    static HttpMessageDocument request(Request request, Mode mode) {
        return build(
                request.method() + " " + target(request.uri()) + " " + request.protocol().text,
                request.headers(),
                request.content(),
                request.trailers(),
                mode);
    }

    static HttpMessageDocument response(Response response, Mode mode) {
        return build(
                response.protocol().text
                        + " "
                        + response.status()
                        + (response.reason().isEmpty() ? "" : " " + response.reason()),
                response.headers(),
                response.content(),
                response.trailers(),
                mode);
    }

    private static HttpMessageDocument build(
            String line,
            List<Header> headers,
            MessageBody captured,
            List<Header> trailers,
            Mode mode) {
        String prefix = line + "\r\n" + headerText(headers).replace("\n", "\r\n") + "\r\n";
        String tail =
                trailers.isEmpty()
                        ? ""
                        : "\r\n\r\n[Trailing headers]\r\n"
                                + headerText(trailers).replace("\n", "\r\n");
        if (mode == Mode.HEX)
            return new HttpMessageDocument(
                    null,
                    new Wire(
                            prefix.getBytes(StandardCharsets.ISO_8859_1),
                            captured,
                            tail.getBytes(StandardCharsets.ISO_8859_1)));
        byte[] display;
        try {
            display = captured.preview(MAX_BODY);
        } catch (IOException missing) {
            return text(prefix + "[Captured body unavailable: " + missing.getMessage() + "]");
        }
        String note = "";
        boolean decoded = true;
        if (captured.omission().isEmpty() && !header(headers, "Content-Encoding").isBlank())
            try {
                display = BodyContent.decode(captured, headers, MAX_BODY);
            } catch (IOException e) {
                decoded = false;
                note =
                        "[Content decoding unavailable: "
                                + BodyContent.decodingFailure(e, headers)
                                + "; showing captured bytes]\r\n";
            }
        String body = readable(display, headers);
        if (mode == Mode.PRETTY
                && captured.omission().isEmpty()
                && decoded
                && body.length() <= MarkupPrettyPrinter.MAX_INPUT
                && BodyContent.textual(display, BodyContent.charset(headers))) {
            String type =
                    header(headers, "Content-Type")
                            .split(";", 2)[0]
                            .trim()
                            .toLowerCase(Locale.ROOT);
            if (type.equals("application/json")
                    || type.equals("text/json")
                    || type.endsWith("+json")) body = prettyJson(body);
            else if (type.equals("text/html")) body = MarkupPrettyPrinter.format(body, true);
            else if (type.equals("application/xml")
                    || type.equals("text/xml")
                    || type.endsWith("+xml")) body = MarkupPrettyPrinter.format(body, false);
        }
        return text(
                prefix
                        + note
                        + body
                        + (captured.length() > MAX_BODY
                                ? "\r\n[Text display and history body search limited to 8 MiB; all "
                                        + captured.length()
                                        + " captured bytes are saved and available in Hex]"
                                : "")
                        + tail);
    }

    int chunkOffset(int position) {
        return wire == null ? textStart(position) : position * (HEX_CHUNK / 8) * 46;
    }

    int chunkAt(int offset) {
        int part =
                Math.min(
                        count() - 1,
                        Math.max(0, offset / (wire == null ? TEXT_CHUNK : (HEX_CHUNK / 8) * 46)));
        if (wire == null && part > 0 && offset < textStart(part)) part--;
        return part;
    }

    CharSequence searchText() {
        if (wire == null) return text;
        return new CharSequence() {
            int cached = -1;
            String value = "";

            public int length() {
                int rows = wire.length() / 8, tail = wire.length() % 8;
                return rows * 46 + (tail == 0 ? 0 : 38 + tail);
            }

            public char charAt(int index) {
                if (index < 0 || index >= length()) throw new IndexOutOfBoundsException();
                int part = index / ((HEX_CHUNK / 8) * 46);
                if (part != cached) {
                    value = chunk(part);
                    cached = part;
                }
                return value.charAt(index - chunkOffset(part));
            }

            public CharSequence subSequence(int start, int end) {
                StringBuilder out = new StringBuilder(end - start);
                for (int i = start; i < end; i++) out.append(charAt(i));
                return out;
            }
        };
    }

    String allText() {
        if (text == null) throw new IllegalStateException("Hex is read-only");
        return text;
    }

    static HttpMessageDocument requestBody(Request request, Mode mode) {
        return body(request.headers(), request.content(), request.trailers(), mode);
    }

    static HttpMessageDocument responseBody(Response response, Mode mode) {
        return body(response.headers(), response.content(), response.trailers(), mode);
    }

    private static HttpMessageDocument body(
            List<Header> headers, MessageBody captured, List<Header> trailers, Mode mode) {
        var doc = build("", headers, captured, trailers, mode);
        if (mode == Mode.HEX) return doc;
        int start = doc.text.indexOf("\r\n\r\n") + 4;
        int first = 1;
        for (int i = 0; i < start; i++) if (doc.text.charAt(i) == '\n') first++;
        return new HttpMessageDocument(doc.text.substring(start), null, first);
    }

    static String readable(byte[] data, List<Header> headers) {
        Charset charset = BodyContent.charset(headers);
        // Binary bodies use a one-byte Latin-1 mapping, matching a raw HTTP editor.
        String value;
        try {
            value =
                    charset.newDecoder()
                            .onMalformedInput(CodingErrorAction.REPORT)
                            .onUnmappableCharacter(CodingErrorAction.REPORT)
                            .decode(java.nio.ByteBuffer.wrap(data))
                            .toString();
        } catch (CharacterCodingException e) {
            value = new String(data, StandardCharsets.ISO_8859_1);
        }
        StringBuilder result = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            result.append(
                    Character.isISOControl(c) && c != '\n' && c != '\r' && c != '\t' ? '·' : c);
        }
        return result.toString();
    }

    static String prettyJson(String source) {
        String input = source.trim();
        if (input.isEmpty()
                || input.charAt(0) != '{' && input.charAt(0) != '['
                || !JsonCheck.valid(input)) return source;
        StringBuilder out = new StringBuilder();
        ArrayDeque<Character> stack = new ArrayDeque<>();
        boolean quoted = false, escaped = false;
        int depth = 0;
        for (int i = 0; i < input.length(); i++) {
            if (depth > 128 || out.length() > 2 * 1024 * 1024) return source;
            char c = input.charAt(i);
            if (quoted) {
                out.append(c);
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') quoted = false;
                continue;
            }
            if (c == '"') {
                quoted = true;
                out.append(c);
                continue;
            }
            if (Character.isWhitespace(c)) continue;
            if (c == '{' || c == '[') {
                stack.push(c);
                out.append(c);
                int next = i + 1;
                while (next < input.length() && Character.isWhitespace(input.charAt(next))) next++;
                if (next < input.length() && input.charAt(next) != (c == '{' ? '}' : ']')) {
                    depth++;
                    newline(out, depth);
                }
            } else if (c == '}' || c == ']') {
                if (stack.isEmpty() || stack.pop() != (c == '}' ? '{' : '[')) return source;
                int prev = i - 1;
                while (prev >= 0 && Character.isWhitespace(input.charAt(prev))) prev--;
                if (prev >= 0 && input.charAt(prev) != (c == '}' ? '{' : '[')) {
                    depth--;
                    if (depth < 0) return source;
                    newline(out, depth);
                }
                out.append(c);
            } else if (c == ',') {
                out.append(c);
                newline(out, depth);
            } else if (c == ':') out.append(": ");
            else out.append(c);
        }
        return quoted || !stack.isEmpty() || depth != 0 ? source : out.toString();
    }

    /** Validate before formatting, so malformed JSON is never silently repaired in Pretty. */
    private static final class JsonCheck {
        final String text;
        int offset;

        JsonCheck(String text) {
            this.text = text;
        }

        static boolean valid(String text) {
            try {
                JsonCheck check = new JsonCheck(text);
                check.value(0);
                check.space();
                return check.offset == text.length();
            } catch (IllegalArgumentException e) {
                return false;
            }
        }

        void bad() {
            throw new IllegalArgumentException();
        }

        void space() {
            while (offset < text.length() && " \r\n\t".indexOf(text.charAt(offset)) >= 0) offset++;
        }

        boolean take(char c) {
            space();
            if (offset < text.length() && text.charAt(offset) == c) {
                offset++;
                return true;
            }
            return false;
        }

        void value(int depth) {
            if (depth > 128) bad();
            space();
            if (offset >= text.length()) bad();
            char c = text.charAt(offset);
            if (c == '{') {
                offset++;
                if (take('}')) return;
                do {
                    space();
                    string();
                    if (!take(':')) bad();
                    value(depth + 1);
                    if (take('}')) return;
                } while (take(','));
                bad();
            } else if (c == '[') {
                offset++;
                if (take(']')) return;
                do {
                    value(depth + 1);
                    if (take(']')) return;
                } while (take(','));
                bad();
            } else if (c == '"') string();
            else if (c == 't' || c == 'f' || c == 'n') {
                String word = c == 't' ? "true" : c == 'f' ? "false" : "null";
                if (!text.startsWith(word, offset)) bad();
                offset += word.length();
            } else number();
        }

        void string() {
            if (offset >= text.length() || text.charAt(offset++) != '"') bad();
            while (offset < text.length()) {
                char c = text.charAt(offset++);
                if (c == '"') return;
                if (c < 32) bad();
                if (c == '\\') {
                    if (offset >= text.length()) bad();
                    char escape = text.charAt(offset++);
                    if (escape == 'u') {
                        for (int i = 0; i < 4; i++)
                            if (offset >= text.length()
                                    || Character.digit(text.charAt(offset++), 16) < 0) bad();
                    } else if ("\"\\/bfnrt".indexOf(escape) < 0) bad();
                }
            }
            bad();
        }

        boolean digit() {
            return offset < text.length()
                    && text.charAt(offset) >= '0'
                    && text.charAt(offset) <= '9';
        }

        void digits() {
            int start = offset;
            while (digit()) offset++;
            if (offset == start) bad();
        }

        void number() {
            if (offset < text.length() && text.charAt(offset) == '-') offset++;
            if (offset < text.length() && text.charAt(offset) == '0') offset++;
            else digits();
            if (offset < text.length() && text.charAt(offset) == '.') {
                offset++;
                digits();
            }
            if (offset < text.length()
                    && (text.charAt(offset) == 'e' || text.charAt(offset) == 'E')) {
                offset++;
                if (offset < text.length()
                        && (text.charAt(offset) == '+' || text.charAt(offset) == '-')) offset++;
                digits();
            }
        }
    }

    private static void newline(StringBuilder out, int depth) {
        out.append('\n');
        out.append("  ".repeat(Math.min(depth, 64)));
    }

    int count() {
        int length = wire == null ? text.length() : wire.length(),
                step = wire == null ? TEXT_CHUNK : HEX_CHUNK;
        return Math.max(1, (length + step - 1) / step);
    }

    String chunk(int position) {
        if (wire != null)
            try {
                return BodyContent.hexRange(
                        wire.range(position * HEX_CHUNK, HEX_CHUNK), position * HEX_CHUNK);
            } catch (IOException error) {
                return "[Captured body unavailable: " + error.getMessage() + "]";
            }
        int start = position * TEXT_CHUNK, end = Math.min(text.length(), start + TEXT_CHUNK);
        if (start > 0
                && start < text.length()
                && Character.isLowSurrogate(text.charAt(start))
                && Character.isHighSurrogate(text.charAt(start - 1))) start++;
        if (end < text.length()
                && end > 0
                && Character.isHighSurrogate(text.charAt(end - 1))
                && Character.isLowSurrogate(text.charAt(end))) end++;
        return text.substring(start, end);
    }
}

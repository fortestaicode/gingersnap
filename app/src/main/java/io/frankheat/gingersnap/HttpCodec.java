package io.frankheat.gingersnap;

import java.io.*;
import java.net.URI;
import java.nio.charset.*;
import java.util.*;

/** HTTP message representation with file-backed responses and an HTTP/1 wire codec. Duplicate headers (including Set-Cookie) retain their order. */
public final class HttpCodec {
    public static final int MAX_BODY = 8 * 1024 * 1024;
    public static final int MAX_HEAD = 64 * 1024;

    public enum Protocol {
        HTTP_1_1("HTTP/1.1"),
        HTTP_2("HTTP/2");
        public final String text;

        Protocol(String text) {
            this.text = text;
        }

        public static Protocol parse(String text) throws IOException {
            if ("HTTP/2".equals(text) || "HTTP/2.0".equals(text)) return HTTP_2;
            if ("HTTP/1.1".equals(text) || "HTTP/1.0".equals(text)) return HTTP_1_1;
            throw new IOException(
                    "Unsupported HTTP protocol: " + text + ". Use HTTP/1.1 or HTTP/2.");
        }
    }

    public record Header(String name, String value) {}

    public record Head(String line, List<Header> headers) {
        public String get(String name) {
            return header(headers, name);
        }
    }

    public record Request(
            String method,
            URI uri,
            List<Header> headers,
            MessageBody content,
            Protocol protocol,
            List<Header> trailers) {
        public Request(String method, URI uri, List<Header> headers, byte[] body) {
            this(method, uri, headers, MessageBody.of(body), Protocol.HTTP_1_1, List.of());
        }

        public Request(
                String method, URI uri, List<Header> headers, byte[] body, Protocol protocol) {
            this(method, uri, headers, MessageBody.of(body), protocol, List.of());
        }

        public Request(
                String method,
                URI uri,
                List<Header> headers,
                byte[] body,
                Protocol protocol,
                List<Header> trailers) {
            this(method, uri, headers, MessageBody.of(body), protocol, trailers);
        }

        public byte[] body() {
            return content.bytes();
        }

        public Request withProtocol(Protocol value) {
            return new Request(method, uri, headers, content, value, trailers);
        }

        public Request withTrailers(List<Header> value) {
            return new Request(method, uri, headers, content, protocol, List.copyOf(value));
        }

        public String raw() {
            String prefix =
                    method
                            + " "
                            + target(uri)
                            + " "
                            + protocol.text
                            + "\n"
                            + headerText(headers)
                            + "\n";
            try {
                return prefix
                        + new String(content.preview(256 * 1024), StandardCharsets.UTF_8)
                        + (content.length() > 256 * 1024
                                ? "\n[Request preview limited to 256 KiB]"
                                : "");
            } catch (IOException missing) {
                return prefix + "[Captured body unavailable: " + missing.getMessage() + "]";
            }
        }

        public boolean editable() {
            if (!content.omission().isEmpty() || content.length() > 256 * 1024) return false;
            if (!header(headers, "Content-Encoding").isEmpty()
                    && !header(headers, "Content-Encoding").equalsIgnoreCase("identity"))
                return false;
            try {
                byte[] bytes = content.bytes();
                StandardCharsets.UTF_8
                        .newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .decode(java.nio.ByteBuffer.wrap(bytes));
                for (byte b : bytes)
                    if ((b & 255) < 9 || ((b & 255) > 13 && (b & 255) < 32)) return false;
                return true;
            } catch (CharacterCodingException | UncheckedIOException error) {
                return false;
            }
        }
    }

    public record Response(
            int status,
            String reason,
            List<Header> headers,
            MessageBody content,
            Protocol protocol,
            List<Header> trailers) {
        public Response(int status, String reason, List<Header> headers, byte[] body) {
            this(status, reason, headers, MessageBody.of(body), Protocol.HTTP_1_1, List.of());
        }

        public Response(
                int status, String reason, List<Header> headers, byte[] body, Protocol protocol) {
            this(status, reason, headers, MessageBody.of(body), protocol, List.of());
        }

        public Response(
                int status,
                String reason,
                List<Header> headers,
                byte[] body,
                Protocol protocol,
                List<Header> trailers) {
            this(status, reason, headers, MessageBody.of(body), protocol, trailers);
        }

        public byte[] body() {
            return content.bytes();
        }

        public Response withProtocol(Protocol value) {
            return new Response(
                    status,
                    value == Protocol.HTTP_2 ? "" : reason,
                    headers,
                    content,
                    value,
                    trailers);
        }

        public String preview() {
            return messagePreview()
                    + (trailers.isEmpty() ? "" : "\n\n[Trailing headers]\n" + headerText(trailers));
        }

        private String messagePreview() {
            String prefix =
                    protocol.text
                            + " "
                            + status
                            + (reason.isEmpty() ? "" : " " + reason)
                            + "\n"
                            + headerText(headers)
                            + "\n";
            try {
                try (InputStream decoded = BodyContent.decodedStream(content.open(), headers)) {
                    byte[] bytes = readAtMost(decoded, 256 * 1024 + 1);
                    return prefix
                            + BodyContent.preview(
                                    Arrays.copyOf(bytes, Math.min(bytes.length, 256 * 1024)),
                                    headers)
                            + (bytes.length > 256 * 1024
                                    ? "\n[Preview limited to 256 KiB; the complete captured message is available in History]"
                                    : "");
                }
            } catch (IOException e) {
                try {
                    return prefix
                            + "[Unable to decode body: "
                            + e.getMessage()
                            + "; captured bytes below]\n"
                            + BodyContent.preview(content.preview(256 * 1024), List.of());
                } catch (IOException missing) {
                    return prefix + "[Captured body unavailable: " + missing.getMessage() + "]";
                }
            }
        }
    }

    public static String header(List<Header> headers, String name) {
        return headers.stream()
                .filter(h -> h.name.equalsIgnoreCase(name))
                .map(Header::value)
                .findFirst()
                .orElse("");
    }

    public static String headerText(List<Header> headers) {
        StringBuilder out = new StringBuilder();
        for (Header h : headers) out.append(h.name).append(": ").append(h.value).append('\n');
        return out.toString();
    }

    public static String line(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') {
                byte[] data = out.toByteArray();
                int size = data.length;
                if (size > 0 && data[size - 1] == '\r') size--;
                return new String(data, 0, size, StandardCharsets.ISO_8859_1);
            }
            if (out.size() >= 8192) throw new IOException("HTTP line too long");
            out.write(b);
        }
        if (out.size() == 0) return null;
        throw new EOFException("Incomplete HTTP header");
    }

    public static Head readHead(InputStream in) throws IOException {
        String first = line(in);
        if (first == null) throw new EOFException("Connection closed");
        List<Header> headers = new ArrayList<>();
        int size = first.length();
        String item;
        while ((item = line(in)) != null && !item.isEmpty()) {
            size += item.length() + 2;
            if (size > MAX_HEAD || headers.size() >= 200)
                throw new IOException("Headers too large");
            int split = item.indexOf(':');
            if (split <= 0) throw new IOException("Invalid header");
            String name = item.substring(0, split);
            String value = item.substring(split + 1).trim();
            if (!name.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+")
                    || value.indexOf('\r') >= 0
                    || value.indexOf('\0') >= 0) throw new IOException("Invalid header");
            headers.add(new Header(name, value));
        }
        if (item == null) throw new EOFException("Incomplete headers");
        return new Head(first, headers);
    }

    public static byte[] readBody(InputStream in, List<Header> headers, boolean untilClose)
            throws IOException {
        List<Header> cls =
                headers.stream().filter(h -> h.name.equalsIgnoreCase("Content-Length")).toList();
        List<Header> tes =
                headers.stream().filter(h -> h.name.equalsIgnoreCase("Transfer-Encoding")).toList();
        if (cls.size() > 1 || tes.size() > 1 || (!cls.isEmpty() && !tes.isEmpty()))
            throw new IOException("Ambiguous HTTP framing");
        if (!tes.isEmpty()) {
            if (!tes.get(0).value.equalsIgnoreCase("chunked"))
                throw new IOException("Unsupported Transfer-Encoding");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            while (true) {
                String chunk = line(in);
                if (chunk == null) throw new EOFException("Incomplete chunk");
                int length;
                try {
                    length = Integer.parseInt(chunk.split(";", 2)[0].trim(), 16);
                } catch (NumberFormatException e) {
                    throw new IOException("Invalid chunk");
                }
                if (length < 0 || length > MAX_BODY - out.size())
                    throw new IOException("Body exceeds 8 MiB");
                if (length == 0) {
                    int trailerSize = 0;
                    while (true) {
                        String trailer = line(in);
                        if (trailer == null) throw new EOFException("Incomplete trailer");
                        if (trailer.isEmpty()) break;
                        trailerSize += trailer.length();
                        if (trailerSize > MAX_HEAD) throw new IOException("Trailer too large");
                    }
                    return out.toByteArray();
                }
                out.write(exact(in, length));
                if (!"".equals(line(in))) throw new IOException("Invalid chunk terminator");
            }
        }
        if (!cls.isEmpty()) {
            long length;
            try {
                length = Long.parseLong(cls.get(0).value);
            } catch (NumberFormatException e) {
                throw new IOException("Invalid Content-Length");
            }
            if (length < 0 || length > MAX_BODY) throw new IOException("Body exceeds 8 MiB");
            return exact(in, (int) length);
        }
        if (!untilClose) return new byte[0];
        byte[] data = readAtMost(in, MAX_BODY + 1);
        if (data.length > MAX_BODY) throw new IOException("Body exceeds 8 MiB");
        return data;
    }

    static byte[] readAtMost(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(limit, 8192));
        byte[] buffer = new byte[8192];
        while (out.size() < limit) {
            int n = in.read(buffer, 0, Math.min(buffer.length, limit - out.size()));
            if (n == -1) break;
            if (n > 0) out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    private static byte[] exact(InputStream in, int size) throws IOException {
        byte[] result = readAtMost(in, size);
        if (result.length != size) throw new EOFException("Incomplete body");
        return result;
    }

    public static URI uri(String value) throws IOException {
        try {
            URI uri = new URI(value);
            if (!("http".equalsIgnoreCase(uri.getScheme())
                            || "https".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null
                    || uri.getUserInfo() != null
                    || uri.getFragment() != null
                    || uri.getPort() == 0
                    || uri.getPort() > 65535) throw new IllegalArgumentException();
            return uri;
        } catch (Exception e) {
            throw new IOException("Invalid HTTP/HTTPS URL");
        }
    }

    public static String host(URI uri) {
        String host = uri.getHost();
        if (host.contains(":") && !host.startsWith("[")) host = "[" + host + "]";
        return host + (uri.getPort() == -1 ? "" : ":" + uri.getPort());
    }

    public static String target(URI uri) {
        String path = uri.getRawPath();
        return (path == null || path.isEmpty() ? "/" : path)
                + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
    }

    public static Request request(Head head, byte[] body, String tunnelAuthority)
            throws IOException {
        String[] first = head.line.split(" ", 3);
        if (first.length != 3
                || !first[0].matches("[A-Z!#$%&'*+.^_`|~-]+")
                || !first[2].matches("HTTP/1\\.[01]"))
            throw new IOException("Invalid HTTP/1 request");
        String url = first[1];
        if (url.startsWith("/"))
            url =
                    (tunnelAuthority == null
                                    ? "http://" + head.get("Host")
                                    : (tunnelAuthority.startsWith("http://")
                                            ? tunnelAuthority
                                            : "https://" + tunnelAuthority))
                            + url;
        return new Request(first[0], uri(url), List.copyOf(head.headers), body);
    }

    public static Request edit(String url, String raw) throws IOException {
        int split = raw.indexOf("\r\n\r\n");
        int offset = 4;
        if (split < 0) {
            split = raw.indexOf("\n\n");
            offset = 2;
        }
        if (split < 0) throw new IOException("Separate headers and body with a blank line");
        String headerPart = raw.substring(0, split).replace("\r\n", "\n");
        Head head =
                readHead(
                        new ByteArrayInputStream(
                                (headerPart + "\n\n").getBytes(StandardCharsets.ISO_8859_1)));
        String[] first = head.line.split(" ", 3);
        if (first.length != 3
                || !first[0].matches("[A-Z!#$%&'*+.^_`|~-]+")
                || !first[2].matches("HTTP/(?:1\\.[01]|2(?:\\.0)?)"))
            throw new IOException("Invalid HTTP request line. Use HTTP/1.1 or HTTP/2.");
        byte[] body = raw.substring(split + offset).getBytes(StandardCharsets.UTF_8);
        if (body.length > MAX_BODY) throw new IOException("Body exceeds 8 MiB");
        URI endpoint = uri(url);
        String requestTarget = first[1];
        if (requestTarget.startsWith("http://") || requestTarget.startsWith("https://"))
            requestTarget = target(uri(requestTarget));
        if (!requestTarget.startsWith("/") || requestTarget.indexOf('#') >= 0)
            throw new IOException("Use a path and optional query in the HTTP request line");
        // Connection settings choose the server; the request line chooses the path and query.
        URI destination =
                uri(endpoint.getScheme() + "://" + endpoint.getRawAuthority() + requestTarget);
        List<Header> clean = new ArrayList<>(head.headers);
        clean.removeIf(
                h ->
                        h.name.equalsIgnoreCase("Content-Length")
                                || h.name.equalsIgnoreCase("Transfer-Encoding")
                                || h.name.equalsIgnoreCase("Host"));
        clean.add(0, new Header("Host", host(destination)));
        return new Request(
                first[0], destination, List.copyOf(clean), body, Protocol.parse(first[2]));
    }

    public static Request edit(String url, String raw, Request original) throws IOException {
        Request edited = edit(url, raw);
        return original == null
                ? edited
                : new Request(
                        edited.method,
                        edited.uri,
                        edited.headers,
                        original.editable() ? edited.content : original.content,
                        edited.protocol,
                        original.trailers);
    }

    public static List<Header> endToEnd(List<Header> source) {
        Set<String> skip =
                new HashSet<>(
                        Arrays.asList(
                                "connection",
                                "proxy-connection",
                                "keep-alive",
                                "transfer-encoding",
                                "te",
                                "trailer",
                                "upgrade",
                                "proxy-authorization",
                                "proxy-authenticate",
                                "content-length",
                                "expect"));
        for (Header h : source)
            if (h.name.equalsIgnoreCase("Connection"))
                for (String name : h.value.split(","))
                    skip.add(name.trim().toLowerCase(Locale.ROOT));
        return source.stream()
                .filter(h -> !skip.contains(h.name.toLowerCase(Locale.ROOT)))
                .toList();
    }

    public static void writeResponse(OutputStream out, Response response, boolean headRequest)
            throws IOException {
        StringBuilder head =
                new StringBuilder("HTTP/1.1 " + response.status + " " + response.reason + "\r\n");
        for (Header h : endToEnd(response.headers))
            head.append(h.name).append(": ").append(h.value).append("\r\n");
        boolean noBody = headRequest || response.status == 204 || response.status == 304;
        String originalLength = header(response.headers, "Content-Length");
        if (!noBody)
            head.append("Content-Length: ").append(response.content.length()).append("\r\n");
        else if ((headRequest || response.status == 304) && originalLength.matches("[0-9]+"))
            head.append("Content-Length: ").append(originalLength).append("\r\n");
        head.append("Connection: close\r\n\r\n");
        out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
        if (!noBody) response.content.copyTo(out);
        out.flush();
    }

    public static Response error(int status, String message) {
        return new Response(
                status,
                switch (status) {
                    case 400 -> "Bad Request";
                    case 403 -> "Forbidden";
                    case 408 -> "Request Timeout";
                    case 413 -> "Content Too Large";
                    case 417 -> "Expectation Failed";
                    case 500 -> "Internal Server Error";
                    case 503 -> "Service Unavailable";
                    case 504 -> "Gateway Timeout";
                    default -> "Bad Gateway";
                },
                List.of(new Header("Content-Type", "text/plain; charset=utf-8")),
                message.getBytes(StandardCharsets.UTF_8));
    }
}

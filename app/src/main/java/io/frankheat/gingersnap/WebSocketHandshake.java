package io.frankheat.gingersnap;

import io.netty.handler.codec.http.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import static io.frankheat.gingersnap.HttpCodec.*;

/** RFC 6455 HTTP/1 upgrade validation. Negotiated extensions and frame bytes stay untouched. */
final class WebSocketHandshake {
    static boolean token(List<Header> headers, String name, String token) {
        return headers.stream()
                .filter(h -> h.name().equalsIgnoreCase(name))
                .flatMap(h -> Arrays.stream(h.value().split(",")))
                .anyMatch(value -> value.trim().equalsIgnoreCase(token));
    }

    static boolean requested(Request request) {
        return token(request.headers(), "Upgrade", "websocket");
    }

    static String httpTarget(String target, List<Header> headers) {
        if (token(headers, "Upgrade", "websocket")) {
            if (target.regionMatches(true, 0, "ws://", 0, 5))
                return "http://" + target.substring(5);
            if (target.regionMatches(true, 0, "wss://", 0, 6))
                return "https://" + target.substring(6);
        }
        return target;
    }

    private static String single(List<Header> headers, String name) throws IOException {
        List<String> values =
                headers.stream()
                        .filter(h -> h.name().equalsIgnoreCase(name))
                        .map(Header::value)
                        .toList();
        if (values.size() != 1) throw new IOException("WebSocket requires one " + name + " header");
        return values.get(0).trim();
    }

    static void validate(Request request) throws IOException {
        if (request.protocol() != Protocol.HTTP_1_1 || !request.method().equals("GET"))
            throw new IOException(
                    "WebSocket requires an HTTP/1.1 GET upgrade; extended CONNECT is not supported");
        if (!requested(request) || !token(request.headers(), "Connection", "upgrade"))
            throw new IOException("Invalid WebSocket Upgrade/Connection headers");
        if (!single(request.headers(), "Sec-WebSocket-Version").equals("13"))
            throw new IOException("Only WebSocket version 13 is supported");
        String key = single(request.headers(), "Sec-WebSocket-Key");
        try {
            byte[] bytes = Base64.getDecoder().decode(key);
            if (bytes.length != 16 || !Base64.getEncoder().encodeToString(bytes).equals(key))
                throw new IllegalArgumentException();
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid Sec-WebSocket-Key", invalid);
        }
        String length = header(request.headers(), "Content-Length");
        if (request.content().length() != 0
                || !request.trailers().isEmpty()
                || !header(request.headers(), "Transfer-Encoding").isBlank()
                || !length.isBlank() && !length.equals("0"))
            throw new IOException("A WebSocket upgrade cannot include a request body");
    }

    static Request normalized(Request request) throws IOException {
        validate(request);
        List<Header> headers = new ArrayList<>();
        headers.add(
                new Header(
                        "Host",
                        header(request.headers(), "Host").isBlank()
                                ? host(request.uri())
                                : header(request.headers(), "Host")));
        for (Header h : endToEnd(request.headers()))
            if (!h.name().equalsIgnoreCase("Host")) headers.add(h);
        headers.add(new Header("Upgrade", "websocket"));
        headers.add(new Header("Connection", "Upgrade"));
        Request sent = new Request("GET", request.uri(), List.copyOf(headers), new byte[0]);
        validate(sent);
        return sent;
    }

    static String accept(String key) throws IOException {
        try {
            return Base64.getEncoder()
                    .encodeToString(
                            MessageDigest.getInstance("SHA-1")
                                    .digest(
                                            (key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11")
                                                    .getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IOException(
                    "SHA-1 is unavailable for WebSocket handshake validation", unavailable);
        }
    }

    static void validate(Request request, Response response) throws IOException {
        if (response.status() != 101
                || !token(response.headers(), "Upgrade", "websocket")
                || !token(response.headers(), "Connection", "upgrade"))
            throw new IOException(
                    "Server did not return valid WebSocket Upgrade/Connection headers");
        String expected = accept(single(request.headers(), "Sec-WebSocket-Key")),
                actual = single(response.headers(), "Sec-WebSocket-Accept");
        if (!MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.US_ASCII),
                actual.getBytes(StandardCharsets.US_ASCII)))
            throw new IOException("Server returned an invalid Sec-WebSocket-Accept");
        var selected =
                response.headers().stream()
                        .filter(h -> h.name().equalsIgnoreCase("Sec-WebSocket-Protocol"))
                        .map(Header::value)
                        .toList();
        if (selected.size() > 1
                || selected.size() == 1
                        && (selected.get(0).contains(",")
                                || request.headers().stream()
                                        .filter(
                                                h ->
                                                        h.name()
                                                                .equalsIgnoreCase(
                                                                        "Sec-WebSocket-Protocol"))
                                        .flatMap(h -> Arrays.stream(h.value().split(",")))
                                        .map(String::trim)
                                        .noneMatch(selected.get(0).trim()::equals)))
            throw new IOException("Server selected an unrequested WebSocket subprotocol");
        String length = header(response.headers(), "Content-Length");
        if (!header(response.headers(), "Transfer-Encoding").isBlank()
                || !length.isBlank() && !length.equals("0"))
            throw new IOException("A WebSocket 101 response cannot include an HTTP body");
    }

    static FullHttpRequest outbound(Request request) {
        var message =
                new DefaultFullHttpRequest(
                        HttpVersion.HTTP_1_1, HttpMethod.GET, target(request.uri()));
        NettyMessages.add(message.headers(), request.headers());
        return message;
    }

    static FullHttpResponse outbound(Response response) {
        var message =
                new DefaultFullHttpResponse(
                        HttpVersion.HTTP_1_1, HttpResponseStatus.SWITCHING_PROTOCOLS);
        NettyMessages.add(message.headers(), endToEnd(response.headers()));
        message.headers()
                .set(HttpHeaderNames.UPGRADE, "websocket")
                .set(HttpHeaderNames.CONNECTION, "Upgrade");
        return message;
    }
}

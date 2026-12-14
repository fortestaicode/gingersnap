package io.frankheat.gingersnap;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.*;
import io.netty.handler.codec.http2.*;
import java.io.IOException;
import java.util.*;
import static io.frankheat.gingersnap.HttpCodec.*;

/** HTTP/1-style model ↔ protocol objects; framing and HPACK belong to Netty. */
final class NettyMessages {
    static final Set<String> INTERNAL =
            Set.of(
                    "x-http2-stream-id",
                    "x-http2-scheme",
                    "x-http2-path",
                    "x-http2-stream-dependency-id",
                    "x-http2-stream-weight");

    static List<Header> headers(HttpHeaders source) {
        List<Header> result = new ArrayList<>();
        for (var h : source)
            if (!INTERNAL.contains(h.getKey().toLowerCase(Locale.ROOT)))
                result.add(new Header(h.getKey(), h.getValue()));
        return List.copyOf(result);
    }

    private static List<Header> headers(HttpHeaders source, Protocol protocol) {
        return headers(source).stream()
                .filter(
                        h ->
                                protocol != Protocol.HTTP_2
                                        || !h.name().equalsIgnoreCase("Transfer-Encoding"))
                .toList();
    }

    static void add(HttpHeaders to, List<Header> source) {
        for (Header h : source) to.add(h.name(), h.value());
    }

    static Request request(FullHttpRequest message, String authority, Protocol protocol)
            throws IOException {
        if (!message.decoderResult().isSuccess())
            throw new IOException("Invalid HTTP request", message.decoderResult().cause());
        List<Header> headers = headers(message.headers(), protocol);
        Request parsed =
                HttpCodec.request(
                        new Head(
                                message.method().name()
                                        + " "
                                        + WebSocketHandshake.httpTarget(message.uri(), headers)
                                        + " HTTP/1.1",
                                headers),
                        bytes(message.content()),
                        authority);
        validateTrailers(headers(message.trailingHeaders()));
        return new Request(
                parsed.method(),
                parsed.uri(),
                parsed.headers(),
                parsed.body(),
                protocol,
                headers(message.trailingHeaders()));
    }

    static Request request(
            HttpRequest message,
            MessageBody body,
            List<Header> trailers,
            String authority,
            Protocol protocol)
            throws IOException {
        if (!message.decoderResult().isSuccess())
            throw new IOException("Invalid HTTP request", message.decoderResult().cause());
        List<Header> headers = headers(message.headers(), protocol);
        Request head =
                HttpCodec.request(
                        new Head(
                                message.method().name()
                                        + " "
                                        + WebSocketHandshake.httpTarget(message.uri(), headers)
                                        + " HTTP/1.1",
                                headers),
                        new byte[0],
                        authority);
        validateTrailers(trailers);
        return new Request(head.method(), head.uri(), headers, body, protocol, trailers);
    }

    static HttpRequest streamingHead(Request request, Protocol protocol) throws IOException {
        Request wire = normalized(request, protocol);
        var message =
                new DefaultHttpRequest(
                        HttpVersion.HTTP_1_1,
                        HttpMethod.valueOf(wire.method()),
                        target(wire.uri()));
        add(message.headers(), wire.headers());
        if (protocol == Protocol.HTTP_2)
            message.headers()
                    .set(
                            HttpConversionUtil.ExtensionHeaderNames.SCHEME.text(),
                            wire.uri().getScheme());
        else message.headers().set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE);
        return message;
    }

    static Response response(FullHttpResponse message, Protocol protocol) throws IOException {
        if (!message.decoderResult().isSuccess())
            throw new IOException("Invalid upstream response", message.decoderResult().cause());
        validateTrailers(headers(message.trailingHeaders()));
        return new Response(
                message.status().code(),
                protocol == Protocol.HTTP_2 ? "" : message.status().reasonPhrase(),
                headers(message.headers(), protocol),
                bytes(message.content()),
                protocol,
                headers(message.trailingHeaders()));
    }

    static Response responseHead(HttpResponse message, Protocol protocol) throws IOException {
        if (!message.decoderResult().isSuccess())
            throw new IOException("Invalid upstream response", message.decoderResult().cause());
        return new Response(
                message.status().code(),
                protocol == Protocol.HTTP_2 ? "" : message.status().reasonPhrase(),
                headers(message.headers(), protocol),
                new byte[0],
                protocol);
    }

    static HttpResponse streamingHead(Response response, boolean head, Protocol downstream) {
        HttpResponseStatus status =
                response.reason().isEmpty()
                        ? HttpResponseStatus.valueOf(response.status())
                        : new HttpResponseStatus(response.status(), response.reason());
        var message = new DefaultHttpResponse(HttpVersion.HTTP_1_1, status);
        add(message.headers(), endToEnd(response.headers()));
        boolean noBody = head || response.status() == 204 || response.status() == 304;
        String length = header(response.headers(), "Content-Length");
        if (response.status() != 204
                && !(downstream == Protocol.HTTP_2 && !response.trailers().isEmpty())
                && length.matches("[0-9]+"))
            message.headers().set(HttpHeaderNames.CONTENT_LENGTH, length);
        if (downstream == Protocol.HTTP_1_1) {
            String trailers =
                    response.trailers().isEmpty()
                            ? header(response.headers(), "Trailer")
                            : String.join(
                                    ", ", response.trailers().stream().map(Header::name).toList());
            if (!noBody
                    && (response.protocol() == Protocol.HTTP_2
                            || !length.matches("[0-9]+")
                            || !trailers.isEmpty())) {
                HttpUtil.setTransferEncodingChunked(message, true);
                if (!trailers.isEmpty()) message.headers().set(HttpHeaderNames.TRAILER, trailers);
            }
            message.headers().set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE);
        }
        return message;
    }

    private static byte[] bytes(io.netty.buffer.ByteBuf buffer) {
        byte[] bytes = new byte[buffer.readableBytes()];
        buffer.getBytes(buffer.readerIndex(), bytes);
        return bytes;
    }

    static Request normalized(Request request, Protocol protocol) throws IOException {
        List<Header> headers = new ArrayList<>();
        headers.add(
                new Header(
                        protocol == Protocol.HTTP_2 ? "host" : "Host",
                        header(request.headers(), "Host").isBlank()
                                ? host(request.uri())
                                : header(request.headers(), "Host")));
        for (Header h : endToEnd(request.headers()))
            if (!h.name().equalsIgnoreCase("Host"))
                headers.add(
                        new Header(
                                protocol == Protocol.HTTP_2
                                        ? h.name().toLowerCase(Locale.ROOT)
                                        : h.name(),
                                h.value()));
        if (protocol == Protocol.HTTP_2
                && header(request.headers(), "TE").equalsIgnoreCase("trailers"))
            headers.add(new Header("te", "trailers"));
        validateTrailers(request.trailers());
        if (protocol == Protocol.HTTP_1_1 && !request.trailers().isEmpty()) {
            headers.add(new Header("Transfer-Encoding", "chunked"));
            headers.add(
                    new Header(
                            "Trailer",
                            String.join(
                                    ", ", request.trailers().stream().map(Header::name).toList())));
        } else if (request.content().length() > 0
                || Set.of("POST", "PUT", "PATCH").contains(request.method()))
            headers.add(
                    new Header(
                            protocol == Protocol.HTTP_2 ? "content-length" : "Content-Length",
                            Long.toString(request.content().length())));
        return new Request(
                request.method(),
                request.uri(),
                List.copyOf(headers),
                request.content(),
                protocol,
                request.trailers());
    }

    static FullHttpRequest outbound(Request request, Protocol protocol) throws IOException {
        Request wire = normalized(request, protocol);
        var message =
                new DefaultFullHttpRequest(
                        HttpVersion.HTTP_1_1,
                        HttpMethod.valueOf(wire.method()),
                        target(wire.uri()),
                        Unpooled.wrappedBuffer(wire.body()));
        add(message.headers(), wire.headers());
        add(message.trailingHeaders(), wire.trailers());
        if (protocol == Protocol.HTTP_2)
            message.headers()
                    .set(
                            HttpConversionUtil.ExtensionHeaderNames.SCHEME.text(),
                            wire.uri().getScheme());
        else message.headers().set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE);
        return message;
    }

    static FullHttpResponse outbound(Response response, boolean head, Protocol downstream) {
        boolean noBody = head || response.status() == 204 || response.status() == 304;
        HttpResponseStatus status =
                response.reason().isEmpty()
                        ? HttpResponseStatus.valueOf(response.status())
                        : new HttpResponseStatus(response.status(), response.reason());
        var message =
                new DefaultFullHttpResponse(
                        HttpVersion.HTTP_1_1,
                        status,
                        Unpooled.wrappedBuffer(noBody ? new byte[0] : response.body()));
        add(message.headers(), endToEnd(response.headers()));
        String length = header(response.headers(), "Content-Length");
        if (!noBody && !(downstream == Protocol.HTTP_2 && !response.trailers().isEmpty()))
            HttpUtil.setContentLength(message, response.body().length);
        else if ((head || response.status() == 304) && length.matches("[0-9]+"))
            message.headers().set(HttpHeaderNames.CONTENT_LENGTH, length);
        if (!noBody && !response.trailers().isEmpty()) {
            add(message.trailingHeaders(), response.trailers());
            if (downstream == Protocol.HTTP_1_1) {
                HttpUtil.setTransferEncodingChunked(message, true);
                message.headers()
                        .set(
                                HttpHeaderNames.TRAILER,
                                String.join(
                                        ", ",
                                        response.trailers().stream().map(Header::name).toList()));
            }
        }
        if (downstream == Protocol.HTTP_1_1)
            message.headers().set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE);
        return message;
    }

    static void validateTrailers(List<Header> trailers) throws IOException {
        for (Header h : trailers)
            if (Set.of(
                                    "host",
                                    "content-length",
                                    "transfer-encoding",
                                    "connection",
                                    "te",
                                    "trailer",
                                    "authorization",
                                    "proxy-authorization")
                            .contains(h.name().toLowerCase(Locale.ROOT))
                    || h.name().startsWith(":"))
                throw new IOException("Invalid trailing header: " + h.name());
    }

    static Http2FrameCodec h2(boolean server) {
        Http2Settings settings =
                new Http2Settings()
                        .maxConcurrentStreams(64)
                        .maxHeaderListSize(MAX_HEAD)
                        .initialWindowSize(65535);
        if (!server) settings.pushEnabled(false);
        return (server ? Http2FrameCodecBuilder.forServer() : Http2FrameCodecBuilder.forClient())
                .initialSettings(settings)
                .validateHeaders(true)
                .build();
    }
}

package io.frankheat.gingersnap;

import io.netty.channel.*;
import io.netty.handler.codec.http.*;
import io.netty.handler.timeout.ReadTimeoutException;
import io.netty.util.ReferenceCountUtil;
import java.io.*;
import java.net.SocketTimeoutException;
import java.util.*;
import java.util.concurrent.*;
import static io.frankheat.gingersnap.HttpCodec.*;

/** Captures response chunks without aggregating the entire entity in memory. */
final class UpstreamResponseCapture extends ChannelInboundHandlerAdapter {
    static final class Incomplete extends IOException {
        final Response response;

        Incomplete(Response response, String message, Throwable cause) {
            super(message, cause);
            this.response = response;
        }
    }

    private final java.util.function.BooleanSupplier mayOmit;
    private long received;
    private boolean omitted;
    private final Protocol protocol;
    private final boolean headRequest;
    private Response head;
    private MessageBody.Builder body;
    private MessageBody captured;
    private List<Header> trailers = List.of();
    private boolean ended;

    UpstreamResponseCapture(Protocol protocol) {
        this(protocol, false);
    }

    UpstreamResponseCapture(Protocol protocol, boolean headRequest) {
        this(protocol, headRequest, () -> false);
    }

    UpstreamResponseCapture(
            Protocol protocol, boolean headRequest, java.util.function.BooleanSupplier mayOmit) {
        this.protocol = protocol;
        this.headRequest = headRequest;
        this.mayOmit = mayOmit;
    }

    boolean hasHead() {
        return head != null;
    }

    void deadline(Channel channel, CompletableFuture<Response> result, long seconds) {
        // Finish the partial capture on its event loop before closing the channel.
        var timeout =
                channel.eventLoop()
                        .schedule(
                                () -> {
                                    if (!result.isDone()) {
                                        result.completeExceptionally(
                                                failure(
                                                        new SocketTimeoutException(
                                                                "Gingersnap response time limit exceeded ("
                                                                        + seconds
                                                                        + " seconds)")));
                                        channel.close();
                                    }
                                },
                                seconds,
                                TimeUnit.SECONDS);
        result.whenComplete((response, error) -> timeout.cancel(false));
    }

    @Override
    public void channelRead(ChannelHandlerContext context, Object message) {
        try {
            if (message instanceof HttpResponse response && response.status().code() >= 200) {
                if (head != null) throw new IOException("Multiple final upstream responses");
                head = NettyMessages.responseHead(response, protocol);
                body = new MessageBody.Builder();
            }
            if (head != null && message instanceof HttpContent content) {
                if (!content.decoderResult().isSuccess())
                    throw new IOException(
                            "Invalid upstream response content", content.decoderResult().cause());
                received += content.content().readableBytes();
                if (!omitted) {
                    try {
                        if (mayOmit.getAsBoolean() && StorageGuard.paused())
                            throw new StorageGuard.Unavailable();
                        body.append(content.content());
                    } catch (IOException storage) {
                        if (!mayOmit.getAsBoolean() || !StorageGuard.spaceFailure(storage))
                            throw storage;
                        omit(storage);
                    }
                }
                if (content instanceof LastHttpContent last) {
                    trailers = NettyMessages.headers(last.trailingHeaders());
                    NettyMessages.validateTrailers(trailers);
                    if (!omitted)
                        try {
                            captured = body.finish();
                        } catch (IOException storage) {
                            if (!mayOmit.getAsBoolean() || !StorageGuard.spaceFailure(storage))
                                throw storage;
                            omit(storage);
                        }
                    ended = true;
                }
            }
            context.fireChannelRead(message);
        } catch (Exception error) {
            ReferenceCountUtil.release(message);
            context.fireExceptionCaught(error);
        }
    }

    private void omit(IOException storage) {
        StorageGuard.report(storage);
        omitted = true;
        body.close();
        captured = MessageBody.omitted();
    }

    Response response() throws IOException {
        if (head == null || !ended) throw new EOFException("Upstream response has not completed");
        if (!headRequest
                && head.status() != 204
                && head.status() != 304
                && header(head.headers(), "Transfer-Encoding").isBlank()) {
            String length = header(head.headers(), "Content-Length");
            if (!length.isBlank())
                try {
                    if (Long.parseLong(length) != received)
                        throw new IOException(
                                "Response Content-Length does not match received bytes");
                } catch (NumberFormatException error) {
                    throw new IOException("Invalid response Content-Length", error);
                }
        }
        return new Response(
                head.status(), head.reason(), head.headers(), captured, protocol, trailers);
    }

    @Override
    public void channelInactive(ChannelHandlerContext context) throws Exception {
        try {
            context.fireChannelInactive();
        } finally {
            if (body != null) body.close();
        }
    }

    @Override
    public void handlerRemoved(ChannelHandlerContext context) {
        if (body != null) body.close();
    }

    IOException failure(Throwable cause) {
        if (cause instanceof Incomplete incomplete) return incomplete;
        if (head == null)
            return cause instanceof IOException error
                    ? error
                    : new IOException(
                            cause.getMessage() == null
                                    ? cause.getClass().getSimpleName()
                                    : cause.getMessage(),
                            cause);
        MessageBody bytes = MessageBody.of(new byte[0]);
        try {
            if (captured != null) bytes = captured;
            else if (body != null) bytes = captured = body.finish();
        } catch (IOException storage) {
            cause.addSuppressed(storage);
            try {
                if (body != null) bytes = captured = body.finish();
            } catch (IOException missing) {
                cause.addSuppressed(missing);
            }
        }
        Response response =
                new Response(
                        head.status(), head.reason(), head.headers(), bytes, protocol, trailers);
        long expected = -1;
        if (!headRequest && head.status() != 204 && head.status() != 304)
            try {
                expected = Long.parseLong(header(head.headers(), "Content-Length"));
            } catch (NumberFormatException ignored) {
            }
        boolean chunked =
                header(head.headers(), "Transfer-Encoding")
                        .toLowerCase(Locale.ROOT)
                        .contains("chunked");
        Throwable detail = cause;
        while (detail.getCause() != null) detail = detail.getCause();
        String reason =
                detail instanceof ReadTimeoutException
                        ? "Upstream read timed out"
                        : detail.getMessage();
        if (reason == null
                || reason.isBlank()
                || reason.contains("Channel closed while still aggregating")
                || reason.contains("Upstream stream closed"))
            reason =
                    chunked
                            ? "Connection closed before the terminating chunk/trailers"
                            : protocol == Protocol.HTTP_2
                                    ? "HTTP/2 stream closed before END_STREAM"
                                    : "Connection closed before the response completed";
        String received =
                expected >= 0 && !chunked
                        ? bytes.length() + " of " + expected + " body bytes"
                        : bytes.length() + " body bytes";
        return new Incomplete(
                response,
                "Incomplete upstream response ("
                        + protocol.text
                        + " "
                        + head.status()
                        + "): received "
                        + received
                        + ". "
                        + reason,
                cause);
    }
}

package io.frankheat.gingersnap;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.*;
import io.netty.channel.group.*;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.*;
import io.netty.handler.codec.http2.*;
import io.netty.handler.ssl.SslHandler;
import io.netty.handler.ssl.NotSslRecordException;
import io.netty.handler.timeout.IdleStateHandler;
import io.netty.handler.timeout.IdleStateEvent;
import io.netty.util.concurrent.*;
import io.netty.util.ReferenceCountUtil;
import javax.net.ssl.SSLEngine;
import java.io.*;
import java.net.*;
import java.util.concurrent.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.*;
import static io.frankheat.gingersnap.HttpCodec.*;

/** HTTP proxy server: HTTP/1, CONNECT + TLS/ALPN, and independent HTTP/2 stream pipelines. */
final class ProxyServer implements AutoCloseable {
    interface Delivery {
        CompletableFuture<Void> send(Response response);

        CompletableFuture<Void> start(Response head);

        CompletableFuture<Void> content(byte[] bytes, List<Header> trailers, boolean last);

        void abort();

        void onClosed(Runnable action);

        boolean open();

        default boolean upgraded() {
            return false;
        }

        default CompletableFuture<Void> upgrade(Response head, WebSocketTunnel tunnel) {
            var failed = new CompletableFuture<Void>();
            failed.completeExceptionally(
                    new IOException("This connection does not support WebSocket upgrades"));
            return failed;
        }
    }

    private final CertificateAuthority ca;
    private final BiConsumer<Request, Delivery> incoming;
    private final Consumer<String> errors;
    private BiConsumer<Request, Throwable> incomplete = (request, error) -> {};

    void onIncomplete(BiConsumer<Request, Throwable> listener) {
        incomplete = listener;
    }

    private final EventLoopGroup accept =
            new NioEventLoopGroup(1, new DefaultThreadFactory("gingersnap-accept", true));
    private final EventLoopGroup io =
            new NioEventLoopGroup(2, new DefaultThreadFactory("gingersnap-client", true));
    private final ChannelGroup channels = new DefaultChannelGroup(GlobalEventExecutor.INSTANCE);
    private Channel server;
    private boolean retired;
    private volatile boolean closing;
    private final java.util.concurrent.atomic.AtomicBoolean resourcesClosed =
            new java.util.concurrent.atomic.AtomicBoolean();
    private Runnable drained = () -> {};
    private final long idleMillis;
    private final java.util.concurrent.Semaphore receiving = new java.util.concurrent.Semaphore(64);
    private String address = ProxyListenAddress.LOCAL;
    private ServerBootstrap bootstrap;
    private int boundPort;
    private volatile boolean acceptPaused;

    ProxyServer(
            CertificateAuthority ca,
            BiConsumer<Request, Delivery> incoming,
            Consumer<String> errors) {
        this(ca, incoming, errors, 180_000);
    }

    ProxyServer(
            CertificateAuthority ca,
            BiConsumer<Request, Delivery> incoming,
            Consumer<String> errors,
            long idleMillis) {
        this.ca = ca;
        this.incoming = incoming;
        this.errors = errors;
        this.idleMillis = idleMillis;
    }

    void start(int port) throws IOException {
        start(port, ProxyListenAddress.LOCAL);
    }

    void start(int port, String address) throws IOException {
        this.address = ProxyListenAddress.validate(address);
        try {
            bootstrap =
                    new ServerBootstrap()
                            .group(accept, io)
                            .channel(NioServerSocketChannel.class)
                            .option(ChannelOption.SO_REUSEADDR, true)
                            .option(ChannelOption.SO_BACKLOG, 64)
                            .childOption(ChannelOption.TCP_NODELAY, true)
                            .childHandler(
                                    new ChannelInitializer<Channel>() {
                                        protected void initChannel(Channel channel) {
                                            if (!register(channel)) return;
                                            channel.pipeline()
                                                    .addLast(
                                                            "timeout",
                                                            new IdleStateHandler(
                                                                    0,
                                                                    0,
                                                                    idleMillis,
                                                                    TimeUnit.MILLISECONDS))
                                                    .addLast(
                                                            "idle-close",
                                                            new ChannelInboundHandlerAdapter() {
                                                                @Override
                                                                public void userEventTriggered(
                                                                        ChannelHandlerContext
                                                                                context,
                                                                        Object event) {
                                                                    if (event
                                                                            instanceof
                                                                            IdleStateEvent)
                                                                        context.close();
                                                                    else
                                                                        context
                                                                                .fireUserEventTriggered(
                                                                                        event);
                                                                }
                                                            });
                                            cleartext(channel);
                                        }
                                    });
            bind(port);
        } catch (Exception e) {
            close();
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new IOException("Cannot start proxy: " + e.getMessage(), e);
        }
    }

    private void bind(int port) throws IOException {
        try {
            server = bootstrap.bind(InetAddress.getByName(address), port).sync().channel();
            boundPort = ((InetSocketAddress) server.localAddress()).getPort();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Proxy binding interrupted", e);
        } catch (Exception e) {
            throw new IOException("Cannot bind proxy: " + e.getMessage(), e);
        }
    }

    // Release only the listening socket when changing to/from the wildcard address.
    // Accepted connections stay alive, and the old listener can be restored on failure.
    void pauseAccept() {
        acceptPaused = true;
        closeListener();
    }

    void resumeAccept() throws IOException {
        try {
            bind(boundPort);
        } finally {
            acceptPaused = false;
        }
    }

    int port() {
        return boundPort == 0 ? -1 : boundPort;
    }

    boolean running() {
        return server != null && (server.isActive() || acceptPaused);
    }

    private ChannelInitializer<Channel> streams(String authority) {
        return new ChannelInitializer<Channel>() {
            protected void initChannel(Channel stream) {
                stream.pipeline()
                        .addLast(
                                new Http2StreamFrameToHttpObjectCodec(true),
                                new io.netty.handler.stream.ChunkedWriteHandler(),
                                new Requests(authority, Protocol.HTTP_2));
            }
        };
    }

    private void h2(Channel channel, String authority) {
        channel.pipeline()
                .addLast("h2", NettyMessages.h2(true))
                .addLast("streams", new Http2MultiplexHandler(streams(authority)));
    }

    private void http1(Channel channel, String authority) {
        channel.pipeline().addLast("http1", new HttpServerCodec(8192, MAX_HEAD, 8192));
        channel.pipeline()
                .addLast("file-writer", new io.netty.handler.stream.ChunkedWriteHandler())
                .addLast("requests", new Requests(authority, Protocol.HTTP_1_1));
    }

    private void cleartext(Channel channel) {
        HttpServerCodec codec = new HttpServerCodec(8192, MAX_HEAD, 8192);
        HttpServerUpgradeHandler upgrade =
                new HttpServerUpgradeHandler(
                        codec,
                        protocol -> {
                            if (!Http2CodecUtil.HTTP_UPGRADE_PROTOCOL_NAME
                                    .toString()
                                    .contentEquals(protocol)) return null;
                            return new Http2ServerUpgradeCodec(
                                    NettyMessages.h2(true),
                                    new Http2MultiplexHandler(streams(null)));
                        },
                        MAX_BODY);
        channel.pipeline()
                .addLast(
                        "cleartext",
                        new CleartextHttp2ServerUpgradeHandler(
                                codec,
                                upgrade,
                                new ChannelInitializer<Channel>() {
                                    protected void initChannel(Channel channel) {
                                        h2(channel, null);
                                    }
                                }))
                .addLast("file-writer", new io.netty.handler.stream.ChunkedWriteHandler())
                .addLast("requests", new Requests(null, Protocol.HTTP_1_1));
    }

    private final class Requests extends SimpleChannelInboundHandler<HttpObject> {
        final String authority;
        final Protocol protocol;
        boolean received, permit, failed, reported;
        HttpRequest head;
        MessageBody.Builder capture;
        io.netty.util.concurrent.ScheduledFuture<?> deadline;

        Requests(String authority, Protocol protocol) {
            this.authority = authority;
            this.protocol = protocol;
        }

        protected void channelRead0(ChannelHandlerContext context, HttpObject message) {
            if (received || failed) {
                context.close();
                return;
            }
            try {
                if (message instanceof HttpRequest value) {
                    if (head != null) throw new IOException("A request body is still in progress");
                    if (!value.decoderResult().isSuccess())
                        throw new IOException(
                                "Invalid HTTP request", value.decoderResult().cause());
                    if (!receiving.tryAcquire()) {
                        reject(context, 503, "Too many request uploads are being received");
                        return;
                    }
                    permit = true;
                    head =
                            new DefaultHttpRequest(
                                    value.protocolVersion(), value.method(), value.uri());
                    head.headers().set(value.headers());
                    head.headers().remove(HttpHeaderNames.PROXY_AUTHORIZATION);
                    if (!head.method().equals(HttpMethod.CONNECT))
                        NettyMessages.request(
                                head, MessageBody.of(new byte[0]), List.of(), authority, protocol);
                    else if (authority != null || protocol != Protocol.HTTP_1_1)
                        throw new IOException(
                                "Extended CONNECT/WebSocket streams are not supported");
                    if (head.headers().getAll(HttpHeaderNames.EXPECT).stream()
                            .anyMatch(valueText -> !valueText.equalsIgnoreCase("100-continue"))) {
                        reject(context, 417, "Unsupported request expectation");
                        return;
                    }
                    if (HttpUtil.is100ContinueExpected(head))
                        context.writeAndFlush(
                                new DefaultFullHttpResponse(
                                        HttpVersion.HTTP_1_1, HttpResponseStatus.CONTINUE));
                    capture = new MessageBody.Builder();
                    context.pipeline()
                            .addBefore(
                                    context.name(),
                                    "upload-idle",
                                    new io.netty.handler.timeout.ReadTimeoutHandler(30));
                    deadline =
                            context.executor()
                                    .schedule(
                                            () ->
                                                    reject(
                                                            context,
                                                            408,
                                                            "Request upload exceeded the 300 second receiving limit"),
                                            300,
                                            TimeUnit.SECONDS);
                }
                if (message instanceof HttpContent content) {
                    if (head == null) throw new IOException("Request headers are missing");
                    if (!content.decoderResult().isSuccess())
                        throw new IOException(
                                "Invalid request body framing", content.decoderResult().cause());
                    MessageBody body;
                    try {
                        capture.append(content.content());
                        body = content instanceof LastHttpContent ? capture.finish() : null;
                    } catch (IOException storage) {
                        reject(
                                context,
                                StorageGuard.spaceFailure(storage) ? 507 : 500,
                                "Cannot store request body: " + storage.getMessage());
                        return;
                    }
                    if (content instanceof LastHttpContent last) {
                        var trailers = NettyMessages.headers(last.trailingHeaders());
                        NettyMessages.validateTrailers(trailers);
                        long length = HttpUtil.getContentLength(head, -1);
                        if (length >= 0 && length != body.length())
                            throw new IOException(
                                    "Request Content-Length does not match received bytes");
                        received = true;
                        release(context);
                        if (head.method().equals(HttpMethod.CONNECT)) {
                            if (body.length() != 0)
                                throw new IOException("Invalid CONNECT request body");
                            var tunnel =
                                    new DefaultFullHttpRequest(
                                            head.protocolVersion(), head.method(), head.uri());
                            tunnel.headers().set(head.headers());
                            try {
                                connect(context, tunnel);
                            } finally {
                                tunnel.release();
                            }
                            return;
                        }
                        Request request =
                                NettyMessages.request(head, body, trailers, authority, protocol);
                        handle(context, request);
                    }
                }
            } catch (Exception error) {
                reject(
                        context,
                        400,
                        "Receiving request: "
                                + (error.getMessage() == null
                                        ? error.getClass().getSimpleName()
                                        : error.getMessage()));
            }
        }

        private void release(ChannelHandlerContext context) {
            if (permit) {
                permit = false;
                receiving.release();
            }
            if (deadline != null) {
                deadline.cancel(false);
                deadline = null;
            }
            if (context.pipeline().get("upload-idle") != null)
                context.pipeline().remove("upload-idle");
        }

        private void reject(ChannelHandlerContext context, int status, String message) {
            if (failed) return;
            failed = true;
            report(new IOException(message));
            release(context);
            if (capture != null) capture.close();
            context.writeAndFlush(NettyMessages.outbound(error(status, message), false, protocol))
                    .addListener(ChannelFutureListener.CLOSE);
        }

        private void report(Throwable cause) {
            if (reported
                    || received
                    || head == null
                    || capture == null
                    || head.method().equals(HttpMethod.CONNECT)) return;
            reported = true;
            try {
                MessageBody body = capture.finish();
                long expected = HttpUtil.getContentLength(head, -1);
                String detail =
                        "Request upload incomplete: received "
                                + body.length()
                                + (expected >= 0 ? " of " + expected : "")
                                + " body bytes. "
                                + cause.getMessage();
                Throwable error =
                        cause instanceof EOFException
                                ? new EOFException(detail)
                                : new IOException(detail, cause);
                incomplete.accept(
                        NettyMessages.request(head, body, List.of(), authority, protocol), error);
            } catch (Exception storage) {
                errors.accept("Saving incomplete request upload: " + storage.getMessage());
            }
        }

        @Override
        public void channelInactive(ChannelHandlerContext context) {
            report(
                    closing
                            ? new IOException("Proxy stopped while receiving request")
                            : new EOFException(
                                    "Browser connection closed before upload completed"));
            release(context);
            if (capture != null) capture.close();
            context.fireChannelInactive();
        }

        private void handle(ChannelHandlerContext context, Request request) {
            try {
                if (WebSocketHandshake.requested(request))
                    context.channel().config().setAutoRead(false);
                incoming.accept(
                        request,
                        new Delivery() {
                            final AtomicBoolean begun = new AtomicBoolean();
                            volatile boolean noBody, upgraded;

                            private CompletableFuture<Void> rejected(String message) {
                                CompletableFuture<Void> future = new CompletableFuture<>();
                                future.completeExceptionally(new IOException(message));
                                return future;
                            }

                            private CompletableFuture<Void> write(Object message, boolean last) {
                                CompletableFuture<Void> sent = new CompletableFuture<>();
                                try {
                                    context.executor()
                                            .execute(
                                                    () -> {
                                                        if (!context.channel().isActive()) {
                                                            ReferenceCountUtil.release(message);
                                                            sent.completeExceptionally(
                                                                    new EOFException(
                                                                            "Browser stream closed"));
                                                            return;
                                                        }
                                                        context.writeAndFlush(message)
                                                                .addListener(
                                                                        f -> {
                                                                            if (f.isSuccess())
                                                                                sent.complete(null);
                                                                            else
                                                                                sent
                                                                                        .completeExceptionally(
                                                                                                f
                                                                                                        .cause());
                                                                            if (last
                                                                                    && protocol
                                                                                            == Protocol
                                                                                                    .HTTP_1_1)
                                                                                context.close();
                                                                        });
                                                    });
                                } catch (RejectedExecutionException error) {
                                    ReferenceCountUtil.release(message);
                                    sent.completeExceptionally(error);
                                }
                                return sent;
                            }

                            public CompletableFuture<Void> send(Response response) {
                                return start(response)
                                        .thenCompose(
                                                unused -> {
                                                    if (noBody)
                                                        return content(
                                                                new byte[0], List.of(), true);
                                                    try {
                                                        var last =
                                                                new DefaultLastHttpContent(
                                                                        Unpooled.EMPTY_BUFFER);
                                                        NettyMessages.add(
                                                                last.trailingHeaders(),
                                                                response.trailers());
                                                        return write(
                                                                new HttpChunkedInput(
                                                                        new io.netty.handler.stream
                                                                                .ChunkedStream(
                                                                                response.content()
                                                                                        .open(),
                                                                                64 * 1024),
                                                                        last),
                                                                true);
                                                    } catch (Exception error) {
                                                        abort();
                                                        return rejected(
                                                                "Cannot read captured response: "
                                                                        + error.getMessage());
                                                    }
                                                });
                            }

                            public CompletableFuture<Void> start(Response head) {
                                if (!begun.compareAndSet(false, true))
                                    return rejected("Response already started");
                                noBody =
                                        request.method().equals("HEAD")
                                                || head.status() == 204
                                                || head.status() == 304;
                                return write(
                                        NettyMessages.streamingHead(
                                                head, request.method().equals("HEAD"), protocol),
                                        false);
                            }

                            public CompletableFuture<Void> content(
                                    byte[] bytes, List<Header> trailers, boolean last) {
                                if (!begun.get()) return rejected("Response headers are missing");
                                if (last) {
                                    var content =
                                            new DefaultLastHttpContent(
                                                    Unpooled.wrappedBuffer(
                                                            noBody ? new byte[0] : bytes));
                                    if (!noBody)
                                        NettyMessages.add(content.trailingHeaders(), trailers);
                                    return write(content, true);
                                }
                                return noBody || bytes.length == 0
                                        ? CompletableFuture.completedFuture(null)
                                        : write(
                                                new DefaultHttpContent(
                                                        Unpooled.wrappedBuffer(bytes)),
                                                false);
                            }

                            public boolean upgraded() {
                                return upgraded;
                            }

                            public CompletableFuture<Void> upgrade(
                                    Response head, WebSocketTunnel tunnel) {
                                CompletableFuture<Void> ready = new CompletableFuture<>();
                                context.executor()
                                        .execute(
                                                () -> {
                                                    if (protocol != Protocol.HTTP_1_1
                                                            || !context.channel().isActive()
                                                            || !begun.compareAndSet(false, true)) {
                                                        ready.completeExceptionally(
                                                                new EOFException(
                                                                        "Browser connection cannot be upgraded"));
                                                        return;
                                                    }
                                                    upgraded = true;
                                                    context.writeAndFlush(
                                                                    WebSocketHandshake.outbound(
                                                                            head))
                                                            .addListener(
                                                                    write -> {
                                                                        if (!write.isSuccess()) {
                                                                            ready
                                                                                    .completeExceptionally(
                                                                                            write
                                                                                                    .cause());
                                                                            tunnel.close();
                                                                            return;
                                                                        }
                                                                        tunnel.attach(
                                                                                        context
                                                                                                .channel(),
                                                                                        () -> {
                                                                                            for (String
                                                                                                    name :
                                                                                                            List
                                                                                                                    .of(
                                                                                                                            "requests",
                                                                                                                            "file-writer",
                                                                                                                            "cleartext",
                                                                                                                            "timeout",
                                                                                                                            "idle-close"))
                                                                                                if (context.pipeline()
                                                                                                                .get(
                                                                                                                        name)
                                                                                                        != null)
                                                                                                    context.pipeline()
                                                                                                            .remove(
                                                                                                                    name);
                                                                                            // Cleartext h2c setup inserts HTTP handlers with generated names.
                                                                                            for (var
                                                                                                    handler :
                                                                                                            List
                                                                                                                    .copyOf(
                                                                                                                            context.pipeline()
                                                                                                                                    .toMap()
                                                                                                                                    .values()))
                                                                                                if (handler
                                                                                                                instanceof
                                                                                                                HttpServerUpgradeHandler
                                                                                                        || handler
                                                                                                                instanceof
                                                                                                                HttpServerCodec)
                                                                                                    context.pipeline()
                                                                                                            .remove(
                                                                                                                    handler);
                                                                                        })
                                                                                .whenComplete(
                                                                                        (unused,
                                                                                                error) -> {
                                                                                            if (error
                                                                                                    == null)
                                                                                                ready
                                                                                                        .complete(
                                                                                                                null);
                                                                                            else
                                                                                                ready
                                                                                                        .completeExceptionally(
                                                                                                                error);
                                                                                        });
                                                                    });
                                                });
                                return ready;
                            }

                            public void abort() {
                                context.close();
                            }

                            public void onClosed(Runnable action) {
                                context.channel().closeFuture().addListener(f -> action.run());
                            }

                            public boolean open() {
                                return context.channel().isActive();
                            }
                        });
            } catch (Exception e) {
                context.writeAndFlush(
                                NettyMessages.outbound(error(400, e.getMessage()), false, protocol))
                        .addListener(ChannelFutureListener.CLOSE);
            }
        }

        public void userEventTriggered(ChannelHandlerContext context, Object event) {
            if (event instanceof Http2ResetFrame) context.close();
            else context.fireUserEventTriggered(event);
        }

        public void exceptionCaught(ChannelHandlerContext context, Throwable error) {
            reject(
                    context,
                    error instanceof io.netty.handler.timeout.ReadTimeoutException ? 408 : 400,
                    "Request upload failed: "
                            + (error.getMessage() == null
                                    ? error.getClass().getSimpleName()
                                    : error.getMessage()));
        }
    }

    private void connect(ChannelHandlerContext context, FullHttpRequest request) {
        try {
            URI destination = uri("https://" + request.uri());
            if (!target(destination).equals("/") || request.content().isReadable())
                throw new IOException("Invalid CONNECT request");
            String authority = host(destination);
            FullHttpResponse established =
                    new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK);
            HttpUtil.setContentLength(established, 0);
            context.writeAndFlush(established)
                    .addListener(
                            write -> {
                                if (!write.isSuccess()) {
                                    context.close();
                                    return;
                                }
                                Channel channel = context.channel();
                                java.util.List<String> previous = channel.pipeline().names();
                                channel.pipeline()
                                        .addLast(
                                                "connect-protocol",
                                                new io.netty.handler.codec.ByteToMessageDecoder() {
                                                    io.netty.util.concurrent.ScheduledFuture<?>
                                                            deadline;

                                                    public void handlerAdded(
                                                            ChannelHandlerContext context) {
                                                        deadline =
                                                                context.executor()
                                                                        .schedule(
                                                                                () -> {
                                                                                    context.close();
                                                                                },
                                                                                15,
                                                                                TimeUnit.SECONDS);
                                                    }

                                                    protected void handlerRemoved0(
                                                            ChannelHandlerContext context) {
                                                        if (deadline != null)
                                                            deadline.cancel(false);
                                                    }

                                                    protected void decode(
                                                            ChannelHandlerContext context,
                                                            io.netty.buffer.ByteBuf bytes,
                                                            java.util.List<Object> output)
                                                            throws Exception {
                                                        if (bytes.readableBytes() < 5) return;
                                                        if (SslHandler.isEncrypted(bytes)) {
                                                            tls(channel, destination, authority);
                                                        } else if (bytes.getByte(
                                                                                bytes.readerIndex())
                                                                        == 'G'
                                                                && bytes.getByte(
                                                                                bytes.readerIndex()
                                                                                        + 1)
                                                                        == 'E'
                                                                && bytes.getByte(
                                                                                bytes.readerIndex()
                                                                                        + 2)
                                                                        == 'T'
                                                                && bytes.getByte(
                                                                                bytes.readerIndex()
                                                                                        + 3)
                                                                        == ' ') {
                                                            http1(channel, "http://" + authority);
                                                        } else {
                                                            errors.accept(
                                                                    "TLS handshake ("
                                                                            + authority
                                                                            + "): Client sent non-TLS data");
                                                            context.close();
                                                            return;
                                                        }
                                                        context.pipeline().remove(this);
                                                    }

                                                    public void channelInactive(
                                                            ChannelHandlerContext context)
                                                            throws Exception {
                                                        if (deadline != null)
                                                            deadline.cancel(false);
                                                        super.channelInactive(context);
                                                    }

                                                    public void exceptionCaught(
                                                            ChannelHandlerContext context,
                                                            Throwable error) {
                                                        if (!closing && !transportClosed(error))
                                                            errors.accept(
                                                                    "CONNECT negotiation ("
                                                                            + authority
                                                                            + "): "
                                                                            + tlsFailure(error));
                                                        context.close();
                                                    }
                                                });
                                for (String name : previous)
                                    if (!name.equals("timeout")
                                            && !name.equals("idle-close")
                                            && channel.pipeline().get(name) != null)
                                        channel.pipeline().remove(name);
                            });
        } catch (Exception error) {
            context.writeAndFlush(
                            NettyMessages.outbound(
                                    HttpCodec.error(400, "CONNECT: " + error.getMessage()),
                                    false,
                                    Protocol.HTTP_1_1))
                    .addListener(ChannelFutureListener.CLOSE);
        }
    }

    private void tls(Channel channel, URI destination, String authority) throws Exception {
        SSLEngine engine = ca.context(destination.getHost()).createSSLEngine();
        TlsSupport.configure(engine, false, "h2", "http/1.1");
        SslHandler ssl = new SslHandler(engine);
        ssl.setHandshakeTimeoutMillis(15000);
        channel.pipeline()
                .addLast("tls", ssl)
                .addLast(
                        "tlsErrors",
                        new ChannelInboundHandlerAdapter() {
                            public void exceptionCaught(
                                    ChannelHandlerContext context, Throwable error) {
                                context.close();
                            }
                        });
        ssl.handshakeFuture()
                .addListener(
                        handshake -> {
                            if (!handshake.isSuccess()) {
                                Throwable cause = handshake.cause();
                                if (!closing && !transportClosed(cause))
                                    errors.accept(
                                            "TLS handshake ("
                                                    + authority
                                                    + "): "
                                                    + tlsFailure(cause));
                                channel.close();
                                return;
                            }
                            channel.pipeline().remove("tlsErrors");
                            try {
                                if (TlsSupport.protocol(engine).equals("h2"))
                                    h2(channel, authority);
                                else http1(channel, authority);
                            } catch (Exception error) {
                                errors.accept(
                                        "TLS negotiation ("
                                                + authority
                                                + "): "
                                                + tlsFailure(error));
                                channel.close();
                            }
                        });
    }

    static boolean transportClosed(Throwable cause) {
        for (Throwable current = cause; current != null; current = current.getCause()) {
            if (current instanceof io.netty.handler.ssl.SslHandshakeTimeoutException
                    || current instanceof javax.net.ssl.SSLProtocolException
                    || current instanceof NotSslRecordException
                    || current instanceof java.security.cert.CertificateException
                    || current instanceof java.security.cert.CertPathValidatorException)
                return false;
            if (current instanceof javax.net.ssl.SSLException) {
                String message =
                        Objects.toString(current.getMessage(), "").toLowerCase(Locale.ROOT);
                if (message.contains("fatal alert")
                        || message.contains("certificate")
                        || message.contains("certpath")) return false;
            }
        }
        for (Throwable current = cause; current != null; current = current.getCause()) {
            if (current instanceof java.net.SocketException) {
                String message =
                        Objects.toString(current.getMessage(), "").toLowerCase(Locale.ROOT);
                if (message.contains("connection reset")
                        || message.contains("broken pipe")
                        || message.contains("socket closed")) return true;
            }
            if (current instanceof javax.net.ssl.SSLException) {
                String message =
                        Objects.toString(current.getMessage(), "").toLowerCase(Locale.ROOT);
                // Conscrypt can put errno failures directly in SSLHandshakeException, without
                // a SocketException cause. Only explicit syscall disconnects are cancellations.
                boolean syscall =
                        (message.startsWith("read error:") || message.startsWith("write error:"))
                                && message.contains("i/o error during system call");
                if (syscall
                        && (message.contains("connection reset by peer")
                                || message.contains("broken pipe")
                                || message.contains("socket closed"))) return true;
            }
            if (current instanceof java.nio.channels.ClosedChannelException
                    || current instanceof EOFException
                    || current instanceof io.netty.handler.ssl.SslClosedEngineException)
                return true;
        }
        return false;
    }

    static String tlsFailure(Throwable cause) {
        if (cause == null) return "Handshake cancelled";
        for (Throwable current = cause; current != null; current = current.getCause()) {
            // Netty includes received bytes in this exception's message; never expose that payload.
            if (current instanceof NotSslRecordException) return "Client sent non-TLS data";
        }
        String message = cause.getMessage();
        if (message != null && !message.trim().isEmpty())
            return cause.getClass().getSimpleName() + ": " + message;
        if (transportClosed(cause)) return "Client closed the connection during TLS negotiation";
        return cause.getClass().getSimpleName();
    }

    private synchronized boolean register(Channel channel) {
        if (retired) {
            channel.close();
            return false;
        }
        channels.add(channel);
        channel.closeFuture().addListener(f -> finishRetired());
        return true;
    }

    void closeNetworkConnections() {
        for (Channel channel : channels)
            if (channel.remoteAddress() instanceof InetSocketAddress remote
                    && !remote.getAddress().isLoopbackAddress()) channel.close();
    }

    void retire(Runnable done) {
        acceptPaused = false;
        synchronized (this) {
            retired = true;
            drained = done;
        }
        closeListener();
        finishRetired();
    }

    private synchronized void finishRetired() {
        if (retired && channels.isEmpty()) shutdown();
    }

    private void closeListener() {
        if (server != null) {
            ChannelFuture closed = server.close();
            if (!server.eventLoop().inEventLoop()) closed.awaitUninterruptibly(1, TimeUnit.SECONDS);
        }
    }

    private void shutdown() {
        if (resourcesClosed.compareAndSet(false, true)) {
            accept.shutdownGracefully(0, 2, TimeUnit.SECONDS);
            io.shutdownGracefully(0, 2, TimeUnit.SECONDS);
            drained.run();
        }
    }

    public void close() {
        closing = true;
        synchronized (this) {
            retired = true;
        }
        closeListener();
        channels.close();
        shutdown();
    }
}

package io.frankheat.gingersnap;

import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.*;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.handler.codec.http.*;
import io.netty.handler.codec.http2.*;
import io.netty.handler.ssl.SslHandler;
import io.netty.handler.timeout.*;
import io.netty.util.concurrent.DefaultThreadFactory;
import io.netty.util.ReferenceCountUtil;
import javax.net.ssl.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static io.frankheat.gingersnap.HttpCodec.*;

/** Direct transport with pooled, multiplexed HTTP/2 connections and explicit protocol selection. */
public final class HttpTransport implements AutoCloseable {
    interface Progress {
        void update(long received, long total) throws IOException;
    }

    interface ResponseStream {
        default boolean requiresCapture() {
            return false;
        }

        /** Cancellation is completed on the upstream event loop, preserving captured bytes. */
        default void onCancellation(java.util.function.Consumer<IOException> cancel) {}

        boolean started();

        CompletableFuture<Void> start(Response head);

        CompletableFuture<Void> content(byte[] bytes, List<Header> trailers, boolean last);
    }

    private enum Mode {
        AUTO,
        HTTP1,
        HTTP2
    }

    private record Key(String host, int port, boolean secure, Mode mode) {}

    private static final class Connection {
        final Channel channel;
        final Protocol protocol;
        final AtomicBoolean used = new AtomicBoolean();
        int inFlight;
        boolean retired;
        Key idleKey;

        Connection(Channel channel, Protocol protocol) {
            this.channel = channel;
            this.protocol = protocol;
        }
    }

    interface DnsLookup {
        InetAddress[] addresses(String host) throws UnknownHostException;
    }

    private final SSLContext tls;
    private final DnsLookup dnsLookup;
    private final boolean reuseHttp1;
    private final ConcurrentMap<Key, ConcurrentLinkedQueue<Connection>> idleHttp1 =
            new ConcurrentHashMap<>();
    private int idleHttp1Count;
    private final ThreadPoolExecutor dns =
            new ThreadPoolExecutor(
                    2,
                    2,
                    0,
                    TimeUnit.SECONDS,
                    new ArrayBlockingQueue<>(64),
                    r -> {
                        Thread t = new Thread(r, "gingersnap-dns");
                        t.setDaemon(true);
                        return t;
                    });
    private final Set<CompletableFuture<Connection>> connecting = ConcurrentHashMap.newKeySet();
    private final EventLoopGroup io =
            new NioEventLoopGroup(2, new DefaultThreadFactory("gingersnap-upstream", true));
    private final ConcurrentMap<Key, CompletableFuture<Connection>> pool =
            new ConcurrentHashMap<>();
    private final Set<Channel> channels = ConcurrentHashMap.newKeySet();
    private final Semaphore calls = new Semaphore(32);
    private final Semaphore webSockets = new Semaphore(32);
    private volatile boolean closed;
    private int activeCalls;
    private final AtomicBoolean resourcesClosed = new AtomicBoolean();

    public HttpTransport() {
        this(defaultTls());
    }

    HttpTransport(boolean reuseHttp1) {
        this(defaultTls(), InetAddress::getAllByName, reuseHttp1);
    }

    public HttpTransport(SSLContext tls) {
        this(tls, InetAddress::getAllByName);
    }

    HttpTransport(SSLContext tls, DnsLookup dnsLookup) {
        this(tls, dnsLookup, false);
    }

    HttpTransport(SSLContext tls, DnsLookup dnsLookup, boolean reuseHttp1) {
        this.tls = Objects.requireNonNull(tls);
        this.dnsLookup = dnsLookup;
        this.reuseHttp1 = reuseHttp1;
    }

    private static SSLContext defaultTls() {
        try {
            return TlsSupport.context(null, null);
        } catch (Exception e) {
            throw new IllegalStateException("Cannot initialize TLS", e);
        }
    }

    public Response execute(Request request) throws IOException {
        CapturePolicy.requireComplete(request);
        return execute(
                request,
                request.protocol() == Protocol.HTTP_2 ? Mode.HTTP2 : Mode.HTTP1,
                null,
                null,
                true);
    }

    Response executeAutomatic(Request request) throws IOException {
        return execute(
                request,
                request.uri().getScheme().equalsIgnoreCase("https")
                        ? Mode.AUTO
                        : request.protocol() == Protocol.HTTP_2 ? Mode.HTTP2 : Mode.HTTP1);
    }

    Response executeDownload(Request request, Progress progress) throws IOException {
        return execute(
                request,
                request.uri().getScheme().equalsIgnoreCase("https") ? Mode.AUTO : Mode.HTTP1,
                progress);
    }

    Response executeStreaming(Request request, boolean automatic, ResponseStream stream)
            throws IOException {
        Mode mode =
                automatic && request.uri().getScheme().equalsIgnoreCase("https")
                        ? Mode.AUTO
                        : request.protocol() == Protocol.HTTP_2 ? Mode.HTTP2 : Mode.HTTP1;
        return execute(request, mode, null, stream);
    }

    Response executeWebSocket(
            Request original,
            ProxyServer.Delivery delivery,
            java.util.function.Consumer<Throwable> relayError)
            throws IOException {
        return executeWebSocket(
                original, delivery, relayError, java.util.function.UnaryOperator.identity());
    }

    Response executeWebSocket(
            Request original,
            ProxyServer.Delivery delivery,
            java.util.function.Consumer<Throwable> relayError,
            java.util.function.UnaryOperator<Response> transform)
            throws IOException {
        NetworkTimeouts timeouts = NetworkTimeouts.current(false);
        Request request = WebSocketHandshake.normalized(original);
        beginCall();
        boolean acquired = false, managed = false;
        Connection connection = null;
        CompletableFuture<Connection> opening = null;
        AtomicReference<WebSocketTunnel> tunnelRef = new AtomicReference<>();
        AtomicReference<Response> switchingRef = new AtomicReference<>();
        try {
            acquired = webSockets.tryAcquire();
            if (!acquired)
                throw new IOException("Too many active WebSocket connections (limit 32)");
            URI uri = request.uri();
            boolean secure = uri.getScheme().equalsIgnoreCase("https");
            Key key =
                    new Key(
                            uri.getHost().replace("[", "").replace("]", ""),
                            uri.getPort() < 0 ? (secure ? 443 : 80) : uri.getPort(),
                            secure,
                            Mode.HTTP1);
            CompletableFuture<Connection> ready = connect(key, timeouts);
            opening = ready;
            delivery.onClosed(
                    () -> {
                        if (!delivery.upgraded()) {
                            ready.completeExceptionally(
                                    new EOFException("Browser closed before WebSocket handshake"));
                            ready.thenAccept(value -> value.channel.close());
                        }
                    });
            connection = ready.get(timeouts.connect(), TimeUnit.SECONDS);
            Channel channel = connection.channel;
            managed = true;
            channel.closeFuture()
                    .addListener(
                            unused -> {
                                webSockets.release();
                                endCall();
                            });
            CompletableFuture<Response> result = new CompletableFuture<>();
            channel.eventLoop()
                    .execute(
                            () -> {
                                if (!channel.isActive()) {
                                    result.completeExceptionally(
                                            new EOFException(
                                                    "Server closed before WebSocket handshake"));
                                    return;
                                }
                                for (String name : List.of("idle", "lifecycle"))
                                    if (channel.pipeline().get(name) != null)
                                        channel.pipeline().remove(name);
                                var capture = new UpstreamResponseCapture(Protocol.HTTP_1_1);
                                channel.pipeline()
                                        .addLast(
                                                "ws-http",
                                                new HttpClientCodec(8192, MAX_HEAD, 8192))
                                        .addLast("ws-capture", capture)
                                        .addLast(
                                                "ws-timeout",
                                                new ReadTimeoutHandler(timeouts.read()))
                                        .addLast(
                                                "ws-handshake",
                                                new SimpleChannelInboundHandler<HttpObject>() {
                                                    Response switching;
                                                    int interim;
                                                    boolean finalResponse, rejected;

                                                    private void reject(Throwable error) {
                                                        rejected = true;
                                                        Throwable failure =
                                                                switching == null
                                                                        ? capture.failure(error)
                                                                        : new UpstreamResponseCapture
                                                                                .Incomplete(
                                                                                switching,
                                                                                "WebSocket handshake failed: "
                                                                                        + (error
                                                                                                                .getMessage()
                                                                                                        == null
                                                                                                ? error.getClass()
                                                                                                        .getSimpleName()
                                                                                                : error
                                                                                                        .getMessage()),
                                                                                error);
                                                        if (result.completeExceptionally(failure))
                                                            channel.close();
                                                    }

                                                    protected void channelRead0(
                                                            ChannelHandlerContext context,
                                                            HttpObject message) {
                                                        if (rejected) return;
                                                        try {
                                                            if (message
                                                                    instanceof HttpResponse head) {
                                                                if (head.status().code() == 101) {
                                                                    switching =
                                                                            NettyMessages
                                                                                    .responseHead(
                                                                                            head,
                                                                                            Protocol
                                                                                                    .HTTP_1_1);
                                                                    switchingRef.set(switching);
                                                                    WebSocketHandshake.validate(
                                                                            request, switching);
                                                                } else if (head.status().code()
                                                                        < 200) {
                                                                    if (++interim > 10)
                                                                        throw new IOException(
                                                                                "Too many informational WebSocket responses");
                                                                    return;
                                                                } else finalResponse = true;
                                                            }
                                                            if (message
                                                                    instanceof LastHttpContent) {
                                                                if (switching != null) {
                                                                    Response response = switching;
                                                                    WebSocketTunnel tunnel =
                                                                            new WebSocketTunnel(
                                                                                    channel,
                                                                                    error -> {
                                                                                        if (!result
                                                                                                .isDone())
                                                                                            result
                                                                                                    .completeExceptionally(
                                                                                                            new UpstreamResponseCapture
                                                                                                                    .Incomplete(
                                                                                                                    response,
                                                                                                                    "WebSocket upgrade failed: "
                                                                                                                            + error
                                                                                                                                    .getMessage(),
                                                                                                                    error));
                                                                                        else if (!result
                                                                                                .isCompletedExceptionally())
                                                                                            relayError
                                                                                                    .accept(
                                                                                                            error);
                                                                                    });
                                                                    tunnelRef.set(tunnel);
                                                                    context.pipeline()
                                                                            .remove("ws-handshake");
                                                                    context.pipeline()
                                                                            .remove("ws-capture");
                                                                    context.pipeline()
                                                                            .remove("ws-timeout");
                                                                    context.pipeline()
                                                                            .remove("ws-http");
                                                                    delivery.upgrade(
                                                                                    transform.apply(
                                                                                            response),
                                                                                    tunnel)
                                                                            .whenComplete(
                                                                                    (unused,
                                                                                            error) -> {
                                                                                        if (error
                                                                                                == null)
                                                                                            result
                                                                                                    .complete(
                                                                                                            response);
                                                                                        else {
                                                                                            result
                                                                                                    .completeExceptionally(
                                                                                                            new UpstreamResponseCapture
                                                                                                                    .Incomplete(
                                                                                                                    response,
                                                                                                                    "WebSocket handshake delivery failed: "
                                                                                                                            + error
                                                                                                                                    .getMessage(),
                                                                                                                    error));
                                                                                            tunnel
                                                                                                    .close();
                                                                                        }
                                                                                    });
                                                                } else if (finalResponse) {
                                                                    result.complete(
                                                                            capture.response());
                                                                    channel.close();
                                                                }
                                                            }
                                                        } catch (Exception error) {
                                                            reject(error);
                                                        }
                                                    }

                                                    public void channelInactive(
                                                            ChannelHandlerContext context) {
                                                        reject(
                                                                new EOFException(
                                                                        "Server closed before WebSocket handshake completed"));
                                                        context.fireChannelInactive();
                                                    }

                                                    public void exceptionCaught(
                                                            ChannelHandlerContext context,
                                                            Throwable error) {
                                                        reject(error);
                                                    }
                                                });
                                channel.writeAndFlush(WebSocketHandshake.outbound(request))
                                        .addListener(
                                                write -> {
                                                    if (!write.isSuccess()) {
                                                        result.completeExceptionally(write.cause());
                                                        channel.close();
                                                    }
                                                });
                            });
            try {
                return result.get(timeouts.read() + 5L, TimeUnit.SECONDS);
            } catch (Exception error) {
                result.completeExceptionally(error);
                WebSocketTunnel tunnel = tunnelRef.get();
                if (tunnel != null) tunnel.close();
                channel.close();
                throw error;
            }
        } catch (InterruptedException error) {
            if (connection != null) connection.channel.close();
            Thread.currentThread().interrupt();
            throw new IOException("WebSocket opening interrupted", error);
        } catch (ExecutionException error) {
            if (connection != null) connection.channel.close();
            throw failure(error.getCause());
        } catch (java.util.concurrent.TimeoutException error) {
            if (connection != null) connection.channel.close();
            if (switchingRef.get() != null)
                throw new UpstreamResponseCapture.Incomplete(
                        switchingRef.get(), "WebSocket handshake delivery timed out", error);
            throw new IOException("WebSocket handshake timed out", error);
        } finally {
            if (!managed) {
                if (opening != null) {
                    opening.completeExceptionally(new IOException("WebSocket opening cancelled"));
                    opening.thenAccept(value -> value.channel.close());
                }
                if (acquired) webSockets.release();
                endCall();
            }
        }
    }

    private Response execute(Request request, Mode mode) throws IOException {
        return execute(request, mode, null);
    }

    private Response execute(Request request, Mode mode, Progress progress) throws IOException {
        return execute(request, mode, progress, null);
    }

    private Response execute(Request request, Mode mode, Progress progress, ResponseStream stream)
            throws IOException {
        return execute(request, mode, progress, stream, false);
    }

    private Response execute(
            Request request, Mode mode, Progress progress, ResponseStream stream, boolean tools)
            throws IOException {
        CapturePolicy.requireComplete(request);
        NetworkTimeouts timeouts = NetworkTimeouts.current(tools);
        if (!header(request.headers(), "Upgrade").isEmpty())
            throw new IOException(
                    "WebSocket upgrades are available through the Browser proxy; frame replay is not supported");
        beginCall();
        try {
            for (int attempt = 0; ; attempt++)
                try {
                    return executeOnce(request, mode, progress, stream, timeouts);
                } catch (IOException error) {
                    if (Thread.currentThread().isInterrupted()
                            || attempt > 0
                            || !unprocessed(error)
                            || stream != null && stream.started()) throw error;
                }
        } finally {
            endCall();
        }
    }

    private static final class RefusedStream extends IOException {
        RefusedStream() {
            super("HTTP/2 stream refused before processing");
        }
    }

    static Response partialResponse(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause())
            if (cause instanceof UpstreamResponseCapture.Incomplete incomplete)
                return incomplete.response;
        return null;
    }

    static Request sentOnFailure(Request request, Throwable error) {
        if (WebSocketHandshake.requested(request))
            try {
                return WebSocketHandshake.normalized(request);
            } catch (IOException ignored) {
                return request;
            }
        Response partial = partialResponse(error);
        if (partial != null)
            try {
                return NettyMessages.normalized(request, partial.protocol());
            } catch (IOException ignored) {
            }
        return request;
    }

    private static boolean unprocessed(Throwable error) {
        if (partialResponse(error) != null) return false;
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof RefusedStream) return true;
            if (cause instanceof Http2Exception exception
                    && exception.error() == Http2Error.REFUSED_STREAM) return true;
            if (cause instanceof Http2FrameStreamException exception
                    && exception.error() == Http2Error.REFUSED_STREAM) return true;
        }
        return false;
    }

    private Response executeOnce(
            Request request,
            Mode mode,
            Progress progress,
            ResponseStream stream,
            NetworkTimeouts timeouts)
            throws IOException {
        AtomicBoolean keepAlive = new AtomicBoolean(), uploadFinished = new AtomicBoolean();
        AtomicReference<Throwable> writeFailure = new AtomicReference<>();
        AtomicReference<java.util.function.Consumer<IOException>> cancellation =
                new AtomicReference<>();
        boolean acquired = false;
        CompletableFuture<Response> result = new CompletableFuture<>();
        Connection connection = null;
        Key key = null;
        CompletableFuture<Connection> reservation = null;
        try {
            acquired = calls.tryAcquire(15, TimeUnit.SECONDS);
            if (!acquired) throw new IOException("Too many active upstream requests");
            URI uri = request.uri();
            boolean secure = uri.getScheme().equalsIgnoreCase("https");
            key =
                    new Key(
                            uri.getHost().replace("[", "").replace("]", ""),
                            uri.getPort() < 0 ? (secure ? 443 : 80) : uri.getPort(),
                            secure,
                            mode);
            if (reuseHttp1) {
                Connection candidate;
                while ((candidate = takeIdleHttp1(key)) != null) {
                    synchronized (candidate) {
                        if (candidate.channel.isActive()
                                && !candidate.retired
                                && candidate.used.compareAndSet(false, true)) {
                            candidate.inFlight++;
                            connection = candidate;
                            break;
                        }
                    }
                }
            }
            boolean dedicated = mode == Mode.HTTP1;
            for (int attempt = 0; connection == null && attempt < 3; attempt++) {
                trimPool();
                CompletableFuture<Connection> ready =
                        dedicated
                                ? connect(key, timeouts)
                                : pool.computeIfAbsent(key, k -> connect(k, timeouts));
                reservation = ready;
                Connection candidate = ready.get(timeouts.connect(), TimeUnit.SECONDS);
                synchronized (candidate) {
                    if (candidate.retired || !candidate.channel.isActive()) {
                        pool.remove(key, ready);
                        continue;
                    }
                    if (candidate.protocol == Protocol.HTTP_1_1) {
                        pool.remove(key, ready);
                        if (!candidate.used.compareAndSet(false, true)) {
                            dedicated = true;
                            continue;
                        }
                    }
                    candidate.inFlight++;
                }
                connection = candidate;
                reservation = ready;
                break;
            }
            if (connection == null || !connection.channel.isActive())
                throw new IOException("Upstream connection closed before sending");
            Connection selected = connection;
            result.whenComplete(
                    (value, error) -> {
                        synchronized (selected) {
                            selected.inFlight--;
                        }
                    });
            if (selected.protocol == Protocol.HTTP_2) {
                new Http2StreamChannelBootstrap(selected.channel)
                        .handler(
                                new ChannelInitializer<Channel>() {
                                    protected void initChannel(Channel channel) {
                                        responsePipeline(
                                                channel,
                                                result,
                                                Protocol.HTTP_2,
                                                progress,
                                                null,
                                                stream,
                                                request.method().equals("HEAD"),
                                                request.content().length() > MAX_BODY,
                                                uploadFinished,
                                                writeFailure,
                                                timeouts,
                                                cancellation);
                                    }
                                })
                        .open()
                        .addListener(
                                f -> {
                                    if (!f.isSuccess()) {
                                        result.completeExceptionally(f.cause());
                                        return;
                                    }
                                    Channel upstreamStream = (Channel) f.getNow();
                                    if (result.isDone()) {
                                        upstreamStream.close();
                                        return;
                                    }
                                    result.whenComplete((value, error) -> upstreamStream.close());
                                    send(
                                            upstreamStream,
                                            request,
                                            Protocol.HTTP_2,
                                            result,
                                            uploadFinished,
                                            writeFailure);
                                });
            } else
                selected.channel
                        .eventLoop()
                        .execute(
                                () -> {
                                    if (result.isDone()) {
                                        selected.channel.close();
                                        return;
                                    }
                                    responsePipeline(
                                            selected.channel,
                                            result,
                                            Protocol.HTTP_1_1,
                                            progress,
                                            keepAlive,
                                            stream,
                                            request.method().equals("HEAD"),
                                            request.content().length() > MAX_BODY,
                                            uploadFinished,
                                            writeFailure,
                                            timeouts,
                                            cancellation);
                                    result.whenComplete(
                                            (value, error) -> {
                                                if (!reuseHttp1
                                                        || error != null
                                                        || !uploadFinished.get())
                                                    selected.channel.close();
                                            });
                                    send(
                                            selected.channel,
                                            request,
                                            Protocol.HTTP_1_1,
                                            result,
                                            uploadFinished,
                                            writeFailure);
                                });
            // Per-stream inactivity handlers preserve partial captures on the I/O thread.
            // Active downloads and streaming responses have no total-duration deadline.
            Response response = result.get();
            if (reuseHttp1 && selected.protocol == Protocol.HTTP_1_1) {
                if (uploadFinished.get()
                        && keepAlive.get()
                        && !header(request.headers(), "Connection").equalsIgnoreCase("close")) {
                    Key idleKey = key;
                    selected.channel
                            .eventLoop()
                            .submit(() -> recycleHttp1(idleKey, selected))
                            .get(5, TimeUnit.SECONDS);
                } else selected.channel.close();
            }
            return response;
        } catch (InterruptedException e) {
            // Preserve partial bytes on the stream's event loop before releasing the call.
            // HTTP/2 cancellation must close only this stream, never its siblings.
            IOException interrupted = new IOException("Request interrupted", e);
            var cancel = cancellation.get();
            try {
                if (cancel != null) {
                    cancel.accept(interrupted);
                    try {
                        Response captured = result.get(2, TimeUnit.SECONDS);
                        throw new UpstreamResponseCapture.Incomplete(
                                captured, "Request interrupted", e);
                    } catch (ExecutionException captured) {
                        throw new IOException("Request interrupted", captured.getCause());
                    } catch (InterruptedException | java.util.concurrent.TimeoutException ignored) {
                        /* Cancellation remains scheduled; bound the caller's wait. */
                    }
                } else result.completeExceptionally(interrupted);
                throw interrupted;
            } finally {
                Thread.currentThread().interrupt();
            }
        } catch (ExecutionException e) {
            if (reuseHttp1 && connection != null && connection.protocol == Protocol.HTTP_1_1)
                connection.channel.close();
            if (connection == null && key != null && reservation != null)
                pool.remove(key, reservation);
            if (connection != null && unprocessed(e.getCause())) {
                synchronized (connection) {
                    connection.retired = true;
                }
                pool.remove(key, reservation);
            }
            throw failure(e.getCause());
        } catch (java.util.concurrent.TimeoutException e) {
            if (reuseHttp1 && connection != null && connection.protocol == Protocol.HTTP_1_1)
                connection.channel.close();
            result.completeExceptionally(e);
            throw new IOException("Upstream request timed out", e);
        } finally {
            if (acquired) calls.release();
        }
    }

    private void recycleHttp1(Key key, Connection connection) {
        if (closed || !connection.channel.isActive()) {
            connection.channel.close();
            return;
        }
        for (String name :
                List.of(
                        "upload-writer",
                        "reply-capture",
                        "reply-progress",
                        "reply-stream",
                        "reply-timeout",
                        "reply-write-timeout",
                        "reply-response"))
            if (connection.channel.pipeline().get(name) != null)
                connection.channel.pipeline().remove(name);
        synchronized (idleHttp1) {
            if (closed || !connection.channel.isActive() || idleHttp1Count >= 64) {
                connection.channel.close();
                return;
            }
            var queue = idleHttp1.computeIfAbsent(key, k -> new ConcurrentLinkedQueue<>());
            if (queue.size() >= 8) {
                connection.channel.close();
                return;
            }
            connection.used.set(false);
            connection.idleKey = key;
            queue.offer(connection);
            idleHttp1Count++;
            if (!connection.channel.isActive()) removeIdleHttp1(connection);
        }
    }

    private Connection takeIdleHttp1(Key key) {
        synchronized (idleHttp1) {
            var queue = idleHttp1.get(key);
            if (queue == null) return null;
            Connection connection = queue.poll();
            if (connection != null) {
                idleHttp1Count--;
                connection.idleKey = null;
            }
            if (queue.isEmpty()) idleHttp1.remove(key);
            return connection;
        }
    }

    private void removeIdleHttp1(Connection connection) {
        synchronized (idleHttp1) {
            Key key = connection.idleKey;
            if (key == null) return;
            connection.idleKey = null;
            var queue = idleHttp1.get(key);
            if (queue != null) {
                if (queue.remove(connection)) idleHttp1Count--;
                if (queue.isEmpty()) idleHttp1.remove(key);
            }
        }
    }

    private void send(
            Channel channel,
            Request request,
            Protocol protocol,
            CompletableFuture<Response> result,
            AtomicBoolean uploadFinished,
            AtomicReference<Throwable> writeFailure) {
        try {
            HttpRequest head = NettyMessages.streamingHead(request, protocol);
            if (reuseHttp1
                    && protocol == Protocol.HTTP_1_1
                    && !header(request.headers(), "Connection").equalsIgnoreCase("close"))
                head.headers().set(HttpHeaderNames.CONNECTION, HttpHeaderValues.KEEP_ALIVE);
            var last = new DefaultLastHttpContent(Unpooled.EMPTY_BUFFER);
            NettyMessages.add(last.trailingHeaders(), request.trailers());
            var chunks =
                    new HttpChunkedInput(
                            new io.netty.handler.stream.ChunkedStream(
                                    request.content().open(), 64 * 1024),
                            last);
            channel.write(head);
            channel.writeAndFlush(chunks)
                    .addListener(
                            f -> {
                                if (f.isSuccess()) {
                                    uploadFinished.set(true);
                                    if (channel.pipeline().get("reply-timeout")
                                            instanceof ReadTimeoutHandler timeout)
                                        timeout.resetReadTimeout();
                                } else {
                                    // Keep the input half open: a server can send a valid 413 while
                                    // rejecting further body bytes.
                                    writeFailure.compareAndSet(null, f.cause());
                                    var capture =
                                            channel.pipeline().get(UpstreamResponseCapture.class);
                                    if (!channel.isActive()
                                            && !result.isDone()
                                            && (capture == null || !capture.hasHead()))
                                        result.completeExceptionally(f.cause());
                                }
                            });
        } catch (Exception error) {
            result.completeExceptionally(error);
        }
    }

    private void responsePipeline(
            Channel channel,
            CompletableFuture<Response> result,
            Protocol protocol,
            Progress progress,
            AtomicBoolean keepAlive,
            ResponseStream stream,
            boolean headRequest,
            boolean largeUpload,
            AtomicBoolean uploadFinished,
            AtomicReference<Throwable> writeFailure,
            NetworkTimeouts timeouts,
            AtomicReference<java.util.function.Consumer<IOException>> cancellation) {
        if (protocol == Protocol.HTTP_2)
            channel.pipeline().addLast(new Http2StreamFrameToHttpObjectCodec(false));
        else if (channel.pipeline().get("http1-codec") == null)
            channel.pipeline().addLast("http1-codec", new HttpClientCodec(8192, MAX_HEAD, 8192));
        channel.pipeline()
                .addLast("upload-writer", new io.netty.handler.stream.ChunkedWriteHandler());
        UpstreamResponseCapture capture =
                new UpstreamResponseCapture(
                        protocol, headRequest, () -> stream != null && !stream.requiresCapture());
        channel.pipeline().addLast("reply-capture", capture);
        ReadTimeoutHandler responseTimeout =
                new ReadTimeoutHandler(timeouts.read()) {
                    @Override
                    protected void readTimedOut(ChannelHandlerContext context) throws Exception {
                        // Local flow control is not upstream inactivity.
                        if (context.channel().config().isAutoRead()
                                && (uploadFinished.get() || capture.hasHead()))
                            super.readTimedOut(context);
                    }
                };
        if (stream != null)
            channel.pipeline()
                    .addLast(
                            "reply-stream",
                            new ChannelDuplexHandler() {
                                long received, pending;
                                boolean finalResponse, paused;

                                // Any explicit read must obey downstream backpressure too.
                                @Override
                                public void read(ChannelHandlerContext context) {
                                    if (!paused) context.read();
                                }

                                private void track(
                                        ChannelHandlerContext context,
                                        CompletableFuture<Void> written,
                                        int bytes) {
                                    pending += bytes;
                                    if (pending >= 64 * 1024 && !paused) {
                                        paused = true;
                                        context.channel().config().setAutoRead(false);
                                    }
                                    written.whenComplete(
                                            (unused, error) ->
                                                    context.executor()
                                                            .execute(
                                                                    () -> {
                                                                        pending -= bytes;
                                                                        if (paused
                                                                                && pending
                                                                                        < 64
                                                                                                * 1024) {
                                                                            paused = false;
                                                                            responseTimeout
                                                                                    .resetReadTimeout();
                                                                            context.channel()
                                                                                    .config()
                                                                                    .setAutoRead(
                                                                                            true);
                                                                        }
                                                                    }));
                                }

                                @Override
                                public void channelRead(
                                        ChannelHandlerContext context, Object message) {
                                    try {
                                        if (message instanceof HttpResponse head
                                                && head.status().code() >= 200) {
                                            finalResponse = true;
                                            track(
                                                    context,
                                                    stream.start(
                                                            NettyMessages.responseHead(
                                                                    head, protocol)),
                                                    0);
                                        }
                                        if (finalResponse
                                                && message instanceof HttpContent content) {
                                            if (!content.decoderResult().isSuccess())
                                                throw new IOException(
                                                        "Invalid upstream response content",
                                                        content.decoderResult().cause());
                                            int size = content.content().readableBytes();
                                            received += size;
                                            boolean last = content instanceof LastHttpContent;
                                            List<Header> trailers =
                                                    last
                                                            ? NettyMessages.headers(
                                                                    ((LastHttpContent) content)
                                                                            .trailingHeaders())
                                                            : List.of();
                                            NettyMessages.validateTrailers(trailers);
                                            byte[] bytes = new byte[size];
                                            content.content()
                                                    .getBytes(
                                                            content.content().readerIndex(), bytes);
                                            track(
                                                    context,
                                                    stream.content(bytes, trailers, last),
                                                    size);
                                        }
                                        context.fireChannelRead(message);
                                    } catch (Exception error) {
                                        ReferenceCountUtil.release(message);
                                        if (!result.isDone())
                                            result.completeExceptionally(capture.failure(error));
                                        context.close();
                                    }
                                }
                            });
        if (progress != null)
            channel.pipeline()
                    .addLast(
                            "reply-progress",
                            new ChannelInboundHandlerAdapter() {
                                long received, total = -1;
                                boolean finalResponse;

                                public void channelRead(
                                        ChannelHandlerContext context, Object message)
                                        throws Exception {
                                    try {
                                        if (message instanceof HttpResponse response
                                                && response.status().code() >= 200) {
                                            finalResponse = true;
                                            received = 0;
                                            total = HttpUtil.getContentLength(response, -1);
                                            progress.update(0, total);
                                        }
                                        if (finalResponse
                                                && message instanceof HttpContent content) {
                                            received += content.content().readableBytes();
                                            progress.update(received, total);
                                        }
                                        context.fireChannelRead(message);
                                    } catch (Exception e) {
                                        ReferenceCountUtil.release(message);
                                        if (!result.isDone())
                                            result.completeExceptionally(capture.failure(e));
                                        context.close();
                                    }
                                }
                            });
        channel.pipeline().addLast("reply-write-timeout", new WriteTimeoutHandler(timeouts.read()));
        channel.pipeline()
                .addLast("reply-timeout", responseTimeout)
                .addLast(
                        "reply-response",
                        new SimpleChannelInboundHandler<HttpObject>() {
                            int interim;
                            boolean finalResponse;

                            protected void channelRead0(
                                    ChannelHandlerContext context, HttpObject message) {
                                if (message instanceof HttpResponse head) {
                                    if (head.status().code() < 200) {
                                        if (head.status().code() == 101 || ++interim > 10)
                                            result.completeExceptionally(
                                                    new IOException(
                                                            "Unsupported upstream interim response"));
                                        return;
                                    }
                                    finalResponse = true;
                                    if (keepAlive != null)
                                        keepAlive.set(HttpUtil.isKeepAlive(head));
                                }
                                if (finalResponse && message instanceof LastHttpContent)
                                    try {
                                        result.complete(capture.response());
                                    } catch (Exception error) {
                                        if (!result.isDone())
                                            result.completeExceptionally(capture.failure(error));
                                    }
                            }

                            public void channelInactive(ChannelHandlerContext context) {
                                if (!result.isDone())
                                    result.completeExceptionally(
                                            capture.failure(
                                                    !capture.hasHead() && writeFailure.get() != null
                                                            ? writeFailure.get()
                                                            : new EOFException(
                                                                    "Upstream stream closed before the response completed")));
                            }

                            public void exceptionCaught(
                                    ChannelHandlerContext context, Throwable error) {
                                if (!result.isDone())
                                    result.completeExceptionally(
                                            capture.failure(
                                                    !capture.hasHead() && writeFailure.get() != null
                                                            ? writeFailure.get()
                                                            : error));
                                context.close();
                            }

                            public void userEventTriggered(
                                    ChannelHandlerContext context, Object event) {
                                if (event instanceof Http2GoAwayFrame goAway) {
                                    try {
                                        if (context.channel() instanceof Http2StreamChannel child
                                                && child.stream().id() > goAway.lastStreamId()
                                                && !result.isDone())
                                            result.completeExceptionally(
                                                    capture.failure(new RefusedStream()));
                                    } finally {
                                        ReferenceCountUtil.release(event);
                                    }
                                } else if (event instanceof Http2ResetFrame reset) {
                                    if (!result.isDone())
                                        result.completeExceptionally(
                                                capture.failure(
                                                        reset.errorCode()
                                                                        == Http2Error.REFUSED_STREAM
                                                                                .code()
                                                                ? new RefusedStream()
                                                                : new IOException(
                                                                        "HTTP/2 stream reset: "
                                                                                + reset
                                                                                        .errorCode())));
                                } else context.fireUserEventTriggered(event);
                            }
                        });
        java.util.function.Consumer<IOException> cancel =
                error -> {
                    try {
                        channel.eventLoop()
                                .execute(
                                        () -> {
                                            if (result.isDone()) return;
                                            result.completeExceptionally(capture.failure(error));
                                            channel.close();
                                        });
                    } catch (RejectedExecutionException stopped) {
                        result.completeExceptionally(error);
                        channel.close();
                    }
                };
        cancellation.set(cancel);
        if (stream != null) stream.onCancellation(cancel);
        // Read and write inactivity timers bound the operation without a total download deadline.
    }

    private CompletableFuture<Connection> connect(Key key, NetworkTimeouts timeouts) {
        CompletableFuture<Connection> ready = new CompletableFuture<>();
        if (resourcesClosed.get()) {
            ready.completeExceptionally(new IOException("Transport closed"));
            return ready;
        }
        connecting.add(ready);
        Set<Channel> attempts = ConcurrentHashMap.newKeySet();
        AtomicBoolean winner = new AtomicBoolean();
        AtomicInteger failed = new AtomicInteger();
        AtomicReference<Future<?>> lookup = new AtomicReference<>();
        var deadline =
                io.next()
                        .schedule(
                                () ->
                                        ready.completeExceptionally(
                                                new IOException(
                                                        "DNS, connection or TLS negotiation timed out")),
                                timeouts.connect(),
                                TimeUnit.SECONDS);
        ready.whenComplete(
                (value, error) -> {
                    deadline.cancel(false);
                    connecting.remove(ready);
                    if (error != null) {
                        Future<?> task = lookup.get();
                        if (task != null) {
                            task.cancel(true);
                            dns.remove((Runnable) task);
                        }
                        pool.remove(key, ready);
                        for (Channel attempt : attempts) attempt.close();
                    }
                });
        // Resolve away from the I/O event loops. Race addresses before TLS or HTTP data is sent.
        try {
            Future<?> task =
                    dns.submit(
                            () -> {
                                try {
                                    if (ready.isDone()) return;
                                    List<InetAddress> addresses =
                                            new ArrayList<>(
                                                    new LinkedHashSet<>(
                                                            Arrays.asList(
                                                                    dnsLookup.addresses(
                                                                            key.host))));
                                    if (ready.isDone()) return;
                                    if (addresses.isEmpty())
                                        throw new UnknownHostException(key.host);
                                    if (addresses.size() > 8) addresses = addresses.subList(0, 8);
                                    int count = addresses.size();
                                    for (int i = 0; i < count; i++) {
                                        InetAddress address = addresses.get(i);
                                        io.next()
                                                .schedule(
                                                        () -> {
                                                            if (ready.isDone() || winner.get())
                                                                return;
                                                            new Bootstrap()
                                                                    .group(io)
                                                                    .channel(NioSocketChannel.class)
                                                                    .option(
                                                                            ChannelOption
                                                                                    .CONNECT_TIMEOUT_MILLIS,
                                                                            timeouts.connect()
                                                                                    * 1000)
                                                                    .option(
                                                                            ChannelOption
                                                                                    .TCP_NODELAY,
                                                                            true)
                                                                    .option(
                                                                            ChannelOption
                                                                                    .AUTO_CLOSE,
                                                                            false)
                                                                    .handler(
                                                                            new ChannelInitializer<
                                                                                    Channel>() {
                                                                                protected void
                                                                                        initChannel(
                                                                                                Channel
                                                                                                        channel) {
                                                                                    attempts.add(
                                                                                            channel);
                                                                                    channels.add(
                                                                                            channel);
                                                                                    channel.closeFuture()
                                                                                            .addListener(
                                                                                                    f ->
                                                                                                            channels
                                                                                                                    .remove(
                                                                                                                            channel));
                                                                                }
                                                                            })
                                                                    .connect(
                                                                            new InetSocketAddress(
                                                                                    address,
                                                                                    key.port))
                                                                    .addListener(
                                                                            (ChannelFuture
                                                                                            future) -> {
                                                                                if (!future
                                                                                        .isSuccess()) {
                                                                                    if (failed
                                                                                                    .incrementAndGet()
                                                                                            == count)
                                                                                        ready
                                                                                                .completeExceptionally(
                                                                                                        future
                                                                                                                .cause());
                                                                                    return;
                                                                                }
                                                                                Channel channel =
                                                                                        future
                                                                                                .channel();
                                                                                if (ready.isDone()
                                                                                        || !winner
                                                                                                .compareAndSet(
                                                                                                        false,
                                                                                                        true)) {
                                                                                    channel.close();
                                                                                    return;
                                                                                }
                                                                                for (Channel other :
                                                                                        attempts)
                                                                                    if (other
                                                                                            != channel)
                                                                                        other
                                                                                                .close();
                                                                                activate(
                                                                                        channel,
                                                                                        key, ready,
                                                                                        timeouts);
                                                                            });
                                                        },
                                                        i * 250L,
                                                        TimeUnit.MILLISECONDS);
                                    }
                                } catch (Exception e) {
                                    ready.completeExceptionally(e);
                                }
                            });
            lookup.set(task);
            if (ready.isDone()) {
                task.cancel(true);
                dns.remove((Runnable) task);
            }
        } catch (RejectedExecutionException error) {
            ready.completeExceptionally(new IOException("DNS resolver is busy or stopped", error));
        }
        return ready;
    }

    private void activate(
            Channel channel,
            Key key,
            CompletableFuture<Connection> ready,
            NetworkTimeouts timeouts) {
        channel.closeFuture()
                .addListener(
                        f -> {
                            pool.remove(key, ready);
                            ready.completeExceptionally(
                                    new EOFException("Upstream connection closed"));
                        });
        channel.pipeline()
                .addLast("idle", new IdleStateHandler(0, 0, 90))
                .addLast(
                        "lifecycle",
                        new ChannelInboundHandlerAdapter() {
                            public void channelRead(ChannelHandlerContext context, Object message) {
                                if (message instanceof Http2GoAwayFrame) {
                                    Connection selected = ready.getNow(null);
                                    if (selected != null)
                                        synchronized (selected) {
                                            selected.retired = true;
                                        }
                                    pool.remove(key, ready);
                                }
                                context.fireChannelRead(message);
                            }

                            public void userEventTriggered(
                                    ChannelHandlerContext context, Object event) {
                                if (event instanceof IdleStateEvent) context.close();
                                else context.fireUserEventTriggered(event);
                            }

                            public void exceptionCaught(
                                    ChannelHandlerContext context, Throwable error) {
                                ready.completeExceptionally(error);
                                context.close();
                            }
                        });
        try {
            if (key.secure) {
                SSLEngine engine = tls.createSSLEngine(key.host, key.port);
                TlsSupport.configure(
                        engine,
                        true,
                        key.mode == Mode.HTTP1
                                ? new String[] {"http/1.1"}
                                : key.mode == Mode.HTTP2
                                        ? new String[] {"h2"}
                                        : new String[] {"h2", "http/1.1"});
                SslHandler ssl = new SslHandler(engine);
                ssl.setHandshakeTimeoutMillis(timeouts.connect() * 1000);
                channel.pipeline().addFirst("tls", ssl);
                ssl.handshakeFuture()
                        .addListener(
                                f -> {
                                    if (!f.isSuccess()) {
                                        ready.completeExceptionally(f.cause());
                                        channel.close();
                                        return;
                                    }
                                    try {
                                        String negotiated = TlsSupport.protocol(engine);
                                        if (key.mode == Mode.HTTP2 && !negotiated.equals("h2"))
                                            throw new IOException(
                                                    "Server did not negotiate HTTP/2 via ALPN; no HTTP/1 request was sent");
                                        setup(
                                                channel,
                                                negotiated.equals("h2")
                                                        ? Protocol.HTTP_2
                                                        : Protocol.HTTP_1_1,
                                                ready);
                                    } catch (Exception e) {
                                        ready.completeExceptionally(e);
                                        channel.close();
                                    }
                                });
            } else
                setup(channel, key.mode == Mode.HTTP2 ? Protocol.HTTP_2 : Protocol.HTTP_1_1, ready);
        } catch (Exception e) {
            ready.completeExceptionally(e);
            channel.close();
        }
    }

    private void setup(Channel channel, Protocol protocol, CompletableFuture<Connection> ready) {
        if (protocol == Protocol.HTTP_2) {
            channel.pipeline()
                    .addBefore("lifecycle", "h2", NettyMessages.h2(false))
                    .addAfter(
                            "h2",
                            "streams",
                            new Http2MultiplexHandler(
                                    new ChannelInitializer<Channel>() {
                                        protected void initChannel(Channel pushed) {
                                            pushed.close();
                                        } // Server push is declined; ordinary client streams remain
                                        // independent.
                                    }));
            // A paused stream may retain one stream window of unread DATA. Give the
            // shared connection room for every bounded call without enlarging stream windows.
            channel.writeAndFlush(new DefaultHttp2WindowUpdateFrame(4 * 1024 * 1024 - 65535));
        }
        Connection connection = new Connection(channel, protocol);
        channel.closeFuture().addListener(unused -> removeIdleHttp1(connection));
        if (!ready.complete(connection)) channel.close();
    }

    private void trimPool() {
        if (pool.size() < 64) return;
        for (var entry : pool.entrySet()) {
            CompletableFuture<Connection> future = entry.getValue();
            if (!future.isDone() || future.isCompletedExceptionally()) continue;
            Connection c = future.getNow(null);
            if (c == null) continue;
            synchronized (c) {
                if (c.inFlight == 0 && pool.remove(entry.getKey(), future)) {
                    c.retired = true;
                    c.channel.close();
                    return;
                }
            }
        }
    }

    private static IOException failure(Throwable error) {
        return error instanceof IOException e
                ? e
                : new IOException(
                        error == null ? "Upstream request failed" : error.getMessage(), error);
    }

    void cancelAll() {
        for (var future : connecting)
            future.completeExceptionally(new IOException("Transport stopped"));
        for (Channel channel : channels) channel.close();
        pool.clear();
        synchronized (idleHttp1) {
            idleHttp1.clear();
            idleHttp1Count = 0;
        }
    }

    private synchronized void beginCall() throws IOException {
        if (closed) throw new IOException("Transport closed");
        activeCalls++;
    }

    private void endCall() {
        boolean finish;
        synchronized (this) {
            finish = --activeCalls == 0 && closed;
        }
        if (finish) shutdownResources();
    }

    private void shutdownResources() {
        if (resourcesClosed.compareAndSet(false, true)) {
            cancelAll();
            dns.shutdownNow();
            io.shutdownGracefully(0, 2, TimeUnit.SECONDS);
        }
    }

    public void close() {
        boolean finish;
        synchronized (this) {
            if (closed) return;
            closed = true;
            finish = activeCalls == 0;
            if (!finish) io.next().schedule(this::shutdownResources, 80, TimeUnit.SECONDS);
        }
        if (finish) shutdownResources();
    }
}

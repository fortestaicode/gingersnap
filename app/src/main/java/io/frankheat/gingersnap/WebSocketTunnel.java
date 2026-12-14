package io.frankheat.gingersnap;

import io.netty.buffer.*;
import io.netty.channel.*;
import io.netty.util.ReferenceCountUtil;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Opaque, bounded duplex relay. Only HTTP handshake metadata is captured in this phase. */
final class WebSocketTunnel {
    static final int HIGH_WATER = 64 * 1024, MAX_EARLY = 256 * 1024;
    private final Channel upstream;
    private volatile Channel downstream;
    private final Endpoint origin = new Endpoint(), browser = new Endpoint();
    private final AtomicBoolean ended = new AtomicBoolean();
    private final Consumer<Throwable> failure;

    WebSocketTunnel(Channel upstream, Consumer<Throwable> failure) {
        this.upstream = upstream;
        this.failure = failure;
        upstream.config().setAutoRead(false);
        upstream.pipeline().addLast("websocket-relay", origin);
    }

    CompletableFuture<Void> attach(Channel downstream, Runnable removeHttp) {
        CompletableFuture<Void> ready = new CompletableFuture<>();
        this.downstream = downstream;
        try {
            downstream
                    .eventLoop()
                    .execute(
                            () -> {
                                try {
                                    if (ended.get() || !downstream.isActive())
                                        throw new EOFException(
                                                "Browser connection closed before WebSocket upgrade");
                                    downstream.config().setAutoRead(false);
                                    downstream.pipeline().addLast("websocket-relay", browser);
                                    removeHttp.run();
                                    browser.activate(upstream);
                                    upstream.eventLoop()
                                            .execute(
                                                    () -> {
                                                        try {
                                                            origin.activate(downstream);
                                                            ready.complete(null);
                                                        } catch (Exception error) {
                                                            ready.completeExceptionally(error);
                                                            fail(error);
                                                        }
                                                    });
                                } catch (Exception error) {
                                    ready.completeExceptionally(error);
                                    fail(error);
                                }
                            });
        } catch (RejectedExecutionException stopped) {
            ready.completeExceptionally(stopped);
            fail(stopped);
        }
        return ready;
    }

    void close() {
        terminate(null);
    }

    private void fail(Throwable error) {
        terminate(error);
    }

    private void terminate(Throwable error) {
        if (!ended.compareAndSet(false, true)) return;
        if (error != null) {
            try {
                failure.accept(error);
            } catch (RuntimeException ignored) {
            }
        }
        discard(origin, upstream);
        Channel peer = downstream;
        if (peer != null) discard(browser, peer);
        upstream.close();
        if (peer != null) peer.close();
    }

    private static void discard(Endpoint endpoint, Channel source) {
        try {
            source.eventLoop().execute(endpoint::discard);
        } catch (RejectedExecutionException stopped) {
            endpoint.discard();
        }
    }

    private final class Endpoint extends ChannelInboundHandlerAdapter {
        private final ArrayDeque<ByteBuf> early = new ArrayDeque<>();
        private ChannelHandlerContext context;
        private Channel peer;
        private long pending, earlyBytes;
        private boolean ready, closed;

        @Override
        public void handlerAdded(ChannelHandlerContext context) {
            this.context = context;
            context.channel()
                    .config()
                    .setRecvByteBufAllocator(new FixedRecvByteBufAllocator(16 * 1024));
        }

        void activate(Channel peer) {
            this.peer = peer;
            ready = true;
            while (!early.isEmpty()) {
                ByteBuf bytes = early.removeFirst();
                earlyBytes -= bytes.readableBytes();
                forward(bytes);
            }
            if (closed) finish();
            else if (!ended.get() && pending < HIGH_WATER)
                context.channel().config().setAutoRead(true);
        }

        @Override
        public void channelRead(ChannelHandlerContext context, Object message) {
            if (!(message instanceof ByteBuf bytes)) {
                ReferenceCountUtil.release(message);
                return;
            }
            if (ended.get()) {
                bytes.release();
                return;
            }
            if (!ready) {
                earlyBytes += bytes.readableBytes();
                early.addLast(bytes);
                if (earlyBytes > MAX_EARLY)
                    fail(new IOException("WebSocket data exceeded the upgrade buffer limit"));
                return;
            }
            forward(bytes);
        }

        private void forward(ByteBuf bytes) {
            if (ended.get()) {
                bytes.release();
                return;
            }
            int size = bytes.readableBytes();
            pending += size;
            if (pending >= HIGH_WATER) context.channel().config().setAutoRead(false);
            peer.writeAndFlush(bytes)
                    .addListener(
                            write -> {
                                try {
                                    context.executor()
                                            .execute(
                                                    () -> {
                                                        pending -= size;
                                                        if (ended.get()) return;
                                                        if (!write.isSuccess()) {
                                                            fail(
                                                                    new IOException(
                                                                            this == browser
                                                                                    ? "WebSocket forwarding to server failed"
                                                                                    : "WebSocket forwarding to browser failed",
                                                                            write.cause()));
                                                            return;
                                                        }
                                                        if (pending < HIGH_WATER
                                                                && context.channel().isActive())
                                                            context.channel()
                                                                    .config()
                                                                    .setAutoRead(true);
                                                    });
                                } catch (RejectedExecutionException stopped) {
                                    fail(stopped);
                                }
                            });
        }

        @Override
        public void channelInactive(ChannelHandlerContext context) {
            closed = true;
            if (ready) finish();
            else if (ended.get()) discard();
            context.fireChannelInactive();
        }

        private void finish() {
            if (!ended.compareAndSet(false, true)) return;
            // The final close frame/data may precede EOF in the same read; flush it before closing
            // its peer.
            peer.writeAndFlush(Unpooled.EMPTY_BUFFER)
                    .addListener(
                            done -> {
                                peer.close();
                                upstream.close();
                            });
        }

        @Override
        public void exceptionCaught(ChannelHandlerContext context, Throwable error) {
            fail(
                    new IOException(
                            this == browser
                                    ? "WebSocket browser connection failed"
                                    : "WebSocket upstream connection failed",
                            error));
        }

        void discard() {
            ByteBuf bytes;
            while ((bytes = early.pollFirst()) != null) bytes.release();
            earlyBytes = 0;
        }
    }
}

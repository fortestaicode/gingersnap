package io.frankheat.gingersnap;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.*;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.*;
import io.netty.handler.codec.http2.*;
import io.netty.util.concurrent.DefaultThreadFactory;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Streaming HTTP/2 origin with a deliberately small stream window and early rejection. */
final class Http2UploadFixture implements AutoCloseable {
    record Received(long bytes, byte[] hash, String trailer) {}

    final BlockingQueue<Received> received = new LinkedBlockingQueue<>();
    final AtomicInteger connections = new AtomicInteger(), requests = new AtomicInteger();
    private final EventLoopGroup io =
            new NioEventLoopGroup(2, new DefaultThreadFactory("upload-h2-origin", true));
    private final Channel server;

    Http2UploadFixture() throws Exception {
        server =
                new ServerBootstrap()
                        .group(io)
                        .channel(NioServerSocketChannel.class)
                        .childHandler(
                                new ChannelInitializer<Channel>() {
                                    protected void initChannel(Channel channel) {
                                        connections.incrementAndGet();
                                        channel.pipeline()
                                                .addLast(
                                                        Http2FrameCodecBuilder.forServer()
                                                                .initialSettings(
                                                                        new Http2Settings()
                                                                                .initialWindowSize(
                                                                                        4096)
                                                                                .maxConcurrentStreams(
                                                                                        16))
                                                                .build(),
                                                        new Http2MultiplexHandler(
                                                                new ChannelInitializer<Channel>() {
                                                                    protected void initChannel(
                                                                            Channel stream)
                                                                            throws Exception {
                                                                        stream.pipeline()
                                                                                .addLast(
                                                                                        new Http2StreamFrameToHttpObjectCodec(
                                                                                                true),
                                                                                        new SimpleChannelInboundHandler<
                                                                                                HttpObject>() {
                                                                                            final
                                                                                            MessageDigest
                                                                                                    hash =
                                                                                                            MessageDigest
                                                                                                                    .getInstance(
                                                                                                                            "SHA-256");
                                                                                            long
                                                                                                    length;
                                                                                            boolean
                                                                                                    rejected;

                                                                                            protected
                                                                                            void
                                                                                                    channelRead0(
                                                                                                            ChannelHandlerContext
                                                                                                                    context,
                                                                                                            HttpObject
                                                                                                                    message) {
                                                                                                if (message
                                                                                                        instanceof
                                                                                                        HttpRequest
                                                                                                                head) {
                                                                                                    requests
                                                                                                            .incrementAndGet();
                                                                                                    if (head.uri()
                                                                                                            .contains(
                                                                                                                    "reject")) {
                                                                                                        rejected =
                                                                                                                true;
                                                                                                        reply(
                                                                                                                        context,
                                                                                                                        413,
                                                                                                                        "rejected")
                                                                                                                .addListener(
                                                                                                                        ignored ->
                                                                                                                                context
                                                                                                                                        .writeAndFlush(
                                                                                                                                                new DefaultHttp2ResetFrame(
                                                                                                                                                        Http2Error
                                                                                                                                                                .NO_ERROR)));
                                                                                                    }
                                                                                                }
                                                                                                if (!rejected
                                                                                                        && message
                                                                                                                instanceof
                                                                                                                HttpContent
                                                                                                                        content) {
                                                                                                    for (var
                                                                                                            buffer :
                                                                                                                    content.content()
                                                                                                                            .nioBuffers())
                                                                                                        hash
                                                                                                                .update(
                                                                                                                        buffer);
                                                                                                    length +=
                                                                                                            content.content()
                                                                                                                    .readableBytes();
                                                                                                    if (content
                                                                                                            instanceof
                                                                                                            LastHttpContent
                                                                                                                    last) {
                                                                                                        received
                                                                                                                .add(
                                                                                                                        new Received(
                                                                                                                                length,
                                                                                                                                hash
                                                                                                                                        .digest(),
                                                                                                                                last.trailingHeaders()
                                                                                                                                        .get(
                                                                                                                                                "x-end",
                                                                                                                                                "")));
                                                                                                        reply(
                                                                                                                context,
                                                                                                                200,
                                                                                                                "ok");
                                                                                                    }
                                                                                                }
                                                                                            }
                                                                                        });
                                                                    }
                                                                }));
                                    }
                                })
                        .bind(InetAddress.getByName("127.0.0.1"), 0)
                        .sync()
                        .channel();
    }

    private static ChannelFuture reply(ChannelHandlerContext context, int status, String text) {
        return context.writeAndFlush(
                new DefaultFullHttpResponse(
                        HttpVersion.HTTP_1_1,
                        HttpResponseStatus.valueOf(status),
                        Unpooled.copiedBuffer(text, StandardCharsets.US_ASCII)));
    }

    String url() {
        return "http://127.0.0.1:"
                + ((InetSocketAddress) server.localAddress()).getPort()
                + "/upload";
    }

    public void close() {
        server.close();
        io.shutdownGracefully(0, 1, TimeUnit.SECONDS);
    }
}

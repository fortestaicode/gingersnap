package io.frankheat.gingersnap;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.*;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.*;
import io.netty.handler.codec.http2.*;
import io.netty.handler.ssl.SslHandler;
import io.netty.util.concurrent.DefaultThreadFactory;
import javax.net.ssl.*;
import java.net.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** A reference origin, deliberately independent of the proxy's message and pipeline helpers. */
final class Http2Fixture implements AutoCloseable {
    final BlockingQueue<FullHttpRequest> requests = new LinkedBlockingQueue<>();
    final AtomicInteger connections = new AtomicInteger();
    private final EventLoopGroup group =
            new NioEventLoopGroup(2, new DefaultThreadFactory("test-origin", true));
    private final Channel server;

    interface Reply {
        void send(ChannelHandlerContext context, FullHttpRequest request);
    }

    Http2Fixture(SSLContext tls, Reply reply) throws Exception {
        server =
                new ServerBootstrap()
                        .group(group)
                        .channel(NioServerSocketChannel.class)
                        .childHandler(
                                new ChannelInitializer<Channel>() {
                                    protected void initChannel(Channel channel) throws Exception {
                                        connections.incrementAndGet();
                                        Runnable setup =
                                                () ->
                                                        channel.pipeline()
                                                                .addLast(
                                                                        Http2FrameCodecBuilder
                                                                                .forServer()
                                                                                .initialSettings(
                                                                                        new Http2Settings()
                                                                                                .maxConcurrentStreams(
                                                                                                        64))
                                                                                .build(),
                                                                        new Http2MultiplexHandler(
                                                                                new ChannelInitializer<
                                                                                        Channel>() {
                                                                                    protected void
                                                                                            initChannel(
                                                                                                    Channel
                                                                                                            stream) {
                                                                                        stream.pipeline()
                                                                                                .addLast(
                                                                                                        new Http2StreamFrameToHttpObjectCodec(
                                                                                                                true),
                                                                                                        new HttpObjectAggregator(
                                                                                                                8
                                                                                                                        * 1024
                                                                                                                        * 1024),
                                                                                                        new SimpleChannelInboundHandler<
                                                                                                                FullHttpRequest>() {
                                                                                                            protected
                                                                                                            void
                                                                                                                    channelRead0(
                                                                                                                            ChannelHandlerContext
                                                                                                                                    context,
                                                                                                                            FullHttpRequest
                                                                                                                                    request) {
                                                                                                                requests
                                                                                                                        .add(
                                                                                                                                request
                                                                                                                                        .copy());
                                                                                                                reply
                                                                                                                        .send(
                                                                                                                                context,
                                                                                                                                request);
                                                                                                            }
                                                                                                        });
                                                                                    }
                                                                                }));
                                        if (tls == null) setup.run();
                                        else {
                                            SSLEngine engine = tls.createSSLEngine();
                                            TlsSupport.configure(engine, false, "h2");
                                            SslHandler ssl = new SslHandler(engine);
                                            channel.pipeline().addLast(ssl);
                                            ssl.handshakeFuture()
                                                    .addListener(
                                                            f -> {
                                                                if (f.isSuccess()) setup.run();
                                                                else channel.close();
                                                            });
                                        }
                                    }
                                })
                        .bind(InetAddress.getByName("127.0.0.1"), 0)
                        .sync()
                        .channel();
    }

    int port() {
        return ((InetSocketAddress) server.localAddress()).getPort();
    }

    static void reply(ChannelHandlerContext context, byte[] body) {
        FullHttpResponse response =
                new DefaultFullHttpResponse(
                        HttpVersion.HTTP_1_1, HttpResponseStatus.OK, Unpooled.wrappedBuffer(body));
        response.headers()
                .add("content-type", "application/octet-stream")
                .add("set-cookie", "a=1")
                .add("set-cookie", "b=2");
        response.trailingHeaders().add("x-checksum", "kept");
        context.writeAndFlush(response);
    }

    public void close() {
        server.close();
        group.shutdownGracefully(0, 1, TimeUnit.SECONDS);
        FullHttpRequest request;
        while ((request = requests.poll()) != null) request.release();
    }
}

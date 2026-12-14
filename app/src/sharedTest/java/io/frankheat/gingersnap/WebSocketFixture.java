package io.frankheat.gingersnap;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.*;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.*;
import io.netty.handler.codec.http.websocketx.*;
import io.netty.handler.codec.http.websocketx.extensions.compression.WebSocketServerCompressionHandler;
import io.netty.handler.ssl.SslHandler;
import io.netty.util.concurrent.DefaultThreadFactory;
import javax.net.ssl.*;
import java.net.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Independent Netty WebSocket origin with rejection, compression and immediate-close cases. */
final class WebSocketFixture implements AutoCloseable {
    final BlockingQueue<FullHttpRequest> requests = new LinkedBlockingQueue<>();
    final AtomicInteger active = new AtomicInteger();
    private final EventLoopGroup io =
            new NioEventLoopGroup(2, new DefaultThreadFactory("ws-origin", true));
    private final Channel server;
    private final boolean secure;

    WebSocketFixture(SSLContext tls) throws Exception {
        secure = tls != null;
        server =
                new ServerBootstrap()
                        .group(io)
                        .channel(NioServerSocketChannel.class)
                        .childHandler(
                                new ChannelInitializer<Channel>() {
                                    protected void initChannel(Channel channel) throws Exception {
                                        active.incrementAndGet();
                                        channel.closeFuture()
                                                .addListener(ignored -> active.decrementAndGet());
                                        if (tls != null) {
                                            SSLEngine engine = tls.createSSLEngine();
                                            TlsSupport.configure(engine, false, "http/1.1");
                                            channel.pipeline().addLast(new SslHandler(engine));
                                        }
                                        channel.pipeline()
                                                .addLast(
                                                        new HttpServerCodec(),
                                                        new HttpObjectAggregator(64 * 1024),
                                                        new WebSocketServerCompressionHandler(),
                                                        new SimpleChannelInboundHandler<Object>() {
                                                            WebSocketServerHandshaker handshaker;

                                                            protected void channelRead0(
                                                                    ChannelHandlerContext context,
                                                                    Object message) {
                                                                if (message
                                                                        instanceof
                                                                        FullHttpRequest request) {
                                                                    if (request.uri()
                                                                                    .startsWith(
                                                                                            "/page")
                                                                            || request.uri()
                                                                                    .equals(
                                                                                            "/favicon.ico")) {
                                                                        var response =
                                                                                new DefaultFullHttpResponse(
                                                                                        HttpVersion
                                                                                                .HTTP_1_1,
                                                                                        HttpResponseStatus
                                                                                                .OK,
                                                                                        Unpooled
                                                                                                .copiedBuffer(
                                                                                                        "<!doctype html><title>WebSocket fixture</title><p>Ready</p>",
                                                                                                        java
                                                                                                                .nio
                                                                                                                .charset
                                                                                                                .StandardCharsets
                                                                                                                .UTF_8));
                                                                        response.headers()
                                                                                .set(
                                                                                        "content-type",
                                                                                        "text/html");
                                                                        HttpUtil.setContentLength(
                                                                                response,
                                                                                response.content()
                                                                                        .readableBytes());
                                                                        context.writeAndFlush(
                                                                                response);
                                                                        return;
                                                                    }
                                                                    requests.add(request.copy());
                                                                    if (request.uri()
                                                                            .startsWith(
                                                                                    "/denied")) {
                                                                        var response =
                                                                                new DefaultFullHttpResponse(
                                                                                        HttpVersion
                                                                                                .HTTP_1_1,
                                                                                        HttpResponseStatus
                                                                                                .FORBIDDEN,
                                                                                        Unpooled
                                                                                                .copiedBuffer(
                                                                                                        "origin rejected",
                                                                                                        java
                                                                                                                .nio
                                                                                                                .charset
                                                                                                                .StandardCharsets
                                                                                                                .UTF_8));
                                                                        HttpUtil.setContentLength(
                                                                                response,
                                                                                response.content()
                                                                                        .readableBytes());
                                                                        context.writeAndFlush(
                                                                                        response)
                                                                                .addListener(
                                                                                        ChannelFutureListener
                                                                                                .CLOSE);
                                                                        return;
                                                                    }
                                                                    if (request.uri()
                                                                            .startsWith("/bad")) {
                                                                        var response =
                                                                                new DefaultFullHttpResponse(
                                                                                        HttpVersion
                                                                                                .HTTP_1_1,
                                                                                        HttpResponseStatus
                                                                                                .SWITCHING_PROTOCOLS);
                                                                        response.headers()
                                                                                .set(
                                                                                        "upgrade",
                                                                                        "websocket")
                                                                                .set(
                                                                                        "connection",
                                                                                        "upgrade")
                                                                                .set(
                                                                                        "sec-websocket-accept",
                                                                                        "invalid");
                                                                        context.writeAndFlush(
                                                                                        response)
                                                                                .addListener(
                                                                                        ChannelFutureListener
                                                                                                .CLOSE);
                                                                        return;
                                                                    }
                                                                    handshaker =
                                                                            new WebSocketServerHandshakerFactory(
                                                                                            (secure
                                                                                                            ? "wss"
                                                                                                            : "ws")
                                                                                                    + "://localhost/",
                                                                                            "chat",
                                                                                            true,
                                                                                            16
                                                                                                    * 1024
                                                                                                    * 1024)
                                                                                    .newHandshaker(
                                                                                            request);
                                                                    boolean close =
                                                                            request.uri()
                                                                                    .startsWith(
                                                                                            "/close");
                                                                    handshaker
                                                                            .handshake(
                                                                                    context
                                                                                            .channel(),
                                                                                    request)
                                                                            .addListener(
                                                                                    done -> {
                                                                                        if (done
                                                                                                .isSuccess()) {
                                                                                            if (close)
                                                                                                context.writeAndFlush(
                                                                                                                new CloseWebSocketFrame(
                                                                                                                        1000,
                                                                                                                        "bye"))
                                                                                                        .addListener(
                                                                                                                ChannelFutureListener
                                                                                                                        .CLOSE);
                                                                                            else
                                                                                                context
                                                                                                        .writeAndFlush(
                                                                                                                new TextWebSocketFrame(
                                                                                                                        "welcome"));
                                                                                        }
                                                                                    });
                                                                } else if (message
                                                                        instanceof
                                                                        CloseWebSocketFrame close) {
                                                                    handshaker.close(
                                                                            context.channel(),
                                                                            close.retain());
                                                                } else if (message
                                                                        instanceof
                                                                        PingWebSocketFrame ping)
                                                                    context.writeAndFlush(
                                                                            new PongWebSocketFrame(
                                                                                    ping.content()
                                                                                            .retain()));
                                                                else if (message
                                                                        instanceof
                                                                        WebSocketFrame frame)
                                                                    context.writeAndFlush(
                                                                            frame.retain());
                                                            }

                                                            public void exceptionCaught(
                                                                    ChannelHandlerContext context,
                                                                    Throwable error) {
                                                                context.close();
                                                            }
                                                        });
                                    }
                                })
                        .bind(InetAddress.getByName("127.0.0.1"), 0)
                        .sync()
                        .channel();
    }

    int port() {
        return ((InetSocketAddress) server.localAddress()).getPort();
    }

    String url(String path) {
        return (secure ? "https" : "http") + "://localhost:" + port() + path;
    }

    public void close() {
        server.close();
        io.shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
        FullHttpRequest request;
        while ((request = requests.poll()) != null) request.release();
    }
}

package io.frankheat.gingersnap;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import static io.frankheat.gingersnap.HttpCodec.*;

/** Serializes downstream writes without blocking either Netty event loop. Failure leaves capture running. */
final class BrowserResponseRelay implements HttpTransport.ResponseStream {
    static final class Closed extends java.io.EOFException {
        Closed() {
            super("Browser closed the event stream");
        }
    }

    private final ProxyServer.Delivery delivery;
    private volatile CompletableFuture<Void> tail = CompletableFuture.completedFuture(null);
    private volatile boolean started;

    BrowserResponseRelay(ProxyServer.Delivery delivery) {
        this.delivery = delivery;
    }

    public boolean started() {
        return started;
    }

    public CompletableFuture<Void> start(Response head) {
        started = true;
        tail = tail.thenCompose(unused -> delivery.start(head));
        return tail;
    }

    public CompletableFuture<Void> content(byte[] bytes, List<Header> trailers, boolean last) {
        tail = tail.thenCompose(unused -> delivery.content(bytes, trailers, last));
        return tail;
    }

    CompletableFuture<Void> completion() {
        return tail;
    }
}

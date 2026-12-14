package io.frankheat.gingersnap;

import io.netty.buffer.*;
import io.netty.channel.*;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.ReferenceCountUtil;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import static org.junit.Assert.*;

public class WebSocketTunnelTest {
    private static final class SlowWriter extends ChannelOutboundHandlerAdapter {
        final ArrayDeque<Object> data = new ArrayDeque<>();
        final ArrayDeque<ChannelPromise> writes = new ArrayDeque<>();

        public void write(ChannelHandlerContext context, Object value, ChannelPromise promise) {
            data.add(value);
            writes.add(promise);
        }

        void drain() {
            while (!data.isEmpty()) {
                ReferenceCountUtil.release(data.remove());
                writes.remove().setSuccess();
            }
        }
    }

    @Test
    public void slowPeerPausesReadingUntilPendingWritesDrain() throws Exception {
        var slow = new SlowWriter();
        var origin = new EmbeddedChannel();
        var browser = new EmbeddedChannel(slow);
        var failure = new AtomicReference<Throwable>();
        var tunnel = new WebSocketTunnel(origin, failure::set);
        tunnel.attach(browser, () -> {});
        browser.runPendingTasks();
        origin.runPendingTasks();
        assertTrue(origin.config().isAutoRead());
        var bytes =
                Unpooled.buffer(WebSocketTunnel.HIGH_WATER).writeZero(WebSocketTunnel.HIGH_WATER);
        origin.writeInbound(bytes);
        assertFalse(origin.config().isAutoRead());
        assertEquals(1, slow.writes.size());
        assertEquals(1, bytes.refCnt());
        slow.drain();
        origin.runPendingTasks();
        assertTrue(origin.config().isAutoRead());
        assertEquals(0, bytes.refCnt());
        assertNull(failure.get());
        tunnel.close();
        browser.runPendingTasks();
        origin.runPendingTasks();
        origin.finishAndReleaseAll();
        browser.finishAndReleaseAll();
    }

    @Test
    public void failedUpgradeBufferIsReleasedAndConnectionClosed() {
        var origin = new EmbeddedChannel();
        var failure = new AtomicReference<Throwable>();
        new WebSocketTunnel(origin, failure::set);
        var bytes =
                Unpooled.buffer(WebSocketTunnel.MAX_EARLY + 1)
                        .writeZero(WebSocketTunnel.MAX_EARLY + 1);
        origin.writeInbound(bytes);
        origin.runPendingTasks();
        assertNotNull(failure.get());
        assertFalse(origin.isActive());
        assertEquals(0, bytes.refCnt());
        origin.finishAndReleaseAll();
    }
}

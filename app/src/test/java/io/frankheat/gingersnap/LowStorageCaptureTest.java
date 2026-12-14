package io.frankheat.gingersnap;

import org.junit.Test;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.*;
import java.nio.file.*;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.Assert.*;
import static io.frankheat.gingersnap.HttpCodec.*;

public class LowStorageCaptureTest {
    @Test
    public void optionalCaptureDiscardsBodyWithoutInterruptingAnyForwardedChunks()
            throws Exception {
        StorageGuard previous = StorageGuard.current;
        Path directory = Files.createTempDirectory("storage-capture");
        AtomicLong free = new AtomicLong(StorageGuard.RESUME_BYTES * 2);
        var guard = new StorageGuard(free::get, () -> {});
        StorageGuard.current = guard;
        MessageBody.configure(directory.toFile());
        var capture = new UpstreamResponseCapture(Protocol.HTTP_1_1, false, () -> true);
        var channel = new EmbeddedChannel(capture);
        try {
            var head = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK);
            head.headers().set(HttpHeaderNames.CONTENT_LENGTH, MessageBody.MEMORY_LIMIT + 7);
            channel.writeInbound(head);
            assertSame(head, channel.readInbound());
            var first =
                    new DefaultHttpContent(
                            Unpooled.wrappedBuffer(new byte[MessageBody.MEMORY_LIMIT + 1]));
            channel.writeInbound(first);
            assertSame(first, channel.readInbound());
            first.release();
            free.set(0);
            guard.refresh(true);
            var last = new DefaultLastHttpContent(Unpooled.wrappedBuffer(new byte[6]));
            channel.writeInbound(last);
            assertSame(last, channel.readInbound());
            last.release();
            assertEquals(200, capture.response().status());
            assertEquals(0, capture.response().content().length());
            assertFalse(capture.response().content().omission().isEmpty());
            assertEquals(0, directory.toFile().listFiles().length);
        } finally {
            channel.finishAndReleaseAll();
            StorageGuard.current = previous;
            directory.toFile().deleteOnExit();
        }
    }

    @Test
    public void mandatoryUploadStorageRemainsBoundedAndReturnsAStorageError() throws Exception {
        StorageGuard previous = StorageGuard.current;
        try {
            StorageGuard.current = new StorageGuard(() -> 0, () -> {});
            try (var body = new MessageBody.Builder()) {
                var bytes = Unpooled.wrappedBuffer(new byte[MessageBody.MEMORY_LIMIT + 1]);
                try {
                    body.append(bytes);
                    fail("Must not put a large upload in RAM when disk is full");
                } catch (StorageGuard.Unavailable expected) {
                } finally {
                    bytes.release();
                }
            }
        } finally {
            StorageGuard.current = previous;
        }
    }
}

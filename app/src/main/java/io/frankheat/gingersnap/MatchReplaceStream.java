package io.frankheat.gingersnap;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.util.*;
import java.util.concurrent.*;
import static io.frankheat.gingersnap.HttpCodec.*;

/** Bounded body transformation. Overflow and continuous streams immediately fall back to forwarding. */
final class MatchReplaceStream implements HttpTransport.ResponseStream, AutoCloseable {
    private static final ScheduledThreadPoolExecutor TIMER =
            new ScheduledThreadPoolExecutor(
                    1,
                    r -> {
                        Thread t = new Thread(r, "gingersnap-match-replace");
                        t.setDaemon(true);
                        return t;
                    });

    static {
        TIMER.setRemoveOnCancelPolicy(true);
    }

    private static final Semaphore BUFFERS = new Semaphore(8);
    private final MatchReplace rules;
    private final URI uri;
    private final HttpTransport.ResponseStream downstream;
    private CompletableFuture<Void> tail = CompletableFuture.completedFuture(null);
    private ScheduledFuture<?> deadline;
    private Response head, modified;
    private ByteArrayOutputStream buffer;
    private boolean reserved, completedBuffer, highlighted;
    private String note = "";

    MatchReplaceStream(MatchReplace rules, URI uri, HttpTransport.ResponseStream downstream) {
        this.rules = rules;
        this.uri = uri;
        this.downstream = downstream;
    }

    public synchronized boolean started() {
        return head != null;
    }

    public boolean requiresCapture() {
        return false;
    }

    public synchronized CompletableFuture<Void> start(Response value) {
        head = value;
        boolean body = rules.bodyRules(MatchReplace.Tool.PROXY, uri);
        String type = header(head.headers(), "Content-Type").toLowerCase(Locale.ROOT);
        long length = -1;
        try {
            length = Long.parseLong(header(head.headers(), "Content-Length"));
        } catch (NumberFormatException ignored) {
        }
        if (body
                && length <= MatchReplace.LIMIT
                && !type.startsWith("text/event-stream")
                && (reserved = BUFFERS.tryAcquire())) {
            buffer = new ByteArrayOutputStream();
            deadline = TIMER.schedule(this::flushDeadline, 1, TimeUnit.SECONDS);
            return CompletableFuture.completedFuture(null);
        }
        return startUnbuffered();
    }

    private CompletableFuture<Void> startUnbuffered() {
        var edit = rules.response(MatchReplace.Tool.PROXY, uri, head, false);
        modified = edit.value();
        note = edit.note();
        highlighted = edit.highlighted();
        return sendHead(modified);
    }

    public synchronized CompletableFuture<Void> content(
            byte[] bytes, List<Header> trailers, boolean last) {
        if (buffer == null) return sendContent(bytes, trailers, last);
        if (buffer.size() + bytes.length > MatchReplace.LIMIT) {
            byte[] prefix = buffer.toByteArray();
            buffer = null;
            release();
            startUnbuffered();
            sendContent(prefix, List.of(), false);
            return sendContent(bytes, trailers, last);
        }
        buffer.write(bytes, 0, bytes.length);
        if (!last) return CompletableFuture.completedFuture(null);
        completedBuffer = true;
        Response whole =
                new Response(
                        head.status(),
                        head.reason(),
                        head.headers(),
                        buffer.toByteArray(),
                        head.protocol(),
                        trailers);
        buffer = null;
        release();
        var edit = rules.response(MatchReplace.Tool.PROXY, uri, whole, true);
        modified = edit.value();
        note = edit.note();
        highlighted = edit.highlighted();
        sendHead(modified);
        return sendContent(modified.body(), modified.trailers(), true);
    }

    synchronized MatchReplace.Result<Response> finish(Response captured) {
        if (modified == null) return new MatchReplace.Result<>(captured, note, highlighted);
        // Unbuffered delivery changed only headers; retain the complete file-backed capture.
        Response result =
                !completedBuffer
                        ? new Response(
                                captured.status(),
                                captured.reason(),
                                modified.headers(),
                                captured.content(),
                                captured.protocol(),
                                captured.trailers())
                        : modified;
        return new MatchReplace.Result<>(
                MessageVersions.same(captured, result) ? captured : result, note, highlighted);
    }

    private CompletableFuture<Void> sendHead(Response value) {
        tail = tail.thenCompose(v -> downstream.start(value));
        return tail;
    }

    private CompletableFuture<Void> sendContent(byte[] bytes, List<Header> trailers, boolean last) {
        tail = tail.thenCompose(v -> downstream.content(bytes, trailers, last));
        return tail;
    }

    private void release() {
        if (deadline != null) {
            deadline.cancel(false);
            deadline = null;
        }
        if (reserved) {
            reserved = false;
            BUFFERS.release();
        }
    }

    private synchronized void flushDeadline() {
        if (buffer == null) return;
        byte[] prefix = buffer.toByteArray();
        buffer = null;
        release();
        startUnbuffered();
        sendContent(prefix, List.of(), false);
    }

    public synchronized void close() {
        buffer = null;
        release();
    }
}

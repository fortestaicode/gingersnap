package io.frankheat.gingersnap;

import java.io.IOException;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.Exchange;

/** Persistence policy only: live forwarding, Intercept and downloads retain their full bodies. */
record CapturePolicy(Bodies bodies, long limit) {
    enum Bodies {
        BOTH,
        REQUEST,
        RESPONSE,
        NONE
    }

    static final long[] LIMITS = {
        0, 64 * 1024, 256 * 1024, 1024 * 1024, 4 * 1024 * 1024, 8 * 1024 * 1024
    };
    static final CapturePolicy DEFAULT = new CapturePolicy(Bodies.BOTH, 0);

    CapturePolicy {
        if (bodies == null) throw new IllegalArgumentException("Choose which bodies to save");
        boolean valid = false;
        for (long value : LIMITS) valid |= limit == value;
        if (!valid) throw new IllegalArgumentException("Unsupported capture limit");
    }

    String encode() {
        return bodies.name() + ":" + limit;
    }

    static CapturePolicy decode(String value) throws IOException {
        try {
            String[] parts = value.split(":", -1);
            if (parts.length != 2) throw new IllegalArgumentException();
            return new CapturePolicy(Bodies.valueOf(parts[0]), Long.parseLong(parts[1]));
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid saved capture policy", e);
        }
    }

    private MessageBody body(MessageBody source, boolean request) {
        if (!source.omission().isEmpty()) return source;
        boolean save =
                bodies == Bodies.BOTH || bodies == (request ? Bodies.REQUEST : Bodies.RESPONSE);
        long size = save ? (limit == 0 ? source.length() : Math.min(limit, source.length())) : 0;
        if (size == source.length()) return source;
        String note =
                save
                        ? "Partial body capture: saved "
                                + size
                                + " of "
                                + source.length()
                                + " bytes (project capture limit)."
                        : "Body not saved by project capture settings ("
                                + source.length()
                                + " bytes transferred).";
        return source.prefix(size, note);
    }

    Exchange apply(Exchange x) {
        Request r = request(x.request()),
                original = x.originalRequest() == null ? null : request(x.originalRequest());
        Response response = x.response() == null ? null : response(x.response()),
                originalResponse =
                        x.originalResponse() == null ? null : response(x.originalResponse());
        return new Exchange(
                x.id(),
                x.time(),
                x.source(),
                r,
                response,
                x.state(),
                x.durationMs(),
                x.error(),
                x.bytes(),
                x.responseBytes(),
                x.sequenceNumber(),
                original,
                originalResponse,
                x.quietRequest(),
                x.quietResponse());
    }

    private Request request(Request r) {
        return new Request(
                r.method(),
                r.uri(),
                r.headers(),
                body(r.content(), true),
                r.protocol(),
                r.trailers());
    }

    private Response response(Response r) {
        return new Response(
                r.status(),
                r.reason(),
                r.headers(),
                body(r.content(), false),
                r.protocol(),
                r.trailers());
    }

    static final String INCOMPLETE =
            "This request body was not fully captured. Capture the complete request before sending it again.";

    static void requireComplete(Request request) throws IOException {
        if (!request.content().omission().isEmpty()) throw new IOException(INCOMPLETE);
    }
}

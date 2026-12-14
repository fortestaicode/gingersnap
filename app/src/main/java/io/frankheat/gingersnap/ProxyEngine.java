package io.frankheat.gingersnap;

import javax.net.ssl.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import static io.frankheat.gingersnap.HttpCodec.*;

/** Explicit HTTP proxy with configurable IPv4 listeners and local browser access with CONNECT MITM and a bounded interception queue. */
public final class ProxyEngine {
    public record Exchange(
            String id,
            long time,
            String source,
            Request request,
            Response response,
            String state,
            long durationMs,
            String error,
            long storedBytes,
            long storedResponseBytes,
            long sequenceNumber,
            Request originalRequest,
            Response originalResponse,
            boolean quietRequest,
            boolean quietResponse) {
        public Exchange(
                String id,
                long time,
                String source,
                Request request,
                Response response,
                String state,
                long durationMs,
                String error,
                long storedBytes,
                long storedResponseBytes,
                long sequenceNumber,
                Request originalRequest,
                Response originalResponse) {
            this(
                    id,
                    time,
                    source,
                    request,
                    response,
                    state,
                    durationMs,
                    error,
                    storedBytes,
                    storedResponseBytes,
                    sequenceNumber,
                    originalRequest,
                    originalResponse,
                    false,
                    false);
        }

        public Exchange quiet(boolean request, boolean response) {
            return new Exchange(
                    id,
                    time,
                    source,
                    this.request,
                    this.response,
                    state,
                    durationMs,
                    error,
                    storedBytes,
                    storedResponseBytes,
                    sequenceNumber,
                    originalRequest,
                    originalResponse,
                    request,
                    response);
        }

        public Exchange(
                String id,
                long time,
                String source,
                Request request,
                Response response,
                String state,
                long durationMs,
                String error,
                long storedBytes,
                long storedResponseBytes,
                long sequenceNumber) {
            this(
                    id,
                    time,
                    source,
                    request,
                    response,
                    state,
                    durationMs,
                    error,
                    storedBytes,
                    storedResponseBytes,
                    sequenceNumber,
                    null,
                    null);
        }

        public Exchange(
                String id,
                long time,
                String source,
                Request request,
                Response response,
                String state,
                long durationMs,
                String error) {
            this(id, time, source, request, response, state, durationMs, error, -1, -1, 0);
        }

        public Exchange(
                String id,
                long time,
                String source,
                Request request,
                Response response,
                String state,
                long durationMs,
                String error,
                long storedBytes) {
            this(id, time, source, request, response, state, durationMs, error, storedBytes, -1, 0);
        }

        public Exchange(
                String id,
                long time,
                String source,
                Request request,
                Response response,
                String state,
                long durationMs,
                String error,
                long storedBytes,
                long storedResponseBytes) {
            this(
                    id,
                    time,
                    source,
                    request,
                    response,
                    state,
                    durationMs,
                    error,
                    storedBytes,
                    storedResponseBytes,
                    0);
        }

        public Exchange withSequenceNumber(long value) {
            return new Exchange(
                    id,
                    time,
                    source,
                    request,
                    response,
                    state,
                    durationMs,
                    error,
                    storedBytes,
                    storedResponseBytes,
                    value,
                    originalRequest,
                    originalResponse,
                    quietRequest,
                    quietResponse);
        }

        public Exchange originals(Request request, Response response) {
            return new Exchange(
                    id,
                    time,
                    source,
                    this.request,
                    this.response,
                    state,
                    durationMs,
                    error,
                    storedBytes,
                    storedResponseBytes,
                    sequenceNumber,
                    request,
                    response,
                    quietRequest,
                    quietResponse);
        }

        public long responseBytes() {
            return response == null || storedResponseBytes == -2
                    ? -1
                    : storedResponseBytes >= 0 ? storedResponseBytes : response.content().length();
        }

        public long bytes() {
            return storedBytes >= 0
                    ? storedBytes
                    : request.content().length()
                            + (response == null ? 0 : response.content().length());
        }

        public Exchange summary() {
            return new Exchange(
                    id,
                    time,
                    source,
                    new Request(
                            request.method(),
                            request.uri(),
                            List.of(),
                            new byte[0],
                            request.protocol()),
                    response == null
                            ? null
                            : new Response(
                                    response.status(),
                                    response.reason(),
                                    List.of(),
                                    new byte[0],
                                    response.protocol()),
                    state,
                    durationMs,
                    error,
                    bytes(),
                    responseBytes() < 0 ? -2 : responseBytes(),
                    sequenceNumber);
        }
    }

    public record Pending(
            Exchange exchange,
            CompletableFuture<Request> decision,
            CompletableFuture<Response> responseDecision,
            long number) {
        public boolean responseStage() {
            return responseDecision != null;
        }

        public String key() {
            return exchange.id() + (responseStage() ? ":response" : "");
        }

        void release() {
            if (responseStage()) responseDecision.complete(exchange.response());
            else decision.complete(exchange.request());
        }

        void drop() {
            if (responseStage()) responseDecision.complete(null);
            else decision.complete(null);
        }
    }

    public interface Listener {
        void exchange(Exchange item);

        void changed();

        void error(String message);

        /** Completes when captures already published by this listener have reached storage. */
        default CompletableFuture<Void> persistenceBarrier() {
            return CompletableFuture.completedFuture(null);
        }
    }

    private final CertificateAuthority ca;
    private final Listener listener;
    private final HttpTransport transport;
    private final Semaphore interceptionSlots = new Semaphore(64);
    private final Semaphore responseBufferBytes = new Semaphore(32 * 1024 * 1024);
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    private long nextPendingNumber;

    private Pending enqueue(
            Exchange exchange,
            CompletableFuture<Request> request,
            CompletableFuture<Response> response) {
        synchronized (pending) {
            Pending item = new Pending(exchange, request, response, ++nextPendingNumber);
            pending.put(item.key(), item);
            return item;
        }
    }

    private final ProxyRequestQueue requests;
    private final ScheduledThreadPoolExecutor timer =
            new ScheduledThreadPoolExecutor(
                    1,
                    r -> {
                        Thread t = new Thread(r, "gingersnap-intercept-timeout");
                        t.setDaemon(true);
                        return t;
                    });
    private volatile ProxyServer server, networkServer;
    private volatile String listenAddress = ProxyListenAddress.LOCAL;
    private final Set<ProxyServer> retiring = ConcurrentHashMap.newKeySet();
    private volatile boolean intercept;
    private volatile MatchReplace matchReplace = MatchReplace.EMPTY;

    void setMatchReplace(MatchReplace rules) {
        matchReplace = Objects.requireNonNull(rules);
    }

    private volatile InterceptPolicy policy = InterceptPolicy.defaults();

    public ProxyEngine(CertificateAuthority ca, Listener listener) {
        this(ca, listener, new HttpTransport());
    }

    public ProxyEngine(CertificateAuthority ca, Listener listener, HttpTransport transport) {
        this.ca = ca;
        this.listener = listener;
        this.transport = transport;
        timer.setRemoveOnCancelPolicy(true);
        requests =
                new ProxyRequestQueue(
                        listener::persistenceBarrier,
                        error -> listener.error("Saving history: " + error));
    }

    public synchronized void start(int port) throws IOException {
        start(port, ProxyListenAddress.LOCAL);
    }

    public synchronized void start(int port, String address) throws IOException {
        address = ProxyListenAddress.validate(address);
        ProxyListenAddress.requireAvailable(address);
        boolean samePort = running() && (port == 0 || port == port());
        if (samePort && address.equals(listenAddress)) return;
        boolean wildcard = address.equals(ProxyListenAddress.ALL);
        boolean replacingWildcard =
                samePort && (wildcard || listenAddress.equals(ProxyListenAddress.ALL));
        ProxyServer previous = server, previousNetwork = networkServer;
        boolean localReuse = samePort && !replacingWildcard;
        ProxyServer next = localReuse ? server : null, nextNetwork = null;
        int targetPort = samePort ? port() : port;
        if (replacingWildcard) {
            previous.pauseAccept();
            if (previousNetwork != null) previousNetwork.pauseAccept();
        }
        try {
            if (!localReuse) {
                next = newServer();
                next.start(
                        targetPort, wildcard ? ProxyListenAddress.ALL : ProxyListenAddress.LOCAL);
            }
            if (!wildcard && !address.equals(ProxyListenAddress.LOCAL)) {
                nextNetwork = newServer();
                nextNetwork.start(next.port(), address);
            }
        } catch (Exception error) {
            if (next != previous && next != null) next.close();
            if (nextNetwork != null) nextNetwork.close();
            if (replacingWildcard) {
                try {
                    previous.resumeAccept();
                } catch (IOException restore) {
                    error.addSuppressed(restore);
                }
                if (previousNetwork != null)
                    try {
                        previousNetwork.resumeAccept();
                    } catch (IOException restore) {
                        error.addSuppressed(restore);
                    }
            }
            if (error instanceof IOException io) throw io;
            throw new IOException(error.getMessage(), error);
        }
        server = next;
        networkServer = nextNetwork;
        listenAddress = address;
        requests.resume();
        if (previous != null && previous != next) {
            retiring.add(previous);
            previous.retire(() -> retiring.remove(previous));
            previous.closeNetworkConnections();
        }
        if (previousNetwork != null && previousNetwork != nextNetwork) previousNetwork.close();
        listener.changed();
    }

    private ProxyServer newServer() {
        ProxyServer server = new ProxyServer(ca, this::handle, listener::error);
        server.onIncomplete(
                (request, error) ->
                        listener.exchange(
                                new Exchange(
                                        UUID.randomUUID().toString(),
                                        System.currentTimeMillis(),
                                        "Browser",
                                        request,
                                        null,
                                        error instanceof EOFException
                                                ? "Client disconnected"
                                                : "Error",
                                        0,
                                        error.getMessage())));
        return server;
    }

    public String listenAddress() {
        return listenAddress;
    }

    public int port() {
        ProxyServer current = server;
        return current == null ? -1 : current.port();
    }

    public boolean running() {
        ProxyServer current = server;
        return current != null && current.running();
    }

    public boolean intercepting() {
        return intercept;
    }

    public List<Pending> pending() {
        return pending.values().stream().sorted(Comparator.comparingLong(Pending::number)).toList();
    }

    public void setIntercept(boolean enabled) {
        intercept = enabled;
        if (!enabled) pending.values().forEach(Pending::release);
        listener.changed();
    }

    public InterceptPolicy interceptionPolicy() {
        return policy;
    }

    public void setInterceptionPolicy(InterceptPolicy value) {
        policy = Objects.requireNonNull(value);
        pending.values()
                .forEach(
                        p -> {
                            if (!matches(
                                    p.responseStage()
                                            ? InterceptPolicy.Stage.RESPONSE
                                            : InterceptPolicy.Stage.REQUEST,
                                    p.exchange.request(),
                                    p.exchange.response())) p.release();
                        });
        listener.changed();
    }

    private boolean matches(InterceptPolicy.Stage stage, Request request, Response response) {
        return !StorageGuard.paused() && intercept && policy.matches(stage, request, response);
    }

    public void setScope(String value) {
        InterceptPolicy current = policy;
        setInterceptionPolicy(
                new InterceptPolicy(
                        current.requests(),
                        current.responses(),
                        value,
                        current.inScope(),
                        current.scope(),
                        current.requestFilters(),
                        current.responseFilters()));
    }

    public String scope() {
        return policy.hostContains();
    }

    public boolean decide(String id, Request edited) {
        Pending item = pending.get(id);
        return item != null && !item.responseStage() && item.decision.complete(edited);
    }

    public boolean decideResponse(String key, Response edited) {
        Pending item = pending.get(key);
        if (item == null) item = pending.get(key + ":response");
        return item != null && item.responseStage() && item.responseDecision.complete(edited);
    }

    public synchronized void stop() {
        intercept = false;
        requests.pause();
        ProxyServer current = server, network = networkServer;
        server = null;
        networkServer = null;
        listenAddress = ProxyListenAddress.LOCAL;
        if (current != null) current.close();
        if (network != null) network.close();
        for (ProxyServer previous : List.copyOf(retiring)) previous.close();
        retiring.clear();
        pending.values().forEach(Pending::drop);
        listener.changed();
    }

    public void close() {
        stop();
        requests.close();
        timer.shutdownNow();
        transport.close();
    }

    private void handle(Request original, ProxyServer.Delivery delivery) {
        MatchReplace rules = matchReplace;
        var transformed = rules.request(MatchReplace.Tool.PROXY, original);
        Request request = transformed.value();
        if (!running()) {
            delivery.send(HttpCodec.error(503, "Proxy stopped"));
            return;
        }
        long started = System.nanoTime();
        Exchange initial =
                new Exchange(
                                UUID.randomUUID().toString(),
                                System.currentTimeMillis(),
                                "Browser",
                                original,
                                null,
                                "In progress",
                                0,
                                transformed.note())
                        .quiet(!transformed.highlighted(), false);
        if (matches(InterceptPolicy.Stage.REQUEST, request, null)) {
            if (!interceptionSlots.tryAcquire()) {
                failed(initial, started, new IOException("Interception queue is full"), delivery);
                return;
            }
            Exchange waiting =
                    new Exchange(
                                    initial.id,
                                    initial.time,
                                    initial.source,
                                    request,
                                    null,
                                    "Pending",
                                    0,
                                    initial.error)
                            .originals(
                                    MessageVersions.same(original, request) ? null : original, null)
                            .quiet(initial.quietRequest, false);
            CompletableFuture<Request> decision = new CompletableFuture<>();
            enqueue(waiting, decision, null);
            listener.exchange(waiting);
            listener.changed();
            ScheduledFuture<?> deadline;
            try {
                deadline =
                        timer.schedule(
                                () ->
                                        decision.completeExceptionally(
                                                new IOException(
                                                        "Interception timed out after 120 seconds")),
                                120,
                                TimeUnit.SECONDS);
            } catch (RejectedExecutionException stopped) {
                pending.remove(initial.id);
                interceptionSlots.release();
                failed(initial, started, new IOException("Proxy closed"), delivery);
                return;
            }
            delivery.onClosed(
                    () ->
                            decision.completeExceptionally(
                                    new IOException("Browser stream closed while intercepted")));
            decision.whenComplete(
                    (edited, error) -> {
                        deadline.cancel(false);
                        pending.remove(initial.id);
                        interceptionSlots.release();
                        listener.changed();
                        if (error != null) {
                            failed(initial, started, error, delivery);
                            return;
                        }
                        if (edited == null) {
                            Exchange dropped =
                                    new Exchange(
                                                    initial.id,
                                                    initial.time,
                                                    initial.source,
                                                    request,
                                                    HttpCodec.error(
                                                                    403,
                                                                    "Request dropped by Gingersnap")
                                                            .withProtocol(request.protocol()),
                                                    "Dropped",
                                                    elapsed(started),
                                                    initial.error)
                                            .originals(
                                                    MessageVersions.same(original, request)
                                                            ? null
                                                            : original,
                                                    null)
                                            .quiet(initial.quietRequest, false);
                            listener.exchange(dropped);
                            deliver(delivery, dropped);
                        } else
                            dispatch(
                                    initial.quiet(
                                            initial.quietRequest
                                                    && MessageVersions.same(request, edited),
                                            false),
                                    edited,
                                    started,
                                    delivery,
                                    edited.protocol() != original.protocol(),
                                    rules);
                    });
            if (!running()) decision.complete(null);
            else if (!matches(InterceptPolicy.Stage.REQUEST, request, null))
                decision.complete(request);
        } else dispatch(initial, request, started, delivery, false, rules);
    }

    private void dispatch(
            Exchange initial,
            Request request,
            long started,
            ProxyServer.Delivery delivery,
            boolean explicitProtocol,
            MatchReplace rules) {
        Exchange sending =
                new Exchange(
                                initial.id,
                                initial.time,
                                initial.source,
                                request,
                                null,
                                "In progress",
                                0,
                                initial.error)
                        .originals(
                                MessageVersions.same(initial.request, request)
                                        ? null
                                        : initial.request,
                                null)
                        .quiet(initial.quietRequest, false);
        listener.exchange(sending);
        ProxyRequestQueue.Ticket ticket =
                requests.submit(
                        new ProxyRequestQueue.Work() {
                            public void failed(IOException error, int status) {
                                listener.exchange(
                                        new Exchange(
                                                        sending.id,
                                                        sending.time,
                                                        sending.source,
                                                        request,
                                                        null,
                                                        error instanceof EOFException
                                                                ? "Client disconnected"
                                                                : "Error",
                                                        elapsed(started),
                                                        error.getMessage())
                                                .originals(
                                                        sending.originalRequest,
                                                        sending.originalResponse)
                                                .quiet(
                                                        sending.quietRequest,
                                                        sending.quietResponse));
                                if (delivery.open())
                                    delivery.send(
                                            HttpCodec.error(
                                                    status, "Gingersnap: " + error.getMessage()));
                            }

                            public void run(ProxyRequestQueue.Ticket ticket) {
                                BrowserResponseRelay relay = new BrowserResponseRelay(delivery);
                                MatchReplaceStream rewriting =
                                        new MatchReplaceStream(rules, request.uri(), relay);
                                java.util.concurrent.atomic.AtomicBoolean holding =
                                        new java.util.concurrent.atomic.AtomicBoolean();
                                HttpTransport.ResponseStream stream =
                                        new HttpTransport.ResponseStream() {
                                            public boolean started() {
                                                return held.get() || rewriting.started();
                                            }

                                            public boolean requiresCapture() {
                                                return held.get();
                                            }

                                            private java.util.function.Consumer<IOException>
                                                    cancel = error -> {};

                                            public void onCancellation(
                                                    java.util.function.Consumer<IOException>
                                                            action) {
                                                cancel = action;
                                            }

                                            public CompletableFuture<Void> start(Response head) {
                                                // Event streams have no natural end. Once the page
                                                // is gone, retaining their
                                                // capture would occupy a worker and keep writing
                                                // until the proxy is stopped.
                                                if (header(head.headers(), "Content-Type")
                                                        .split(";", 2)[0]
                                                        .trim()
                                                        .equalsIgnoreCase("text/event-stream")) {
                                                    var cancellation = cancel;
                                                    delivery.onClosed(
                                                            () ->
                                                                    cancellation.accept(
                                                                            new BrowserResponseRelay
                                                                                    .Closed()));
                                                }
                                                held.set(
                                                        matches(
                                                                InterceptPolicy.Stage.RESPONSE,
                                                                request,
                                                                rules.response(
                                                                                MatchReplace.Tool
                                                                                        .PROXY,
                                                                                request.uri(),
                                                                                head,
                                                                                false)
                                                                        .value()));
                                                return held.get()
                                                        ? CompletableFuture.completedFuture(null)
                                                        : rewriting.start(head);
                                            }

                                            public CompletableFuture<Void> content(
                                                    byte[] bytes,
                                                    List<Header> trailers,
                                                    boolean last) {
                                                return held.get()
                                                        ? CompletableFuture.completedFuture(null)
                                                        : rewriting.content(bytes, trailers, last);
                                            }

                                            private final java.util.concurrent.atomic.AtomicBoolean
                                                    held = holding;
                                        };
                                try {
                                    if (!delivery.open())
                                        throw new IOException(
                                                "Browser stream closed before sending");
                                    if (request.uri().getPort() == port()) {
                                        String host = request.uri().getHost();
                                        boolean ownAddress =
                                                host.equals("127.0.0.1")
                                                        || host.equals("localhost")
                                                        || host.equals(listenAddress);
                                        if (listenAddress.equals(ProxyListenAddress.ALL))
                                            ownAddress |=
                                                    ProxyListenAddress.available().stream()
                                                            .anyMatch(
                                                                    option ->
                                                                            option.address()
                                                                                    .equals(host));
                                        if (ownAddress)
                                            throw new IOException("Recursive request to the proxy");
                                    }
                                    if (WebSocketHandshake.requested(request)) {
                                        ticket.beginCapture();
                                        openWebSocket(sending, request, started, delivery, rules);
                                        return;
                                    }
                                    Response response;
                                    try {
                                        ticket.beginCapture();
                                        response =
                                                transport.executeStreaming(
                                                        request, !explicitProtocol, stream);
                                    } catch (IOException e) {
                                        throw new IOException(
                                                "Upstream request failed: " + failure(e), e);
                                    }
                                    Request sent =
                                            NettyMessages.normalized(request, response.protocol());
                                    Response originalResponse = response;
                                    var responseEdit =
                                            holding.get()
                                                    ? rules.response(
                                                            MatchReplace.Tool.PROXY,
                                                            sent.uri(),
                                                            response,
                                                            true)
                                                    : rewriting.finish(response);
                                    response = responseEdit.value();
                                    Exchange captured =
                                            new Exchange(
                                                            initial.id,
                                                            initial.time,
                                                            initial.source,
                                                            sent,
                                                            response,
                                                            response.content().omission().isEmpty()
                                                                    ? "Completed"
                                                                    : "Capture paused",
                                                            elapsed(started),
                                                            MatchReplace.note(
                                                                    initial.error,
                                                                    MatchReplace.note(
                                                                            response.content()
                                                                                    .omission(),
                                                                            responseEdit.note())))
                                                    .originals(
                                                            sending.originalRequest,
                                                            MessageVersions.same(
                                                                            originalResponse,
                                                                            response)
                                                                    ? null
                                                                    : originalResponse)
                                                    .quiet(
                                                            sending.quietRequest,
                                                            !responseEdit.highlighted());
                                    if (holding.get()) {
                                        if (matches(InterceptPolicy.Stage.RESPONSE, sent, response))
                                            holdResponse(captured, delivery);
                                        else {
                                            listener.exchange(captured);
                                            deliver(delivery, captured);
                                        }
                                    } else {
                                        listener.exchange(captured);
                                        deliveryResult(relay.completion(), captured);
                                    }
                                } catch (Exception e) {
                                    IOException cancellation = ticket.cancellation();
                                    if (cancellation != null) {
                                        if (relay.started()) {
                                            delivery.abort();
                                            ProxyEngine.this.failed(
                                                    sending,
                                                    started,
                                                    new IOException(cancellation.getMessage(), e),
                                                    null,
                                                    rewriting);
                                        } else failed(cancellation, 503);
                                    } else if (relay.started()) {
                                        delivery.abort();
                                        ProxyEngine.this.failed(
                                                sending, started, e, null, rewriting);
                                    } else
                                        ProxyEngine.this.failed(
                                                sending,
                                                started,
                                                e,
                                                delivery.upgraded() ? null : delivery);
                                } finally {
                                    rewriting.close();
                                }
                            }
                        },
                        requestWeight(request));
        if (ticket != null) delivery.onClosed(ticket::clientClosed);
    }

    private void openWebSocket(
            Exchange sending,
            Request request,
            long started,
            ProxyServer.Delivery delivery,
            MatchReplace rules)
            throws IOException {
        Request sent = WebSocketHandshake.normalized(request);
        Object lock = new Object();
        Exchange[] opened = {null};
        Throwable[] pending = {null};
        java.util.function.Consumer<Throwable> relayFailure =
                error -> {
                    synchronized (lock) {
                        if (opened[0] == null) {
                            pending[0] = error;
                            return;
                        }
                        Exchange captured = opened[0];
                        listener.exchange(
                                new Exchange(
                                                captured.id(),
                                                captured.time(),
                                                captured.source(),
                                                sent,
                                                captured.response(),
                                                delivery.open() ? "Error" : "Client disconnected",
                                                captured.durationMs(),
                                                error.getMessage())
                                        .originals(
                                                captured.originalRequest, captured.originalResponse)
                                        .quiet(captured.quietRequest, captured.quietResponse));
                    }
                };
        java.util.concurrent.atomic.AtomicReference<MatchReplace.Result<Response>> upgradeEdit =
                new java.util.concurrent.atomic.AtomicReference<>();
        Response originalResponse =
                transport.executeWebSocket(
                        sent,
                        delivery,
                        relayFailure,
                        head -> {
                            var edit =
                                    rules.response(
                                            MatchReplace.Tool.PROXY, sent.uri(), head, false);
                            upgradeEdit.set(edit);
                            return edit.value();
                        });
        var edit =
                upgradeEdit.get() != null
                        ? upgradeEdit.get()
                        : rules.response(
                                MatchReplace.Tool.PROXY, sent.uri(), originalResponse, true);
        Response response = edit.value();
        Exchange captured =
                new Exchange(
                                sending.id(),
                                sending.time(),
                                sending.source(),
                                sent,
                                response,
                                response.content().omission().isEmpty()
                                        ? "Completed"
                                        : "Capture paused",
                                elapsed(started),
                                MatchReplace.note(
                                        sending.error,
                                        MatchReplace.note(
                                                response.content().omission(), edit.note())))
                        .originals(
                                sending.originalRequest,
                                MessageVersions.same(originalResponse, response)
                                        ? null
                                        : originalResponse)
                        .quiet(sending.quietRequest, !edit.highlighted());
        synchronized (lock) {
            opened[0] = captured;
            if (response.status() == 101) {
                listener.exchange(captured);
                if (pending[0] != null) relayFailure.accept(pending[0]);
            }
        }
        if (response.status() != 101) {
            if (matches(InterceptPolicy.Stage.RESPONSE, sent, response))
                holdResponse(captured, delivery);
            else {
                listener.exchange(captured);
                deliver(delivery, captured);
            }
        }
    }

    private static long requestWeight(Request request) {
        long size =
                512L
                        + (request.content().onDisk() ? 1 : request.content().length())
                        + 2L * request.uri().toString().length();
        for (Header header : request.headers())
            size += 64L + 2L * (header.name().length() + header.value().length());
        return size;
    }

    private void holdResponse(Exchange captured, ProxyServer.Delivery delivery) {
        if (!interceptionSlots.tryAcquire()) {
            responseFailed(captured, new IOException("Interception queue is full"), delivery);
            return;
        }
        int retained =
                captured.response.content().onDisk()
                        ? 1
                        : (int) Math.max(1, captured.response.content().length());
        if (!responseBufferBytes.tryAcquire(retained)) {
            interceptionSlots.release();
            responseFailed(
                    captured,
                    new IOException(
                            "Response interception buffer is full; forward or drop queued messages and retry"),
                    delivery);
            return;
        }
        Exchange waiting =
                new Exchange(
                                captured.id,
                                captured.time,
                                captured.source,
                                captured.request,
                                captured.response,
                                "Pending",
                                captured.durationMs,
                                captured.error)
                        .originals(captured.originalRequest, captured.originalResponse)
                        .quiet(captured.quietRequest, captured.quietResponse);
        CompletableFuture<Response> decision = new CompletableFuture<>();
        Pending item = enqueue(waiting, null, decision);
        listener.exchange(waiting);
        listener.changed();
        ScheduledFuture<?> deadline;
        try {
            deadline =
                    timer.schedule(
                            () ->
                                    decision.completeExceptionally(
                                            new IOException(
                                                    "Interception timed out after 120 seconds")),
                            120,
                            TimeUnit.SECONDS);
        } catch (RejectedExecutionException stopped) {
            pending.remove(item.key(), item);
            interceptionSlots.release();
            responseBufferBytes.release(retained);
            responseFailed(captured, new IOException("Proxy closed"), delivery);
            return;
        }
        delivery.onClosed(
                () ->
                        decision.completeExceptionally(
                                new EOFException(
                                        "Browser stream closed while response was intercepted")));
        decision.whenComplete(
                (edited, error) -> {
                    deadline.cancel(false);
                    pending.remove(item.key(), item);
                    interceptionSlots.release();
                    responseBufferBytes.release(retained);
                    listener.changed();
                    if (error != null) {
                        responseFailed(captured, error, delivery);
                        return;
                    }
                    if (edited == null) {
                        Exchange dropped =
                                new Exchange(
                                                captured.id,
                                                captured.time,
                                                captured.source,
                                                captured.request,
                                                captured.response,
                                                "Dropped",
                                                captured.durationMs,
                                                captured.error)
                                        .originals(
                                                captured.originalRequest, captured.originalResponse)
                                        .quiet(captured.quietRequest, captured.quietResponse);
                        listener.exchange(dropped);
                        deliveryResult(
                                delivery.send(
                                        HttpCodec.error(403, "Response dropped by Gingersnap")),
                                dropped);
                    } else {
                        Exchange forwarded =
                                new Exchange(
                                                captured.id,
                                                captured.time,
                                                captured.source,
                                                captured.request,
                                                edited,
                                                "Completed",
                                                captured.durationMs,
                                                captured.error)
                                        .originals(
                                                captured.originalRequest,
                                                captured.originalResponse != null
                                                        ? captured.originalResponse
                                                        : MessageVersions.same(
                                                                        captured.response, edited)
                                                                ? null
                                                                : captured.response)
                                        .quiet(
                                                captured.quietRequest,
                                                captured.quietResponse
                                                        && MessageVersions.same(
                                                                captured.response, edited));
                        listener.exchange(forwarded);
                        deliver(delivery, forwarded);
                    }
                });
        if (!running()) decision.complete(null);
        else if (!matches(InterceptPolicy.Stage.RESPONSE, captured.request, captured.response))
            decision.complete(captured.response);
    }

    private void responseFailed(Exchange captured, Throwable error, ProxyServer.Delivery delivery) {
        String message =
                error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
        String state = clientDisconnected(error) ? "Client disconnected" : "Error";
        listener.exchange(
                new Exchange(
                                captured.id,
                                captured.time,
                                captured.source,
                                captured.request,
                                captured.response,
                                state,
                                captured.durationMs,
                                message)
                        .originals(captured.originalRequest, captured.originalResponse)
                        .quiet(captured.quietRequest, captured.quietResponse));
        if (delivery.open())
            delivery.send(
                    HttpCodec.error(
                            StorageGuard.spaceFailure(error) ? 507 : 502,
                            "Gingersnap: " + message));
    }

    private void failed(
            Exchange initial, long started, Throwable error, ProxyServer.Delivery delivery) {
        failed(initial, started, error, delivery, null);
    }

    private void failed(
            Exchange initial,
            long started,
            Throwable error,
            ProxyServer.Delivery delivery,
            MatchReplaceStream rewriting) {
        String message =
                error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
        Response response = HttpTransport.partialResponse(error),
                original = initial.originalResponse;
        boolean quiet = initial.quietResponse;
        // Once headers have been delivered, an upstream failure must retain the same
        // transformation in History. Never apply body rules again to an incomplete body.
        if (response != null && rewriting != null) {
            Response captured = response;
            var edit = rewriting.finish(captured);
            response = edit.value();
            if (original == null && !MessageVersions.same(captured, response)) original = captured;
            quiet = !edit.highlighted();
            message = MatchReplace.note(message, edit.note());
        }
        listener.exchange(
                new Exchange(
                                initial.id,
                                initial.time,
                                initial.source,
                                HttpTransport.sentOnFailure(initial.request, error),
                                response,
                                abandonedEventStream(error) ? "Client disconnected" : "Error",
                                elapsed(started),
                                message)
                        .originals(initial.originalRequest, original)
                        .quiet(initial.quietRequest, quiet));
        if (delivery != null)
            delivery.send(
                    HttpCodec.error(
                            StorageGuard.spaceFailure(error) ? 507 : 502,
                            "Gingersnap: " + message));
    }

    private static boolean abandonedEventStream(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause())
            if (cause instanceof BrowserResponseRelay.Closed) return true;
        return false;
    }

    private static String failure(Exception error) {
        return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
    }

    private void deliver(ProxyServer.Delivery delivery, Exchange captured) {
        deliveryResult(delivery.send(captured.response()), captured);
    }

    private void deliveryResult(CompletableFuture<Void> delivery, Exchange captured) {
        delivery.whenComplete(
                (unused, error) -> {
                    if (error != null) {
                        boolean disconnected = clientDisconnected(error);
                        String state =
                                captured.state().equals("Dropped")
                                        ? "Dropped"
                                        : disconnected ? "Client disconnected" : "Error";
                        while (error.getCause() != null) error = error.getCause();
                        String message =
                                disconnected
                                        ? "Response captured; browser connection closed before delivery finished: "
                                        : "Response captured; delivery to browser failed: ";
                        listener.exchange(
                                new Exchange(
                                                captured.id(),
                                                captured.time(),
                                                captured.source(),
                                                captured.request(),
                                                captured.response(),
                                                state,
                                                captured.durationMs(),
                                                message
                                                        + failure(
                                                                error instanceof Exception e
                                                                        ? e
                                                                        : new IOException(error)))
                                        .originals(
                                                captured.originalRequest, captured.originalResponse)
                                        .quiet(captured.quietRequest, captured.quietResponse));
                    }
                });
    }

    private static boolean clientDisconnected(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof EOFException
                    || cause instanceof java.nio.channels.ClosedChannelException
                    || cause instanceof SocketException) return true;
            if (cause instanceof io.netty.handler.codec.http2.Http2Exception h2
                    && (h2.error() == io.netty.handler.codec.http2.Http2Error.CANCEL
                            || h2.error() == io.netty.handler.codec.http2.Http2Error.STREAM_CLOSED))
                return true;
        }
        return false;
    }

    public Exchange replay(Request original) {
        MatchReplace rules = matchReplace;
        var requestEdit = rules.request(MatchReplace.Tool.REPEATER, original);
        Request request = requestEdit.value();
        Exchange initial =
                new Exchange(
                                UUID.randomUUID().toString(),
                                System.currentTimeMillis(),
                                "Repeater",
                                request,
                                null,
                                "In progress",
                                0,
                                requestEdit.note())
                        .originals(MessageVersions.same(original, request) ? null : original, null)
                        .quiet(!requestEdit.highlighted(), false);
        listener.exchange(initial);
        long start = System.nanoTime();
        Exchange result;
        try {
            Response received = transport.execute(request);
            var edit = rules.response(MatchReplace.Tool.REPEATER, request.uri(), received, true);
            result =
                    new Exchange(
                                    initial.id,
                                    initial.time,
                                    initial.source,
                                    NettyMessages.normalized(request, request.protocol()),
                                    edit.value(),
                                    "Completed",
                                    elapsed(start),
                                    MatchReplace.note(requestEdit.note(), edit.note()))
                            .originals(
                                    initial.originalRequest,
                                    MessageVersions.same(received, edit.value()) ? null : received)
                            .quiet(initial.quietRequest, !edit.highlighted());
        } catch (Exception e) {
            result =
                    new Exchange(
                                    initial.id,
                                    initial.time,
                                    initial.source,
                                    HttpTransport.sentOnFailure(request, e),
                                    HttpTransport.partialResponse(e),
                                    "Error",
                                    elapsed(start),
                                    "Upstream request failed: " + failure(e))
                            .originals(initial.originalRequest, null)
                            .quiet(initial.quietRequest, false);
        }
        listener.exchange(result);
        return result;
    }

    private static long elapsed(long start) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }
}

package io.frankheat.gingersnap;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.ProxyEngine.Exchange;

/** Bounded workers pull one ordinal at a time. Stop interrupts waits and cancels actual network channels. */
final class IntruderRun {
    interface Sink {
        void state(String state);

        void result(long ordinal, Exchange exchange, List<String> payloads, List<String> extracts)
                throws Exception;

        void failed(String message);
    }

    private final IntruderPlan plan;
    private final Sink sink;
    private final Semaphore global;
    private final ExecutorService workers;
    private final Set<HttpTransport> transports = ConcurrentHashMap.newKeySet();
    private final List<Future<?>> tasks = new CopyOnWriteArrayList<>();
    private final AtomicLong next = new AtomicLong();
    private final AtomicInteger remaining;
    private final AtomicBoolean announced = new AtomicBoolean(), disposed = new AtomicBoolean();
    private final Object gate = new Object();
    private long nextStart;
    private boolean submitted;
    private volatile boolean paused, stopped, finished;
    private volatile String failure = "";
    private final HttpTransport shared;
    private MatchReplace matchReplace = MatchReplace.EMPTY;

    void setMatchReplace(MatchReplace rules) {
        matchReplace = rules;
    }

    IntruderRun(IntruderPlan plan, Semaphore global, Sink sink) {
        this.plan = plan;
        this.global = global;
        this.sink = sink;
        remaining = new AtomicInteger(plan.spec.workers());
        workers =
                Executors.newFixedThreadPool(
                        plan.spec.workers(),
                        r -> {
                            Thread t = new Thread(r, "gingersnap-intruder");
                            t.setDaemon(true);
                            return t;
                        });
        shared = plan.spec.closeConnection() ? null : new HttpTransport(true);
        if (shared != null) transports.add(shared);
    }

    void start() {
        synchronized (gate) {
            if (stopped || submitted) return;
            submitted = true;
            for (int i = 0; i < plan.spec.workers(); i++) tasks.add(workers.submit(this::work));
        }
    }

    private void ready() throws InterruptedException {
        while (!stopped) {
            synchronized (gate) {
                while (!stopped) {
                    if (paused) {
                        gate.wait();
                        continue;
                    }
                    long wait = nextStart - System.nanoTime();
                    if (wait > 0) {
                        TimeUnit.NANOSECONDS.timedWait(gate, wait);
                        continue;
                    }
                    break;
                }
                if (stopped) throw new InterruptedException();
            }
            global.acquire();
            synchronized (gate) {
                if (!stopped && !paused && System.nanoTime() >= nextStart) {
                    nextStart =
                            System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(plan.spec.delayMs());
                    return;
                }
            }
            global.release();
        }
        throw new InterruptedException();
    }

    String state() {
        return !failure.isEmpty()
                ? "Failed"
                : stopped
                        ? "Stopped"
                        : finished
                                ? "Completed"
                                : paused ? "Paused" : announced.get() ? "Running" : "Queued";
    }

    private long claim() {
        long value;
        do {
            value = next.get();
            if (value >= plan.total) return -1;
        } while (!next.compareAndSet(value, value + 1));
        return value;
    }

    private void work() {
        try {
            while (!stopped) {
                long index = claim();
                if (index < 0) break;
                ready();
                Exchange exchange;
                List<String> values = List.of();
                try {
                    if (announced.compareAndSet(false, true)) sink.state("Running");
                    long start = System.nanoTime(), time = System.currentTimeMillis();
                    Request request = plan.spec.original();
                    if (request == null)
                        request =
                                RequestDraft.resolve(
                                        null,
                                        plan.spec.url(),
                                        IntruderPlan.strip(plan.spec.template()),
                                        HttpMessageDocument.Mode.RAW);
                    Request beforeRules = null;
                    boolean requestQuiet = false;
                    try {
                        var candidate = plan.candidate(index);
                        values = candidate.payloads();
                        request = plan.request(candidate);
                        Request original = request;
                        beforeRules = request;
                        var requestEdit = matchReplace.request(MatchReplace.Tool.INTRUDER, request);
                        request = requestEdit.value();
                        requestQuiet = !requestEdit.highlighted();
                        HttpTransport transport = shared == null ? new HttpTransport() : shared;
                        if (shared == null) transports.add(transport);
                        Response response;
                        try {
                            if (stopped) break;
                            response = transport.execute(request);
                        } finally {
                            if (shared == null) {
                                transports.remove(transport);
                                transport.close();
                            }
                        }
                        Response received = response;
                        var responseEdit =
                                matchReplace.response(
                                        MatchReplace.Tool.INTRUDER, request.uri(), response, true);
                        response = responseEdit.value();
                        exchange =
                                new Exchange(
                                                UUID.randomUUID().toString(),
                                                time,
                                                "Intruder",
                                                NettyMessages.normalized(
                                                        request, request.protocol()),
                                                response,
                                                "Completed",
                                                TimeUnit.NANOSECONDS.toMillis(
                                                        System.nanoTime() - start),
                                                MatchReplace.note(
                                                        requestEdit.note(), responseEdit.note()))
                                        .originals(
                                                MessageVersions.same(original, request)
                                                        ? null
                                                        : original,
                                                MessageVersions.same(received, response)
                                                        ? null
                                                        : received)
                                        .quiet(
                                                !requestEdit.highlighted(),
                                                !responseEdit.highlighted());
                    } catch (Exception e) {
                        if (stopped) break;
                        exchange =
                                new Exchange(
                                                UUID.randomUUID().toString(),
                                                time,
                                                "Intruder",
                                                HttpTransport.sentOnFailure(request, e),
                                                HttpTransport.partialResponse(e),
                                                "Error",
                                                TimeUnit.NANOSECONDS.toMillis(
                                                        System.nanoTime() - start),
                                                message(e))
                                        .originals(
                                                beforeRules != null
                                                                && !MessageVersions.same(
                                                                        beforeRules, request)
                                                        ? beforeRules
                                                        : null,
                                                null)
                                        .quiet(requestQuiet, false);
                    }
                } finally {
                    global.release();
                }
                if (!stopped) {
                    List<String> extracted =
                            IntruderExtractor.extract(plan.spec.extractors(), exchange.response());
                    sink.result(index + 1, exchange, values, extracted);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            if (!stopped) {
                failure = message(e);
                sink.failed(failure);
                stop();
            }
        } finally {
            if (remaining.decrementAndGet() == 0) {
                synchronized (gate) {
                    finished = true;
                }
                if (!stopped) sink.state(failure.isEmpty() ? "Completed" : "Failed");
                dispose();
            }
        }
    }

    void pause(boolean value) {
        synchronized (gate) {
            if (stopped || finished) return;
            paused = value;
            gate.notifyAll();
        }
        sink.state(value ? "Paused" : "Running");
    }

    void stop() {
        synchronized (gate) {
            if (stopped || finished) return;
            stopped = true;
            gate.notifyAll();
        }
        for (var transport : transports) transport.cancelAll();
        for (Future<?> task : tasks) task.cancel(true);
        sink.state(failure.isEmpty() ? "Stopped" : "Failed");
        workers.shutdownNow();
        dispose();
    }

    private void dispose() {
        if (!disposed.compareAndSet(false, true)) return;
        workers.shutdown();
        for (var transport : transports) transport.close();
        if (workers.isTerminated() || remaining.get() == 0) plan.close();
        else
            CompletableFuture.runAsync(
                    () -> {
                        try {
                            workers.awaitTermination(45, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        } finally {
                            plan.close();
                        }
                    });
    }

    static String message(Throwable error) {
        while (error.getCause() != null && !(error instanceof UpstreamResponseCapture.Incomplete))
            error = error.getCause();
        return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
    }
}

package io.frankheat.gingersnap;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

/** Bounded admission includes captures awaiting persistence, without tying up worker threads. */
final class ProxyRequestQueue implements AutoCloseable {
    interface Work {
        void run(Ticket ticket);

        void failed(IOException error, int status);
    }

    final class Ticket {
        final Work work;
        final long bytes;
        int state; // 0 waiting, 1 submitted/running, 2 persisting, 3 released
        Thread runner;
        ScheduledFuture<?> deadline;
        boolean captureStarted;
        IOException cancellation;

        Ticket(Work work, long bytes) {
            this.work = work;
            this.bytes = bytes;
        }

        // Once upstream work starts, keep its capture even if WebView hands a download to another
        // client.
        void beginCapture() throws IOException {
            synchronized (ProxyRequestQueue.this) {
                if (cancellation != null) throw cancellation;
                captureStarted = true;
            }
        }

        IOException cancellation() {
            synchronized (ProxyRequestQueue.this) {
                return cancellation;
            }
        }

        void clientClosed() {
            cancel(
                    this,
                    new EOFException("Browser connection closed before request was sent"),
                    false,
                    502);
        }
    }

    private final int concurrency, capacity;
    private final long byteLimit, waitMillis;
    private final Supplier<CompletableFuture<Void>> persistence;
    private final java.util.function.Consumer<Throwable> persistenceError;
    private final ThreadPoolExecutor workers;
    private final ScheduledThreadPoolExecutor timer;
    private final ArrayDeque<Ticket> waiting = new ArrayDeque<>();
    private final Set<Ticket> retained = new HashSet<>();
    private int active;
    private long bytes;
    private boolean paused = true, closed;

    ProxyRequestQueue(
            Supplier<CompletableFuture<Void>> persistence,
            java.util.function.Consumer<Throwable> error) {
        this(16, 256, 32L * 1024 * 1024, 30_000, persistence, error);
    }

    ProxyRequestQueue(
            int concurrency,
            int capacity,
            long byteLimit,
            long waitMillis,
            Supplier<CompletableFuture<Void>> persistence,
            java.util.function.Consumer<Throwable> error) {
        this.concurrency = concurrency;
        this.capacity = capacity;
        this.byteLimit = byteLimit;
        this.waitMillis = waitMillis;
        this.persistence = persistence;
        this.persistenceError = error;
        workers =
                new ThreadPoolExecutor(
                        concurrency,
                        concurrency,
                        30,
                        TimeUnit.SECONDS,
                        new ArrayBlockingQueue<>(concurrency),
                        r -> {
                            Thread t = new Thread(r, "gingersnap-request");
                            t.setDaemon(true);
                            return t;
                        });
        workers.allowCoreThreadTimeOut(true);
        timer =
                new ScheduledThreadPoolExecutor(
                        1,
                        r -> {
                            Thread t = new Thread(r, "gingersnap-request-wait");
                            t.setDaemon(true);
                            return t;
                        });
        timer.setRemoveOnCancelPolicy(true);
    }

    synchronized void resume() {
        if (!closed) paused = false;
    }

    Ticket submit(Work work, long retainedBytes) {
        Ticket ticket = new Ticket(work, Math.max(1, retainedBytes));
        String failure = null;
        synchronized (this) {
            if (paused || closed) failure = "Proxy stopped before request could be sent";
            else if (ticket.bytes > byteLimit - bytes)
                failure = "Proxy request buffer is full; waiting requests exceed the memory limit";
            else if (retained.size() >= concurrency + capacity)
                failure = "Proxy request queue is full; too many requests are waiting";
            else {
                retained.add(ticket);
                bytes += ticket.bytes;
                waiting.addLast(ticket);
                ticket.deadline =
                        timer.schedule(
                                () ->
                                        cancel(
                                                ticket,
                                                new IOException(
                                                        "Request waited more than "
                                                                + waitMillis / 1000.0
                                                                + " seconds for proxy capacity"),
                                                false,
                                                504),
                                waitMillis,
                                TimeUnit.MILLISECONDS);
                pump();
            }
        }
        if (failure != null) {
            work.failed(new IOException(failure), 503);
            return null;
        }
        return ticket;
    }

    private void pump() {
        while (!paused && active < concurrency && !waiting.isEmpty()) {
            Ticket ticket = waiting.removeFirst();
            ticket.deadline.cancel(false);
            ticket.state = 1;
            active++;
            workers.execute(() -> execute(ticket));
        }
    }

    private void execute(Ticket ticket) {
        IOException canceled;
        synchronized (this) {
            ticket.runner = Thread.currentThread();
            canceled = ticket.cancellation;
        }
        try {
            if (canceled == null) ticket.work.run(ticket);
            else ticket.work.failed(canceled, 503);
        } finally {
            synchronized (this) {
                ticket.runner = null;
                ticket.state = 2;
            }
            // A canceled transport restores the interrupt flag; never leak it into persistence or
            // another job.
            Thread.interrupted();
            persist(ticket, true);
        }
    }

    private void cancel(Ticket ticket, IOException reason, boolean force, int status) {
        boolean queued = false;
        synchronized (this) {
            if (ticket.state >= 2
                    || ticket.cancellation != null
                    || (!force && ticket.captureStarted)) return;
            // Queue deadlines must never cancel requests which have already been admitted.
            if (status == 504 && ticket.state != 0) return;
            ticket.cancellation = reason;
            if (ticket.state == 0) {
                waiting.remove(ticket);
                ticket.deadline.cancel(false);
                ticket.state = 2;
                queued = true;
            } else if (ticket.runner != null) ticket.runner.interrupt();
        }
        if (queued) {
            try {
                ticket.work.failed(reason, status);
            } finally {
                persist(ticket, false);
            }
        }
    }

    private void persist(Ticket ticket, boolean occupied) {
        CompletableFuture<Void> barrier;
        try {
            barrier = Objects.requireNonNull(persistence.get());
        } catch (Exception error) {
            barrier = new CompletableFuture<>();
            barrier.completeExceptionally(error);
        }
        barrier.whenComplete(
                (unused, error) -> {
                    synchronized (this) {
                        ticket.state = 3;
                        retained.remove(ticket);
                        bytes -= ticket.bytes;
                        if (occupied) active--;
                        pump();
                    }
                    if (error != null) persistenceError.accept(error);
                });
    }

    void pause() {
        List<Ticket> tickets;
        synchronized (this) {
            paused = true;
            tickets = List.copyOf(retained);
        }
        for (Ticket ticket : tickets)
            cancel(ticket, new IOException("Proxy stopped before request completed"), true, 503);
    }

    synchronized int waitingCount() {
        return waiting.size();
    }

    synchronized int retainedCount() {
        return retained.size();
    }

    int runningWorkers() {
        return workers.getActiveCount();
    }

    @Override
    public void close() {
        synchronized (this) {
            closed = true;
        }
        pause();
        workers.shutdown();
        timer.shutdownNow();
    }
}

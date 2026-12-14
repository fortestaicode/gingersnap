package io.frankheat.gingersnap;

import org.junit.Test;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.Assert.*;

public class ProxyRequestQueueTest {
    private static void until(java.util.function.BooleanSupplier condition) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        while (!condition.getAsBoolean() && System.nanoTime() < end) Thread.sleep(5);
        assertTrue(condition.getAsBoolean());
    }

    private static ProxyRequestQueue.Work blocked(
            CountDownLatch entered, CountDownLatch release, AtomicInteger failures) {
        return new ProxyRequestQueue.Work() {
            public void run(ProxyRequestQueue.Ticket ticket) {
                entered.countDown();
                try {
                    release.await();
                } catch (InterruptedException ignored) {
                }
            }

            public void failed(IOException error, int status) {
                failures.incrementAndGet();
            }
        };
    }

    @Test
    public void persistenceRetainsAdmissionWithoutBlockingWorkers() throws Exception {
        CompletableFuture<Void> storage = new CompletableFuture<>();
        AtomicInteger runs = new AtomicInteger();
        try (var queue =
                new ProxyRequestQueue(2, 4, 1024, 2000, () -> storage, e -> fail(e.toString()))) {
            queue.resume();
            var work =
                    new ProxyRequestQueue.Work() {
                        public void run(ProxyRequestQueue.Ticket t) {
                            runs.incrementAndGet();
                        }

                        public void failed(IOException e, int s) {
                            fail(e.toString());
                        }
                    };
            for (int i = 0; i < 6; i++) queue.submit(work, 1);
            until(() -> runs.get() == 2 && queue.runningWorkers() == 0);
            assertEquals(4, queue.waitingCount());
            assertEquals(6, queue.retainedCount());
            storage.complete(null);
            until(() -> queue.retainedCount() == 0);
            assertEquals(6, runs.get());
        } finally {
            storage.complete(null);
        }
    }

    @Test
    public void queueTimeoutIsDistinctAndNeverSendsExpiredRequest() throws Exception {
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicInteger status = new AtomicInteger(), runs = new AtomicInteger();
        try (var queue =
                new ProxyRequestQueue(
                        1, 2, 1024, 80, () -> CompletableFuture.completedFuture(null), e -> {})) {
            queue.resume();
            queue.submit(blocked(entered, release, new AtomicInteger()), 1);
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            queue.submit(
                    new ProxyRequestQueue.Work() {
                        public void run(ProxyRequestQueue.Ticket t) {
                            runs.incrementAndGet();
                        }

                        public void failed(IOException e, int s) {
                            assertTrue(e.getMessage().contains("waited"));
                            status.set(s);
                        }
                    },
                    1);
            until(() -> status.get() == 504);
            assertEquals(0, queue.waitingCount());
            release.countDown();
            until(() -> queue.retainedCount() == 0);
            assertEquals(0, runs.get());
        } finally {
            release.countDown();
        }
    }

    @Test
    public void canceledQueuedRequestsAreRemovedAndDoNotReachUpstream() throws Exception {
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicInteger failures = new AtomicInteger(), runs = new AtomicInteger();
        try (var queue =
                new ProxyRequestQueue(
                        1, 8, 1024, 2000, () -> CompletableFuture.completedFuture(null), e -> {})) {
            queue.resume();
            queue.submit(blocked(entered, release, failures), 1);
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            for (int i = 0; i < 100; i++) {
                var ticket =
                        queue.submit(
                                new ProxyRequestQueue.Work() {
                                    public void run(ProxyRequestQueue.Ticket t) {
                                        runs.incrementAndGet();
                                    }

                                    public void failed(IOException e, int s) {
                                        assertTrue(e instanceof EOFException);
                                        failures.incrementAndGet();
                                    }
                                },
                                1);
                assertNotNull(ticket);
                ticket.clientClosed();
            }
            assertEquals(0, queue.waitingCount());
            assertEquals(1, queue.retainedCount());
            assertEquals(100, failures.get());
            release.countDown();
            until(() -> queue.retainedCount() == 0);
            assertEquals(0, runs.get());
        } finally {
            release.countDown();
        }
    }

    @Test
    public void browserCloseCancelsUnsentWorkButPreservesStartedCapture() throws Exception {
        AtomicInteger failures = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        try (var queue =
                new ProxyRequestQueue(
                        1, 2, 1024, 2000, () -> CompletableFuture.completedFuture(null), e -> {})) {
            queue.resume();
            var first = queue.submit(blocked(entered, release, failures), 1);
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            first.clientClosed();
            until(() -> queue.retainedCount() == 0);
            CountDownLatch capturing = new CountDownLatch(1);
            var second =
                    queue.submit(
                            new ProxyRequestQueue.Work() {
                                public void run(ProxyRequestQueue.Ticket t) {
                                    try {
                                        t.beginCapture();
                                    } catch (IOException e) {
                                        throw new AssertionError(e);
                                    }
                                    capturing.countDown();
                                    try {
                                        release.await();
                                    } catch (InterruptedException e) {
                                        fail("Capture interrupted");
                                    }
                                }

                                public void failed(IOException e, int s) {
                                    fail(e.toString());
                                }
                            },
                            1);
            assertTrue(capturing.await(2, TimeUnit.SECONDS));
            second.clientClosed();
            Thread.sleep(80);
            assertEquals(1, queue.retainedCount());
            release.countDown();
            until(() -> queue.retainedCount() == 0);
        } finally {
            release.countDown();
        }
    }

    @Test
    public void byteCapacityAndStoppedErrorsAreDistinctAndRestartRecovers() throws Exception {
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        List<String> errors = new CopyOnWriteArrayList<>();
        var rejected =
                new ProxyRequestQueue.Work() {
                    public void run(ProxyRequestQueue.Ticket t) {
                        fail();
                    }

                    public void failed(IOException e, int status) {
                        assertEquals(503, status);
                        errors.add(e.getMessage());
                    }
                };
        try (var queue =
                new ProxyRequestQueue(
                        1, 2, 10, 2000, () -> CompletableFuture.completedFuture(null), e -> {})) {
            assertNull(queue.submit(rejected, 1));
            queue.resume();
            queue.submit(blocked(entered, release, new AtomicInteger()), 8);
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            assertNull(queue.submit(rejected, 3));
            queue.pause();
            until(() -> queue.retainedCount() == 0);
            queue.resume();
            CountDownLatch completed = new CountDownLatch(1);
            queue.submit(
                    new ProxyRequestQueue.Work() {
                        public void run(ProxyRequestQueue.Ticket t) {
                            completed.countDown();
                        }

                        public void failed(IOException e, int s) {
                            fail(e.toString());
                        }
                    },
                    10);
            assertTrue(completed.await(2, TimeUnit.SECONDS));
            assertTrue(errors.get(0).contains("stopped"));
            assertTrue(errors.get(1).contains("memory"));
        } finally {
            release.countDown();
        }
    }

    @Test
    public void canceledQueueKeepsItsMemoryBudgetUntilSaved() throws Exception {
        CompletableFuture<Void> storage = new CompletableFuture<>();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicInteger failures = new AtomicInteger();
        try (var queue = new ProxyRequestQueue(1, 1, 10, 2000, () -> storage, e -> {})) {
            queue.resume();
            queue.submit(blocked(entered, release, failures), 5);
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            var canceled = queue.submit(blocked(new CountDownLatch(1), release, failures), 5);
            assertNotNull(canceled);
            canceled.clientClosed();
            assertEquals(0, queue.waitingCount());
            assertEquals(2, queue.retainedCount());
            assertNull(
                    queue.submit(
                            new ProxyRequestQueue.Work() {
                                public void run(ProxyRequestQueue.Ticket t) {
                                    fail();
                                }

                                public void failed(IOException e, int s) {
                                    assertTrue(e.getMessage().contains("memory"));
                                    failures.incrementAndGet();
                                }
                            },
                            1));
            storage.complete(null);
            until(() -> queue.retainedCount() == 1);
            release.countDown();
            until(() -> queue.retainedCount() == 0);
            assertEquals(2, failures.get());
        } finally {
            storage.complete(null);
            release.countDown();
        }
    }

    @Test
    public void queueCountIsBoundedAndStopDrainsWaitingRequests() throws Exception {
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        AtomicInteger stopped = new AtomicInteger(), full = new AtomicInteger();
        var work =
                new ProxyRequestQueue.Work() {
                    public void run(ProxyRequestQueue.Ticket t) {
                        fail("Queued request reached upstream");
                    }

                    public void failed(IOException e, int s) {
                        assertEquals(503, s);
                        if (e.getMessage().contains("queue is full")) full.incrementAndGet();
                        else if (e.getMessage().contains("stopped")) stopped.incrementAndGet();
                        else fail(e.toString());
                    }
                };
        try (var queue =
                new ProxyRequestQueue(
                        1, 2, 1024, 2000, () -> CompletableFuture.completedFuture(null), e -> {})) {
            queue.resume();
            queue.submit(blocked(entered, release, new AtomicInteger()), 1);
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            assertNotNull(queue.submit(work, 1));
            assertNotNull(queue.submit(work, 1));
            assertNull(queue.submit(work, 1));
            assertEquals(2, queue.waitingCount());
            queue.pause();
            until(() -> queue.retainedCount() == 0);
            assertEquals(0, queue.waitingCount());
            assertEquals(1, full.get());
            assertEquals(2, stopped.get());
        } finally {
            release.countDown();
        }
    }

    @Test
    public void persistenceFailureReleasesAdmissionAndReportsTheCause() throws Exception {
        AtomicInteger runs = new AtomicInteger(), errors = new AtomicInteger();
        CompletableFuture<Void> storage = new CompletableFuture<>();
        try (var queue =
                new ProxyRequestQueue(
                        1,
                        2,
                        1024,
                        2000,
                        () -> storage,
                        e -> {
                            assertTrue(e instanceof IOException);
                            errors.incrementAndGet();
                        })) {
            queue.resume();
            var work =
                    new ProxyRequestQueue.Work() {
                        public void run(ProxyRequestQueue.Ticket t) {
                            runs.incrementAndGet();
                        }

                        public void failed(IOException e, int s) {
                            fail(e.toString());
                        }
                    };
            queue.submit(work, 1);
            queue.submit(work, 1);
            until(() -> runs.get() == 1 && queue.runningWorkers() == 0);
            storage.completeExceptionally(new IOException("Disk full"));
            until(() -> queue.retainedCount() == 0 && errors.get() == 2);
            assertEquals(2, runs.get());
        } finally {
            storage.complete(null);
        }
    }
}

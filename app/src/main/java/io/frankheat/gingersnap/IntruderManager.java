package io.frankheat.gingersnap;

import android.content.Context;
import android.net.Uri;
import android.os.CancellationSignal;
import android.provider.OpenableColumns;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import static io.frankheat.gingersnap.HttpCodec.*;

/** Process-owned runs survive activity changes and are stopped when their project is closed. */
final class IntruderManager {
    private final Session session;
    private final IntruderStore store;
    private final Context context;
    private final ConcurrentMap<String, Job> jobs = new ConcurrentHashMap<>();
    private final Semaphore network = new Semaphore(8, true);
    private final ExecutorService readers =
            Executors.newFixedThreadPool(
                    2,
                    r -> {
                        Thread t = new Thread(r, "gingersnap-intruder-read");
                        t.setDaemon(true);
                        return t;
                    });

    private record PendingState(String project, String run, String state) {}

    private final ConcurrentMap<String, PendingState> pendingStates = new ConcurrentHashMap<>();

    private void persistState(PendingState state) {
        pendingStates.put(state.run(), state);
        if (StorageGuard.paused()) {
            changed();
            return;
        }
        writeState(state);
    }

    private void writeState(PendingState state) {
        session.intruderJob(
                () -> {
                    StorageGuard.requireWritable();
                    if (pendingStates.get(state.run()) != state) return null;
                    store.state(state.project(), state.run(), state.state());
                    pendingStates.remove(state.run(), state);
                    changed();
                    return null;
                });
    }

    void storageRecovered() {
        for (var state : pendingStates.values()) writeState(state);
    }

    private IntruderStore.Run visibleState(IntruderStore.Run run) {
        if (run == null) return null;
        PendingState pending = pendingStates.get(run.id());
        return pending == null
                ? run
                : new IntruderStore.Run(
                        run.id(),
                        run.tab(),
                        run.project(),
                        run.created(),
                        pending.state(),
                        run.total(),
                        run.completed(),
                        run.errors(),
                        run.columns());
    }

    final AtomicLong version = new AtomicLong();

    private static final class Job {
        final IntruderStore.Run run;
        IntruderRun engine;

        Job(IntruderStore.Run run) {
            this.run = run;
        }
    }

    IntruderManager(Context context, Session session, IntruderStore store) {
        this.context = context.getApplicationContext();
        this.session = session;
        this.store = store;
    }

    void changed() {
        version.incrementAndGet();
        session.changed();
    }

    private <T> CompletableFuture<T> read(Callable<T> work) {
        return CompletableFuture.supplyAsync(
                () -> {
                    try {
                        return work.call();
                    } catch (Exception e) {
                        throw new CompletionException(e);
                    }
                },
                readers);
    }

    CompletableFuture<IntruderStore.Workspace> workspace(String owner) {
        return session.intruderJob(() -> store.workspace(owner));
    }

    CompletableFuture<String> preview(IntruderStore.Tab tab) {
        return read(() -> store.preview(tab));
    }

    CompletableFuture<IntruderSpec> draft(String owner, String tab) {
        return read(() -> store.draft(owner, tab));
    }

    CompletableFuture<IntruderStore.Tab> create(String owner, Request request) {
        return create(owner, IntruderSpec.from(request));
    }

    CompletableFuture<IntruderStore.Tab> create(String owner, IntruderSpec spec) {
        return session.intruderJob(
                () -> {
                    StorageGuard.requireWritable();
                    var tab = store.create(owner, spec);
                    changed();
                    return tab;
                });
    }

    CompletableFuture<Void> save(String owner, String tab, IntruderSpec spec) {
        return session.intruderJob(
                () -> {
                    StorageGuard.requireWritable();
                    store.save(owner, tab, spec);
                    return null;
                });
    }

    void select(String owner, String tab) {
        session.intruderJob(
                () -> {
                    store.select(owner, tab);
                    return null;
                });
    }

    CompletableFuture<Void> rename(String owner, String tab, String name) {
        return session.intruderJob(
                () -> {
                    store.rename(owner, tab, name);
                    changed();
                    return null;
                });
    }

    CompletableFuture<Void> reorder(String owner, List<IntruderStore.Tab> tabs) {
        return session.intruderJob(
                () -> {
                    StorageGuard.requireWritable();
                    store.reorder(owner, tabs);
                    return null;
                });
    }

    CompletableFuture<Void> delete(String owner, Set<String> tabs, String fallback) {
        return session.intruderJob(
                () -> {
                    for (Job job : jobs.values())
                        if (job.run.project().equals(owner) && tabs.contains(job.run.tab()))
                            job.engine.stop();
                    store.deleteTabs(owner, tabs, fallback);
                    changed();
                    return null;
                });
    }

    CompletableFuture<List<IntruderStore.Run>> runs(String owner, String tab) {
        return read(() -> store.runs(owner, tab).stream().map(this::visibleState).toList());
    }

    CompletableFuture<IntruderSpec> spec(String owner, String run) {
        return read(() -> store.spec(owner, run));
    }

    CompletableFuture<IntruderStore.Page> page(
            String owner,
            String run,
            IntruderStore.Sort sort,
            boolean ascending,
            String query,
            int limit,
            CancellationSignal signal) {
        return read(
                () -> {
                    var page = store.page(owner, run, sort, ascending, query, limit, signal);
                    return new IntruderStore.Page(
                            page.rows(), page.more(), page.total(), visibleState(page.run()));
                });
    }

    CompletableFuture<ProxyEngine.Exchange> exchange(String owner, String run, long ordinal) {
        return read(() -> store.exchange(owner, run, ordinal));
    }

    CompletableFuture<String> testExtractor(IntruderSpec.Extractor extractor, String text) {
        return read(() -> IntruderExtractor.test(extractor, text));
    }

    CompletableFuture<List<IntruderStore.Wordlist>> wordlists(String owner) {
        return read(() -> store.wordlists(owner));
    }

    CompletableFuture<IntruderStore.Wordlist> importWordlist(String owner, Uri uri) {
        return read(() -> {
                    StorageGuard.requireWritable();
                    String name = "Wordlist";
                    try (var c =
                            context.getContentResolver()
                                    .query(
                                            uri,
                                            new String[] {OpenableColumns.DISPLAY_NAME},
                                            null,
                                            null,
                                            null)) {
                        if (c != null && c.moveToFirst() && c.getString(0) != null)
                            name = c.getString(0);
                    }
                    if (name.length() > 256) name = name.substring(0, 256);
                    try (InputStream input = context.getContentResolver().openInputStream(uri)) {
                        if (input == null) throw new IOException("Cannot read this file");
                        return store.copyWordlist(owner, name, input);
                    }
                })
                .thenCompose(
                        wordlist ->
                                session.intruderJob(
                                        () -> {
                                            store.registerWordlist(owner, wordlist);
                                            changed();
                                            return wordlist;
                                        }));
    }

    CompletableFuture<IntruderStore.Run> start(String owner, String tab, IntruderSpec spec) {
        return session.intruderJob(
                () -> {
                    StorageGuard.requireWritable();
                    if (!owner.equals(session.projectId()))
                        throw new IOException("Open this project before starting Intruder");
                    if (jobs.size() >= 4)
                        throw new IOException(
                                "Stop a run before starting another. Up to 4 runs can be active.");
                    IntruderPlan plan = new IntruderPlan(spec, id -> store.wordlist(owner, id));
                    IntruderStore.Run run;
                    try {
                        run = store.createRun(owner, tab, spec, plan.total);
                    } catch (Exception e) {
                        plan.close();
                        throw e;
                    }
                    Job job = new Job(run);
                    job.engine =
                            new IntruderRun(
                                    plan,
                                    network,
                                    new IntruderRun.Sink() {
                                        public void state(String ignored) {
                                            String current = job.engine.state();
                                            if (List.of("Completed", "Stopped", "Failed")
                                                    .contains(current)) jobs.remove(run.id(), job);
                                            persistState(
                                                    new PendingState(owner, run.id(), current));
                                        }

                                        public void result(
                                                long ordinal,
                                                ProxyEngine.Exchange exchange,
                                                List<String> payloads,
                                                List<String> extracts)
                                                throws Exception {
                                            session.intruderResult(
                                                            run, ordinal, exchange, payloads,
                                                            extracts)
                                                    .get();
                                            changed();
                                        }

                                        public void failed(String error) {
                                            session.error("Intruder: " + error);
                                        }
                                    });
                    job.engine.setMatchReplace(session.matchReplace());
                    jobs.put(run.id(), job);
                    job.engine.start();
                    changed();
                    return run;
                });
    }

    void stopForStorage() {
        for (Job job : List.copyOf(jobs.values())) job.engine.stop();
    }

    void pause(String run, boolean paused) {
        if (!paused && StorageGuard.paused()) return;
        Job job = jobs.get(run);
        if (job != null) job.engine.pause(paused);
    }

    void stop(String run) {
        Job job = jobs.get(run);
        if (job != null) job.engine.stop();
    }

    void stopProject(String owner) {
        for (Job job : List.copyOf(jobs.values()))
            if (job.run.project().equals(owner)) job.engine.stop();
    }

    boolean active(String run) {
        return jobs.containsKey(run);
    }
}

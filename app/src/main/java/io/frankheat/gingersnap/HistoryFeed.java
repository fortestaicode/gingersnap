package io.frankheat.gingersnap;

import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import static io.frankheat.gingersnap.ProxyEngine.Exchange;

/** Indexed pages plus bounded, incremental live updates. No body/header data is retained here. */
final class HistoryFeed implements AutoCloseable {
    static final int PAGE_SIZE = 100;

    interface Loader {
        HistoryStore.Page read(
                String project,
                HistoryQuery query,
                HistoryQuery.Position before,
                int limit,
                CancellationSignal cancellation);
    }

    record Snapshot(
            List<Exchange> items,
            long total,
            boolean loading,
            boolean hasMore,
            long version,
            HistoryQuery query) {}

    private final Loader loader;
    private final Consumer<String> errors;
    private final Runnable changed;
    private final ScheduledExecutorService reader =
            Executors.newSingleThreadScheduledExecutor(
                    r -> {
                        Thread t = new Thread(r, "gingersnap-history-query");
                        t.setDaemon(true);
                        return t;
                    });
    private String project = "";
    private HistoryQuery query = HistoryQuery.all();
    private final Map<String, Exchange> byId = new HashMap<>();
    private NavigableSet<Exchange> ordered = new TreeSet<>(query::compare);
    private List<Exchange> cached = List.of();
    private boolean dirty;
    private long total, countRevision, version, retryAfter;
    private int target = PAGE_SIZE;
    private boolean more;
    private HistoryQuery.Position exhaustedThrough;
    private Pending pending;

    private static final class Pending {
        final String owner;
        final HistoryQuery query;
        final boolean append;
        final HistoryQuery.Position before;
        final int size;
        final CancellationSignal cancellation = new CancellationSignal();
        final List<HistoryStore.Change> changes = new ArrayList<>();
        ScheduledFuture<?> future;
        long latestContentRevision;

        Pending(
                String owner,
                HistoryQuery query,
                boolean append,
                HistoryQuery.Position before,
                int size) {
            this.owner = owner;
            this.query = query;
            this.append = append;
            this.before = before;
            this.size = size;
        }
    }

    HistoryFeed(Loader loader, Consumer<String> errors, Runnable changed) {
        this.loader = loader;
        this.errors = errors;
        this.changed = changed;
    }

    synchronized void open(String owner, HistoryStore.Page page) {
        project = owner;
        reset(HistoryQuery.all());
        for (Exchange row : page.items()) put(row);
        total = page.total();
        countRevision = page.revision();
        more = page.hasMore();
        exhaustedThrough = page.next();
        notifyChanged();
    }

    synchronized Snapshot snapshot() {
        if (dirty) {
            cached = List.copyOf(ordered);
            dirty = false;
        }
        return new Snapshot(cached, total, pending != null, more, version, query);
    }

    synchronized long total() {
        return total;
    }

    synchronized boolean loading() {
        return pending != null;
    }

    synchronized HistoryQuery query() {
        return query;
    }

    synchronized void search(String text) {
        String normalized = text == null ? "" : text.trim();
        if (!query.text.equals(normalized)) setQuery(query.withText(normalized));
    }

    synchronized void setQuery(HistoryQuery next) {
        if (query.equals(next)) return;
        boolean typing = !query.text.equals(next.text);
        reset(next);
        if (!project.isEmpty()) request(false, typing ? 120 : 0);
        else notifyChanged();
    }

    private void reset(HistoryQuery next) {
        cancel();
        query = next;
        ordered = new TreeSet<>(query::compare);
        byId.clear();
        cached = List.of();
        dirty = false;
        retryAfter = 0;
        target = PAGE_SIZE;
        total = countRevision = 0;
        more = false;
        exhaustedThrough = null;
    }

    synchronized void reload() {
        reset(query);
        if (!project.isEmpty()) request(false, 0);
        else notifyChanged();
    }

    synchronized void loadMore() {
        if (pending != null || !more || project.isEmpty() || System.nanoTime() < retryAfter) return;
        if (ordered.size() >= target) target += PAGE_SIZE;
        request(true, 0);
    }

    private void request(boolean append, long delay) {
        HistoryQuery.Position before =
                append
                        ? (ordered.isEmpty() ? exhaustedThrough : query.position(ordered.last()))
                        : null;
        int size = append ? Math.min(PAGE_SIZE, Math.max(1, target - ordered.size())) : target;
        Pending work = new Pending(project, query, append, before, size);
        pending = work;
        work.future = reader.schedule(() -> read(work), delay, TimeUnit.MILLISECONDS);
        notifyChanged();
    }

    private void read(Pending work) {
        try {
            work.cancellation.throwIfCanceled();
            HistoryStore.Page page =
                    loader.read(work.owner, work.query, work.before, work.size, work.cancellation);
            complete(work, page);
        } catch (Exception e) {
            synchronized (this) {
                if (pending != work) return;
                pending = null;
                retryAfter = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
                notifyChanged();
            }
            if (e instanceof OperationCanceledException) return;
            errors.accept(
                    "Loading history: "
                            + (e.getMessage() == null
                                    ? e.getClass().getSimpleName()
                                    : e.getMessage()));
        }
    }

    private synchronized void complete(Pending work, HistoryStore.Page page) {
        if (pending != work || work.cancellation.isCanceled()) return;
        retryAfter = 0;
        if (!work.append) {
            ordered.clear();
            byId.clear();
            dirty = true;
        }
        if (work.append && !work.changes.isEmpty()) {
            Map<String, Exchange> latest = new HashMap<>();
            for (var change : work.changes) latest.put(change.after().id(), change.after());
            for (Exchange row : page.items()) {
                Exchange newer = latest.get(row.id());
                if (newer == null) put(row);
                else if (query.matches(newer)) put(newer);
            }
        } else {
            for (Exchange row : page.items()) put(row);
        }
        total = page.total();
        countRevision = page.revision();
        more = page.hasMore();
        exhaustedThrough = page.next();
        boolean refresh = false;
        for (var change : work.changes) {
            if (change.revision() > page.revision()) {
                total += delta(change);
                countRevision = Math.max(countRevision, change.revision());
                upsert(change.after());
                if (changesOrder(change)) refresh = true;
            }
        }
        trim();
        total = Math.max(0, total);
        pending = null;
        notifyChanged();
        if (query.contentSearch()) {
            if (work.latestContentRevision > page.revision()
                    || work.append && work.latestContentRevision > 0) request(false, 80);
        } else if (refresh && more) request(false, 80);
        else if (more && ordered.size() < target && !Objects.equals(work.before, page.next()))
            request(true, 0);
    }

    synchronized void saved(HistoryStore.Change change) {
        if (!project.equals(change.project())
                || change.after() == null
                || query.sitemapOnly && !change.sitemapVisible()) return;
        if (query.contentSearch()) {
            // Metadata summaries cannot answer body/header predicates. Coalesce fresh SQL windows
            // instead.
            if (pending == null) request(false, 80);
            if (pending != null)
                pending.latestContentRevision =
                        Math.max(pending.latestContentRevision, change.revision());
            return;
        }
        if (pending != null) pending.changes.add(change);
        int matchDelta = delta(change);
        if (change.revision() > countRevision) {
            total = Math.max(0, total + matchDelta);
            countRevision = change.revision();
        }
        boolean affected = byId.containsKey(change.after().id()) || query.matches(change.after());
        if (affected) {
            upsert(change.after());
            trim();
        }
        more = total > ordered.size();
        if (affected || matchDelta != 0) notifyChanged();
        if (pending == null && more) {
            if (changesOrder(change)) request(false, 80);
            else if (ordered.size() < target) request(true, 80);
        }
    }

    private int delta(HistoryStore.Change change) {
        return (query.matches(change.after()) ? 1 : 0)
                - (change.before() != null && query.matches(change.before()) ? 1 : 0);
    }

    private boolean changesOrder(HistoryStore.Change change) {
        return change.before() != null && query.compare(change.before(), change.after()) != 0;
    }

    private void upsert(Exchange row) {
        Exchange previous = byId.remove(row.id());
        if (previous != null) {
            ordered.remove(previous);
            dirty = true;
        }
        if (query.matches(row)
                && (previous != null && query.compare(previous, row) == 0
                        || !more
                        || ordered.isEmpty()
                        || query.compare(row, ordered.last()) <= 0)) put(row);
    }

    private void put(Exchange row) {
        Exchange previous = byId.put(row.id(), row);
        if (previous != null) ordered.remove(previous);
        ordered.add(row);
        dirty = true;
    }

    private void trim() {
        while (ordered.size() > target) {
            Exchange last = ordered.pollLast();
            byId.remove(last.id());
            more = true;
            dirty = true;
        }
    }

    private void cancel() {
        if (pending != null) {
            pending.cancellation.cancel();
            if (pending.future != null) pending.future.cancel(false);
            pending = null;
        }
    }

    private void notifyChanged() {
        version++;
        changed.run();
    }

    @Override
    public synchronized void close() {
        cancel();
        reader.shutdownNow();
    }
}

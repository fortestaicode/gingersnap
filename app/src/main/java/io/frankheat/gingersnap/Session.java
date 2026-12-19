package io.frankheat.gingersnap;

import android.content.Context;
import android.net.Uri;
import android.os.*;
import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import static io.frankheat.gingersnap.ProxyEngine.*;

/** One capture engine at a time; every engine listener is permanently bound to its project. */
public final class Session implements ProxyEngine.Listener {
    private static Session instance;

    public static synchronized Session get(Context context) {
        if (instance == null) instance = new Session(context.getApplicationContext());
        return instance;
    }

    final BrowserConsoleStore console = new BrowserConsoleStore();
    final BrowserPreviewStore previews;
    public final ExecutorService io = Executors.newFixedThreadPool(2);
    private final ExecutorService persistence = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<Runnable> observers = new CopyOnWriteArraySet<>();
    private final HistoryFeed historyFeed;
    private final Set<java.util.function.Consumer<HistoryStore.Change>> historyObservers =
            new CopyOnWriteArraySet<>();
    private volatile long historyEpoch;

    SitemapStore sitemapStore() {
        return new SitemapStore(store);
    }

    long historyEpoch() {
        return historyEpoch;
    }

    CompletableFuture<Integer> removeSitemap(String owner, SitemapNode node) {
        return submit(
                () -> {
                    int removed = sitemapStore().remove(owner, node);
                    historyEpoch++;
                    reloadProjects();
                    changed();
                    return removed;
                });
    }

    void observeHistory(java.util.function.Consumer<HistoryStore.Change> observer) {
        historyObservers.add(observer);
    }

    void removeHistoryObserver(java.util.function.Consumer<HistoryStore.Change> observer) {
        historyObservers.remove(observer);
    }

    private void historySaved(HistoryStore.Change change) {
        historyFeed.saved(change);
        if (change.after() != null) historyObservers.forEach(observer -> observer.accept(change));
    }

    public volatile ProxyEngine engine;
    public volatile CertificateAuthority ca;
    public volatile String error = "";
    public volatile boolean changingProject, loadingHistory;
    public volatile long historyCount;
    public final CompletableFuture<ProxyEngine> ready = new CompletableFuture<>();
    private final HistoryStore store;
    private final IntruderStore intruderStore;
    final IntruderManager intruder;
    private final AppSettings settings;
    // Mode changes must remain responsive while tool requests occupy the network workers.
    private final Object proxyModeLock = new Object();
    private final String proxyNotificationSession = UUID.randomUUID().toString();
    private boolean stoppedFromNotification;
    private volatile long proxyModeVersion;
    private final ExecutorService proxyControl =
            Executors.newSingleThreadExecutor(
                    r -> {
                        Thread thread = new Thread(r, "gingersnap-proxy-control");
                        thread.setDaemon(true);
                        return thread;
                    });
    private volatile boolean changingProxy;
    private volatile List<HistoryStore.Project> projects = List.of();
    private volatile String projectId = "";
    private volatile long projectVersion;
    private volatile HistoryStore.ProjectScope projectScope =
            new HistoryStore.ProjectScope(ScopeRules.EMPTY, false);
    private volatile MatchReplace matchReplace = MatchReplace.EMPTY;

    MatchReplace matchReplace() {
        return matchReplace;
    }

    private final Object workspaceLock = new Object();
    private volatile Workspace workspace = Workspace.empty();
    private volatile RepeaterTabs repeaterTabs = new RepeaterTabs(workspace.repeater());

    RepeaterTabs repeaterTabs() {
        return repeaterTabs;
    }

    // Pending requests survive Activity recreation, but never cross project boundaries.
    final InterceptDraftState interceptDraftState = new InterceptDraftState();
    private final java.util.concurrent.atomic.AtomicBoolean notificationQueued =
            new java.util.concurrent.atomic.AtomicBoolean();
    private boolean projectReloadQueued;
    private final Map<String, Long> interruptedCaptures = new ConcurrentHashMap<>();
    private final Map<String, Workspace> unsavedWorkspaces = new ConcurrentHashMap<>();
    private final Runnable storagePoll =
            new Runnable() {
                public void run() {
                    StorageGuard guard = StorageGuard.current;
                    if (guard != null) guard.refresh(true);
                    main.postDelayed(this, 5000);
                }
            };

    void storageChanged() {
        if (StorageGuard.paused()) {
            intruder.stopForStorage();
            DownloadController.storageChanged();
        } else {
            intruder.storageRecovered();
            recoverStorageCaptures();
            for (var entry : unsavedWorkspaces.entrySet())
                saveWorkspace(entry.getKey(), entry.getValue());
            DownloadController.storageChanged();
        }
        changed();
    }

    private void recoverStorageCaptures() {
        for (var entry : interruptedCaptures.entrySet())
            persistence.execute(
                    () -> {
                        try {
                            StorageGuard.requireWritable();
                            store.storageInterrupted(entry.getKey(), entry.getValue());
                            interruptedCaptures.remove(entry.getKey(), entry.getValue());
                            historyEpoch++;
                            if (entry.getKey().equals(projectId)) historyFeed.reload();
                            changed();
                        } catch (Exception error) {
                            StorageGuard.report(error);
                        }
                    });
    }

    boolean storagePaused() {
        return StorageGuard.paused();
    }

    void checkStorage() {
        StorageGuard guard = StorageGuard.current;
        if (guard != null) guard.refresh(true);
        changed();
    }

    private record DownloadHandoff(String owner, java.net.URI uri, long since, long expires) {}

    private final List<DownloadHandoff> downloadHandoffs = new CopyOnWriteArrayList<>();

    private Session(Context context) {
        StorageGuard.current =
                new StorageGuard(
                        context.getFilesDir()::getUsableSpace,
                        () -> main.post(this::storageChanged));
        StorageGuard.current.refresh(true);
        main.postDelayed(storagePoll, 5000);
        previews = new BrowserPreviewStore(context);
        store = new HistoryStore(context);
        try {
            MessageBody.configure(store.bodyDirectory());
        } catch (IOException error) {
            throw new IllegalStateException("Cannot initialize capture storage", error);
        }
        intruderStore = new IntruderStore(store);
        intruder = new IntruderManager(context, this, intruderStore);
        settings = new AppSettings(context);
        settings.applyNetworkTimeouts();
        historyFeed = new HistoryFeed(store::page, this::error, this::historyChanged);
        persistence.execute(
                () -> {
                    try {
                        if (!StorageGuard.paused()) {
                            store.recoverInterrupted();
                            intruderStore.recover();
                            resumeHistoryCleanup();
                        }
                        reloadProjects();
                        ca =
                                new CertificateAuthority(
                                        new File(context.getNoBackupFilesDir(), "authority"));
                        ready.complete(null);
                        changed();
                    } catch (Exception e) {
                        error("Initialization: " + e.getMessage());
                        ready.completeExceptionally(e);
                    }
                });
    }

    /** In-memory activation identity, including close/reopen of the same project ID. */
    long projectVersion() {
        return projectVersion;
    }

    public String projectId() {
        return projectId;
    }

    private final java.util.concurrent.atomic.AtomicLong proxyServiceEpoch =
            new java.util.concurrent.atomic.AtomicLong();

    long claimProxyService() {
        return proxyServiceEpoch.incrementAndGet();
    }

    boolean ownsProxyService(long epoch) {
        return proxyServiceEpoch.get() == epoch;
    }

    void releaseProxyService(long epoch, long modeVersion, ProxyEngine owned) {
        synchronized (this) {
            if (ownsProxyService(epoch) && proxyModeVersion() == modeVersion && owned != null)
                owned.stop();
        }
    }

    Executor proxyControlExecutor() {
        return proxyControl;
    }

    public boolean proxyEnabled() {
        return settings.proxyEnabled();
    }

    boolean changingProxy() {
        return changingProxy;
    }

    long proxyModeVersion() {
        return proxyModeVersion;
    }

    public CompletableFuture<Void> changeProxyEnabled(boolean enabled) {
        long version;
        synchronized (proxyModeLock) {
            stoppedFromNotification = false;
            version = beginProxyModeChange(enabled);
        }
        return applyProxyModeChange(enabled, version);
    }

    Uri proxyStopIdentity(long version) {
        return Uri.fromParts(
                "gingersnap-proxy-stop", proxyNotificationSession + ":" + version, null);
    }

    boolean stopProxyFromNotification(long expectedVersion) {
        long version;
        synchronized (proxyModeLock) {
            if (changingProject
                    || engine == null
                    || !settings.proxyEnabled()
                    || (expectedVersion >= 0 && expectedVersion != proxyModeVersion)) return false;
            stoppedFromNotification = true;
            version = beginProxyModeChange(false);
        }
        applyProxyModeChange(false, version);
        return true;
    }

    void resumeProxyAfterNotificationStop() {
        synchronized (proxyModeLock) {
            if (!stoppedFromNotification || changingProject || engine == null) return;
            stoppedFromNotification = false;
            if (!settings.proxyAutoStart()) return;
            // Invalidate a stop still queued on the proxy executor. The foreground service
            // will start the listener after any stop that is already executing.
            ++proxyModeVersion;
            settings.setProxyEnabled(true);
            changingProxy = false;
        }
        changed();
    }

    void foregroundProxyStartFailed(long version, ProxyEngine failed, String message) {
        synchronized (proxyModeLock) {
            if (changingProject
                    || failed != engine
                    || version != proxyModeVersion
                    || !settings.proxyEnabled()) return;
            // A failed reconfiguration can leave the previous listener available.
            if (!failed.running()) settings.setProxyEnabled(false);
            error(message);
        }
    }

    private long beginProxyModeChange(boolean enabled) {
        long version = ++proxyModeVersion;
        settings.setProxyEnabled(enabled);
        changingProxy = true;
        return version;
    }

    private CompletableFuture<Void> applyProxyModeChange(boolean enabled, long version) {
        changed();
        return CompletableFuture.runAsync(
                        () -> {
                            synchronized (this) {
                                if (version != proxyModeVersion) return;
                                if (enabled) {
                                    try {
                                        startProxy();
                                    } catch (Exception error) {
                                        synchronized (proxyModeLock) {
                                            if (version == proxyModeVersion)
                                                settings.setProxyEnabled(false);
                                        }
                                        throw new CompletionException(error);
                                    }
                                } else if (engine != null) engine.stop();
                            }
                        },
                        proxyControl)
                .whenComplete(
                        (unused, error) -> {
                            synchronized (proxyModeLock) {
                                if (version == proxyModeVersion) changingProxy = false;
                            }
                            changed();
                        });
    }

    public int proxyPort() {
        return settings.proxyPort();
    }

    public CompletableFuture<Void> changeProxyPort(int port) {
        return submit(
                () -> {
                    if (port < 1 || port > 65535)
                        throw new IllegalArgumentException("Use a port between 1 and 65535");
                    synchronized (this) {
                        if (engine != null && engine.running())
                            engine.start(port, settings.proxyListenAddress());
                        settings.setProxyPort(port);
                    }
                    changed();
                    return null;
                });
    }

    public String proxyListenAddress() {
        return settings.proxyListenAddress();
    }

    public CompletableFuture<Void> changeProxyListenAddress(String raw) {
        return submit(
                () -> {
                    String address = ProxyListenAddress.validate(raw);
                    synchronized (this) {
                        ProxyListenAddress.requireAvailable(address);
                        if (engine != null && engine.running())
                            engine.start(settings.proxyPort(), address);
                        settings.setProxyListenAddress(address);
                    }
                    changed();
                    return null;
                });
    }

    synchronized void startProxy() throws IOException {
        if (engine == null || !proxyEnabled()) return;
        String address = settings.proxyListenAddress();
        try {
            engine.start(settings.proxyPort(), address);
        } catch (IOException unavailable) {
            if (address.equals(ProxyListenAddress.LOCAL)) throw unavailable;
            engine.start(settings.proxyPort());
            error(
                    "Network proxy unavailable: "
                            + unavailable.getMessage()
                            + ". The built-in browser remains available on 127.0.0.1.");
        }
    }

    public List<HistoryStore.Project> projects() {
        return projects;
    }

    public HistoryStore.Project project() {
        return projects.stream().filter(p -> p.id().equals(projectId)).findFirst().orElse(null);
    }

    public Workspace workspace() {
        return workspace;
    }

    synchronized CompletableFuture<ProjectInfo> projectInfo() {
        String owner = projectId;
        List<String> tabs = repeaterTabs.entries().stream().map(tab -> tab.id).toList();
        CompletableFuture<ProjectInfo> result = new CompletableFuture<>();
        CancellationSignal cancellation = new CancellationSignal();
        result.whenComplete(
                (info, error) -> {
                    if (result.isCancelled()) cancellation.cancel();
                });
        persistence.execute(
                () -> {
                    if (result.isCancelled()) return;
                    try {
                        result.complete(store.projectInfo(owner, tabs, cancellation));
                    } catch (Exception error) {
                        result.completeExceptionally(error);
                    }
                });
        return result;
    }

    public CompletableFuture<Void> renameProject(String id, String name) {
        return submit(
                () -> {
                    StorageGuard.requireWritable();
                    store.renameProject(id, name);
                    reloadProjects();
                    changed();
                    return null;
                });
    }

    private synchronized void deactivate() {
        intruder.stopProject(projectId);
        ProxyEngine previous = engine;
        engine = null;
        synchronized (proxyModeLock) {
            stoppedFromNotification = false;
        }
        bindWorkspace("", Workspace.empty());
        matchReplace = MatchReplace.EMPTY;
        projectScope = new HistoryStore.ProjectScope(ScopeRules.EMPTY, false);
        repeaterTabs = new RepeaterTabs(workspace.repeater());
        historyFeed.open("", new HistoryStore.Page(List.of(), false, 0, 0, null));
        error = "";
        interceptDraftState.reset(projectId);
        if (previous != null) previous.close();
    }

    public CompletableFuture<Void> closeProject() {
        changingProject = true;
        changed();
        return submit(
                () -> {
                    try {
                        deactivate();
                        reloadProjects();
                        return null;
                    } finally {
                        changingProject = false;
                        changed();
                    }
                });
    }

    private void reloadProjects() {
        projects = store.projects();
    }

    private synchronized void activate(String id) throws Exception {
        Workspace restored = unsavedWorkspaces.get(id);
        if (restored == null) restored = store.workspace(id);
        HistoryStore.ProjectScope restoredScope = store.projectScope(id);
        MatchReplace restoredRules =
                new MatchReplace(
                        store.matchReplace(id),
                        restoredScope
                                .rules()); // Validate/read before changing the current capture.
        HistoryStore.Page initial =
                store.page(id, HistoryQuery.all(), null, HistoryFeed.PAGE_SIZE, null);
        intruder.stopProject(projectId);
        if (engine != null) engine.close();
        // Opening a project starts a new proxy session.
        synchronized (proxyModeLock) {
            stoppedFromNotification = false;
            ++proxyModeVersion;
            settings.setProxyEnabled(settings.proxyAutoStart());
            changingProxy = false;
        }
        bindWorkspace(id, restored);
        matchReplace = restoredRules;
        projectScope = restoredScope;
        repeaterTabs = new RepeaterTabs(restored.repeater());
        interceptDraftState.reset(projectId);
        historyFeed.open(id, initial);
        error = "";
        final String owner = id;
        engine =
                new ProxyEngine(
                        ca,
                        new ProxyEngine.Listener() {
                            public void exchange(Exchange x) {
                                capture(owner, x);
                            }

                            public CompletableFuture<Void> persistenceBarrier() {
                                return submit(() -> null);
                            }

                            public void changed() {
                                if (owner.equals(projectId)) Session.this.changed();
                            }

                            public void error(String message) {
                                if (owner.equals(projectId)) Session.this.error(message);
                            }
                        });
        engine.setMatchReplace(matchReplace);
        engine.setInterceptionPolicy(scopedPolicy(settings.interceptPolicy()));
    }

    public synchronized CompletableFuture<HistoryStore.Project> createAndOpenProject(String name) {
        if (changingProject || !projectId.isEmpty()) {
            CompletableFuture<HistoryStore.Project> rejected = new CompletableFuture<>();
            rejected.completeExceptionally(
                    new IllegalStateException(
                            "Return to the project home before creating a project"));
            return rejected;
        }
        changingProject = true;
        changed();
        return submit(
                () -> {
                    try {
                        StorageGuard.requireWritable();
                        HistoryStore.Project project = store.createProject(name);
                        activate(project.id());
                        reloadProjects();
                        return project;
                    } finally {
                        changingProject = false;
                        changed();
                    }
                });
    }

    public CompletableFuture<HistoryStore.Project> createProject(String name) {
        return submit(
                () -> {
                    StorageGuard.requireWritable();
                    HistoryStore.Project p = store.createProject(name);
                    reloadProjects();
                    changed();
                    return p;
                });
    }

    public CompletableFuture<Void> openProject(String id) {
        changingProject = true;
        changed();
        return submit(
                () -> {
                    try {
                        if (!store.exists(id))
                            throw new IllegalArgumentException("Project no longer exists");
                        if (!id.equals(projectId)) activate(id);
                        if (!StorageGuard.paused()) store.touchProject(id);
                        reloadProjects();
                        return null;
                    } finally {
                        changingProject = false;
                        changed();
                    }
                });
    }

    public CompletableFuture<Void> deleteProject(String id) {
        changingProject = true;
        changed();
        return submit(
                () -> {
                    try {
                        if (id.equals(projectId)) {
                            deactivate();
                        }
                        intruderStore.deleteProject(id);
                        store.deleteProject(id);
                        unsavedNotes.keySet().removeIf(key -> key.startsWith(id + ":"));
                        unsavedWorkspaces.remove(id);
                        console.clearProject(id);
                        previews.clearProject(id);
                        reloadProjects();
                        return null;
                    } finally {
                        changingProject = false;
                        changed();
                    }
                });
    }

    private interface Job<T> {
        T run() throws Exception;
    }

    private <T> CompletableFuture<T> submit(Job<T> job) {
        CompletableFuture<T> result = new CompletableFuture<>();
        persistence.execute(
                () -> {
                    try {
                        result.complete(job.run());
                    } catch (Exception e) {
                        StorageGuard.report(e);
                        result.completeExceptionally(e);
                    }
                });
        return result;
    }

    <T> CompletableFuture<T> intruderJob(java.util.concurrent.Callable<T> job) {
        return submit(job::call);
    }

    CompletableFuture<Void> intruderResult(
            IntruderStore.Run run,
            long ordinal,
            Exchange exchange,
            List<String> payloads,
            List<String> extracts) {
        return submit(
                () -> {
                    StorageGuard.requireWritable();
                    if (intruderStore.run(run.project(), run.id()) == null) return null;
                    HistoryStore.Change change;
                    var db = store.getWritableDatabase();
                    db.beginTransaction();
                    try {
                        change = store.saveChange(run.project(), exchange);
                        if (change.after() != null)
                            intruderStore.result(run.id(), ordinal, exchange, payloads, extracts);
                        db.setTransactionSuccessful();
                    } finally {
                        db.endTransaction();
                    }
                    historySaved(change);
                    scheduleProjectReload();
                    changed();
                    return null;
                });
    }

    CompletableFuture<Exchange> browserResource(String owner, String url) {
        return submit(() -> store.browserResource(owner, url));
    }

    CompletableFuture<Exchange> recentDownload(String owner, String url, long after) {
        return submit(() -> store.recentDownload(owner, url, after));
    }

    void downloadCapture(String owner, Exchange exchange) {
        capture(owner, exchange);
    }

    private final java.util.concurrent.ConcurrentMap<String, NotesStore.Note> unsavedNotes =
            new java.util.concurrent.ConcurrentHashMap<>();

    private String noteKey(String owner, String id) {
        return owner + ":" + id;
    }

    boolean noteUnsaved(String owner, String id) {
        return unsavedNotes.containsKey(noteKey(owner, id));
    }

    CompletableFuture<NotesStore.Note> openNote(String owner, String id) {
        return submit(
                () -> {
                    var saved = new NotesStore(store).open(owner, id);
                    return unsavedNotes.getOrDefault(noteKey(owner, saved.id()), saved);
                });
    }

    CompletableFuture<NotesStore.Note> addNote(String owner) {
        return submit(
                () -> {
                    StorageGuard.requireWritable();
                    return new NotesStore(store).add(owner);
                });
    }

    CompletableFuture<List<NotesStore.Entry>> notes(String owner) {
        return submit(() -> new NotesStore(store).list(owner));
    }

    CompletableFuture<Void> moveNote(String owner, String id, int position) {
        return submit(
                () -> {
                    StorageGuard.requireWritable();
                    new NotesStore(store).move(owner, id, position);
                    return null;
                });
    }

    CompletableFuture<Void> saveNote(String owner, NotesStore.Note note) {
        String key = noteKey(owner, note.id());
        unsavedNotes.put(key, note);
        return submit(
                () -> {
                    try {
                        StorageGuard.requireWritable();
                        new NotesStore(store).save(owner, note);
                        unsavedNotes.remove(key, note);
                        return null;
                    } catch (Exception failure) {
                        if (!store.exists(owner)
                                || new NotesStore(store).get(owner, note.id()) == null)
                            unsavedNotes.remove(key, note);
                        throw failure;
                    }
                });
    }

    CompletableFuture<NotesStore.Note> deleteNote(String owner, String id) {
        return submit(
                () -> {
                    StorageGuard.requireWritable();
                    var next = new NotesStore(store).delete(owner, id);
                    unsavedNotes.remove(noteKey(owner, id));
                    return next;
                });
    }

    public CompletableFuture<Void> flush() {
        return submit(
                () -> {
                    reloadProjects();
                    return null;
                });
    }

    record ActiveWorkspace(String owner, long version, Workspace workspace) {}

    ActiveWorkspace activeWorkspace() {
        synchronized (workspaceLock) {
            return new ActiveWorkspace(projectId, projectVersion, workspace);
        }
    }

    private void bindWorkspace(String owner, Workspace draft) {
        synchronized (workspaceLock) {
            workspace = draft;
            projectId = owner;
            projectVersion++;
        }
    }

    void saveWorkspaceIfCurrent(String owner, long version, Workspace draft) {
        synchronized (workspaceLock) {
            if (!changingProject && version == projectVersion && owner.equals(projectId))
                saveWorkspaceLocked(owner, draft);
        }
    }

    public void saveWorkspace(String owner, Workspace draft) {
        synchronized (workspaceLock) {
            saveWorkspaceLocked(owner, draft);
        }
    }

    private void saveWorkspaceLocked(String owner, Workspace draft) {
        if (owner.isEmpty()) return;
        if (owner.equals(projectId)) workspace = draft;
        unsavedWorkspaces.put(owner, draft);
        if (StorageGuard.paused()) return;
        persistence.execute(
                () -> {
                    try {
                        StorageGuard.requireWritable();
                        store.saveWorkspace(owner, draft);
                        unsavedWorkspaces.remove(owner, draft);
                    } catch (Exception e) {
                        if (!StorageGuard.report(e)) error("Saving project: " + e.getMessage());
                    }
                });
    }

    private record RepeaterSend(String project, String tab) {}

    private final ConcurrentMap<RepeaterSend, String> repeaterSends = new ConcurrentHashMap<>();

    record RepeaterDispatch(ProxyEngine engine, String token) {}

    synchronized RepeaterDispatch prepareRepeaterSend(
            String owner, RepeaterTabs model, String tab) {
        if (changingProject
                || !owner.equals(projectId)
                || model != repeaterTabs
                || model.find(tab) == null
                || engine == null) return null;
        return new RepeaterDispatch(engine, beginRepeaterSend(owner, tab));
    }

    String beginRepeaterSend(String owner, String tab) {
        String token = UUID.randomUUID().toString();
        repeaterSends.put(new RepeaterSend(owner, tab), token);
        return token;
    }

    boolean completeRepeaterSend(
            String owner,
            RepeaterTabs source,
            RepeaterTabs.Entry entry,
            Exchange result,
            String preview,
            String token) {
        // A reopened project restores the same tab IDs into a new model. An older send must
        // never replace a newer response, clear its busy state, or overwrite its saved body.
        if (!repeaterSends.remove(new RepeaterSend(owner, entry.id), token)
                || source.find(entry.id) == null) return false;
        entry.busy = false;
        entry.error = result.error();
        entry.responseId = result.response() == null ? "" : result.id();
        entry.response = preview;
        entry.revision++;
        var version = entry.completedSend(result.request());
        saveRepeaterResult(owner, source, entry, result.response(), version);
        return true;
    }

    void saveRepeaterResult(
            String owner,
            RepeaterTabs source,
            RepeaterTabs.Entry result,
            HttpCodec.Response response) {
        saveRepeaterResult(owner, source, result, response, null);
    }

    private void saveRepeaterResult(
            String owner,
            RepeaterTabs source,
            RepeaterTabs.Entry result,
            HttpCodec.Response response,
            RepeaterTabs.Version version) {
        // Entry fields can change again before the persistence executor runs (another send).
        final String tabId = result.id,
                responseId = result.responseId,
                preview = result.response,
                responseError = result.error;
        final RepeaterTabs.Draft snapshot = result.snapshot();
        if (owner.equals(projectId)) {
            if (source != repeaterTabs) {
                var target = repeaterTabs.find(tabId);
                if (target == null) return;
                target.copyHistory(new RepeaterTabs.Entry(snapshot));
                target.response = preview;
                target.responseId = responseId;
                target.error = responseError;
                target.busy = false;
                target.revision++;
            }
            persistence.execute(
                    () -> {
                        try {
                            StorageGuard.requireWritable();
                            if (store.exists(owner)) {
                                if (version != null)
                                    store.saveRepeaterResponse(
                                            owner, version.key(), response, responseId);
                                store.saveRepeaterResponse(owner, tabId, response, responseId);
                            }
                        } catch (Exception e) {
                            if (!StorageGuard.report(e))
                                error("Saving Repeater response: " + e.getMessage());
                        }
                    });
            saveWorkspace(owner, workspace.withRepeater(repeaterTabs.snapshot()));
            changed();
        } else
            persistence.execute(
                    () -> {
                        try {
                            StorageGuard.requireWritable();
                            if (!store.exists(owner)) return;
                            Workspace saved = store.workspace(owner);
                            var tabs = new RepeaterTabs(saved.repeater());
                            var target = tabs.find(tabId);
                            if (target == null) return;
                            target.copyHistory(new RepeaterTabs.Entry(snapshot));
                            target.response = preview;
                            target.responseId = responseId;
                            target.error = responseError;
                            if (version != null)
                                store.saveRepeaterResponse(
                                        owner, version.key(), response, responseId);
                            store.saveRepeaterResponse(owner, tabId, response, responseId);
                            store.saveWorkspace(owner, saved.withRepeater(tabs.snapshot()));
                        } catch (Exception e) {
                            if (!StorageGuard.report(e))
                                error("Saving Repeater: " + e.getMessage());
                        }
                    });
    }

    CompletableFuture<HttpCodec.Response> repeaterResponse(String owner, String tab, String id) {
        return submit(
                () -> {
                    HttpCodec.Response saved = store.repeaterResponse(owner, tab, id);
                    if (saved != null) return saved;
                    Exchange capture = store.find(owner, id);
                    return capture == null ? null : capture.response();
                });
    }

    CompletableFuture<HttpCodec.Request> repeaterRedirect(
            String owner, String tab, String id, HttpCodec.Request actual) {
        return submit(
                () -> {
                    HttpCodec.Response response = store.repeaterResponse(owner, tab, id);
                    Exchange capture = null;
                    if (actual == null || response == null) capture = store.find(owner, id);
                    return RepeaterRedirect.follow(
                            actual != null ? actual : capture == null ? null : capture.request(),
                            response != null
                                    ? response
                                    : capture == null ? null : capture.response());
                });
    }

    public CompletableFuture<Exchange> exchange(String owner, String id) {
        return submit(() -> store.get(owner, id));
    }

    public void observe(Runnable observer) {
        observers.add(observer);
    }

    public void remove(Runnable observer) {
        observers.remove(observer);
    }

    public List<Exchange> history() {
        return historyFeed.snapshot().items();
    }

    HistoryFeed.Snapshot historySnapshot() {
        return historyFeed.snapshot();
    }

    private void historyChanged() {
        historyCount = historyFeed.total();
        loadingHistory = historyFeed.loading();
        changed();
    }

    public void searchHistory(String text) {
        historyFeed.search(text);
    }

    void queryHistory(HistoryQuery query) {
        historyFeed.setQuery(new HistoryQuery.Builder(query).scope(projectScope.rules()).build());
    }

    ScopeRules scopeRules() {
        return projectScope.rules();
    }

    CompletableFuture<CapturePolicy> capturePolicy(String owner) {
        return submit(() -> store.capturePolicy(owner));
    }

    CompletableFuture<Void> saveCapturePolicy(String owner, CapturePolicy policy) {
        return submit(
                () -> {
                    synchronized (this) {
                        if (!owner.equals(projectId) || owner.isEmpty())
                            throw new IllegalStateException("The active project has changed");
                        store.saveCapturePolicy(owner, policy);
                    }
                    return null;
                });
    }

    CompletableFuture<Void> saveMatchReplace(String owner, List<MatchReplace.Rule> rules) {
        List<MatchReplace.Rule> snapshot = List.copyOf(rules);
        return submit(
                () -> {
                    synchronized (this) {
                        if (owner.isEmpty() || !owner.equals(projectId))
                            throw new IllegalStateException("The active project has changed");
                        MatchReplace next = new MatchReplace(snapshot, scopeRules());
                        store.saveMatchReplace(owner, next.rules);
                        matchReplace = next;
                        if (engine != null) engine.setMatchReplace(next);
                        changed();
                    }
                    return null;
                });
    }

    boolean interceptScoped() {
        return projectScope.intercept();
    }

    private InterceptPolicy scopedPolicy(InterceptPolicy policy) {
        return new InterceptPolicy(
                policy.requests(),
                policy.responses(),
                policy.hostContains(),
                projectScope.intercept(),
                projectScope.rules(),
                projectScope.requestFilters(),
                projectScope.responseFilters());
    }

    CompletableFuture<Void> saveScope(String owner, ScopeRules rules, Boolean intercept) {
        return changeScope(owner, rules, intercept, null);
    }

    CompletableFuture<Void> saveInterceptionPolicy(
            String owner, boolean requests, boolean responses, boolean scoped) {
        return changeScope(
                owner,
                null,
                scoped,
                new InterceptPolicy(
                        requests,
                        responses,
                        "",
                        scoped,
                        projectScope.rules(),
                        projectScope.requestFilters(),
                        projectScope.responseFilters()));
    }

    CompletableFuture<Void> saveInterceptionPolicy(String owner, InterceptPolicy policy) {
        return changeScope(owner, null, policy.inScope(), policy);
    }

    private CompletableFuture<Void> changeScope(
            String owner, ScopeRules rules, Boolean intercept, InterceptPolicy stages) {
        return submit(
                () -> {
                    synchronized (this) {
                        if (!owner.equals(projectId) || owner.isEmpty())
                            throw new IllegalStateException("The active project has changed");
                        var next =
                                new HistoryStore.ProjectScope(
                                        rules == null ? projectScope.rules() : rules,
                                        intercept == null ? projectScope.intercept() : intercept,
                                        stages == null
                                                ? projectScope.requestFilters()
                                                : stages.requestFilters(),
                                        stages == null
                                                ? projectScope.responseFilters()
                                                : stages.responseFilters());
                        store.saveProjectScope(owner, next);
                        projectScope = next;
                        matchReplace = new MatchReplace(matchReplace.rules, next.rules());
                        if (engine != null) engine.setMatchReplace(matchReplace);
                        if (stages != null) settings.setInterceptPolicy(stages);
                        if (engine != null)
                            engine.setInterceptionPolicy(
                                    scopedPolicy(
                                            stages == null ? engine.interceptionPolicy() : stages));
                        historyFeed.setQuery(
                                new HistoryQuery.Builder(historyFeed.query())
                                        .scope(next.rules())
                                        .build());
                        changed();
                    }
                    return null;
                });
    }

    public void loadMoreHistory() {
        historyFeed.loadMore();
    }

    @Override
    public void exchange(Exchange item) {
        capture(projectId, item);
    }

    void registerDownload(String owner, String url, long since) {
        long now = System.currentTimeMillis();
        downloadHandoffs.removeIf(h -> h.expires() < now);
        downloadHandoffs.add(
                new DownloadHandoff(owner, java.net.URI.create(url), since, now + 120_000));
    }

    void downloadHandoff(String owner, Exchange exchange) {
        if (exchange.response() != null && exchange.state().equals("Client disconnected"))
            capture(owner, exchange);
    }

    private void capture(String owner, Exchange captured) {
        Exchange item = captured;
        if (captured.source().equals("Browser")
                && captured.response() != null
                && captured.state().equals("Client disconnected")) {
            long now = System.currentTimeMillis();
            if (downloadHandoffs.stream()
                    .anyMatch(
                            h ->
                                    h.owner().equals(owner)
                                            && h.expires() >= now
                                            && captured.time() >= h.since()
                                            && DownloadController.sameResource(
                                                    h.uri(), captured.request().uri())))
                item =
                        new Exchange(
                                captured.id(),
                                captured.time(),
                                captured.source(),
                                captured.request(),
                                captured.response(),
                                "Download handoff",
                                captured.durationMs(),
                                "",
                                captured.storedBytes(),
                                captured.storedResponseBytes(),
                                captured.sequenceNumber(),
                                captured.originalRequest(),
                                captured.originalResponse(),
                                captured.quietRequest(),
                                captured.quietResponse());
        }
        if (StorageGuard.paused()
                || item.response() != null && item.response().content().storageOmitted()) {
            interruptedCaptures.merge(owner, item.time(), Math::max);
            if (!StorageGuard.paused()) recoverStorageCaptures();
            return;
        }
        final Exchange savedItem = item;
        // Persist initial, pending and terminal states. Process death no longer loses pending
        // requests.
        persistence.execute(
                () -> {
                    try {
                        if (StorageGuard.paused()) {
                            interruptedCaptures.merge(owner, savedItem.time(), Math::max);
                            return;
                        }
                        HistoryStore.Change saved = store.saveChange(owner, savedItem);
                        historySaved(saved);
                        scheduleProjectReload();
                    } catch (Exception e) {
                        if (!StorageGuard.report(e)) error("Saving history: " + e.getMessage());
                    }
                    changed();
                });
        changed();
    }

    // Batch aggregate queries behind captures already waiting in the persistence queue.
    private void scheduleProjectReload() {
        if (projectReloadQueued) return;
        projectReloadQueued = true;
        persistence.execute(
                () -> {
                    try {
                        reloadProjects();
                    } catch (Exception e) {
                        error("Loading projects: " + e.getMessage());
                    } finally {
                        projectReloadQueued = false;
                        changed();
                    }
                });
    }

    @Override
    public void changed() {
        if (notificationQueued.compareAndSet(false, true)) main.postDelayed(dispatch, 80);
    }

    private final Runnable dispatch =
            () -> {
                notificationQueued.set(false);
                observers.forEach(Runnable::run);
            };

    @Override
    public void error(String message) {
        error = message == null ? "Unknown error" : message;
        changed();
    }

    enum ClearPhase {
        WAITING,
        RECORDS,
        STORAGE
    }

    record HistoryClearProgress(ClearPhase phase, long requests, long itemsDone, long itemsTotal) {}

    record HistoryClearResult(long requests) {}

    private static final class HistoryClear {
        HistoryStore.Cleanup cleanup;
        volatile HistoryClearProgress progress =
                new HistoryClearProgress(ClearPhase.WAITING, 0, 0, 0);
        final CompletableFuture<HistoryClearResult> result = new CompletableFuture<>();
    }

    private final ConcurrentMap<String, HistoryClear> historyClears = new ConcurrentHashMap<>();

    HistoryClearProgress historyClearProgress() {
        HistoryClear task = historyClears.get(projectId);
        return task == null ? null : task.progress;
    }

    CompletableFuture<HistoryClearResult> historyClearFuture() {
        HistoryClear task = historyClears.get(projectId);
        return task == null ? null : task.result;
    }

    public CompletableFuture<HistoryClearResult> clearHistory() {
        return clearHistory(projectId, null);
    }

    CompletableFuture<HistoryClearResult> deleteHistory(String owner, Set<String> ids) {
        return clearHistory(owner, Set.copyOf(ids));
    }

    private CompletableFuture<HistoryClearResult> clearHistory(String owner, Set<String> ids) {
        if (owner.isEmpty() || ids != null && ids.isEmpty())
            return CompletableFuture.completedFuture(new HistoryClearResult(0));
        HistoryClear task = new HistoryClear(), previous = historyClears.putIfAbsent(owner, task);
        if (previous != null) return previous.result;
        changed();
        persistence.execute(
                () -> {
                    try {
                        task.progress = new HistoryClearProgress(ClearPhase.RECORDS, 0, 0, 0);
                        changed();
                        var removed = store.clearRecords(owner, ids);
                        historyEpoch++;
                        reloadProjects();
                        if (owner.equals(projectId)) historyFeed.reload();
                        task.progress =
                                new HistoryClearProgress(
                                        ClearPhase.STORAGE, removed.requests(), 0, removed.work());
                        changed();
                        cleanupHistory(owner, task);
                    } catch (Exception error) {
                        historyClearFailed(owner, task, error);
                    }
                });
        return task.result;
    }

    private void cleanupHistory(String owner, HistoryClear task) {
        persistence.execute(
                () -> {
                    try {
                        if (task.cleanup == null) task.cleanup = store.prepareCleanup(owner);
                        var batch =
                                store.cleanupClearedHistory(
                                        task.cleanup, HistoryStore.CLEANUP_BATCH_SIZE);
                        var before = task.progress;
                        long done = before.itemsDone() + batch.processed();
                        task.progress =
                                new HistoryClearProgress(
                                        ClearPhase.STORAGE,
                                        before.requests(),
                                        done,
                                        before.itemsTotal());
                        changed();
                        if (batch.hasMore()) cleanupHistory(owner, task);
                        else {
                            historyClears.remove(owner, task);
                            task.result.complete(new HistoryClearResult(before.requests()));
                            changed();
                        }
                    } catch (Exception error) {
                        historyClearFailed(owner, task, error);
                    }
                });
    }

    private void historyClearFailed(String owner, HistoryClear task, Exception failure) {
        historyClears.remove(owner, task);
        String message =
                (task.progress.phase() == ClearPhase.STORAGE
                                ? "History cleared; storage cleanup failed: "
                                : "Clearing history failed: ")
                        + (failure.getMessage() == null
                                ? failure.getClass().getSimpleName()
                                : failure.getMessage());
        error(message);
        task.result.completeExceptionally(new IOException(message, failure));
        changed();
    }

    private void resumeHistoryCleanup() {
        for (var entry : store.pendingHistoryCleanup().entrySet()) {
            HistoryClear task = new HistoryClear();
            task.progress = new HistoryClearProgress(ClearPhase.STORAGE, 0, 0, entry.getValue());
            if (historyClears.putIfAbsent(entry.getKey(), task) == null)
                cleanupHistory(entry.getKey(), task);
        }
    }
}

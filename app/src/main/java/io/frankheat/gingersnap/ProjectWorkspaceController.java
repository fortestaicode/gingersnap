package io.frankheat.gingersnap;

import android.os.Handler;
import android.os.Looper;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Coordinates UI draft capture and restoration for one exact project activation. */
final class ProjectWorkspaceController {
    private final Session session;
    private final Runnable capture;
    private final Supplier<Workspace> snapshot;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable save = this::persist;
    private String owner = "";
    private long version = -1;
    private boolean binding, disposed;

    ProjectWorkspaceController(Session session, Runnable capture, Supplier<Workspace> snapshot) {
        this.session = session;
        this.capture = capture;
        this.snapshot = snapshot;
    }

    String owner() {
        return owner;
    }

    long version() {
        return version;
    }

    boolean current() {
        return !disposed
                && version == session.projectVersion()
                && owner.equals(session.projectId());
    }

    void bind(Consumer<Workspace> apply) {
        cancelSave();
        var active = session.activeWorkspace();
        owner = active.owner();
        version = active.version();
        binding = true;
        try {
            apply.accept(active.workspace());
        } finally {
            binding = false;
        }
    }

    void schedule() {
        if (!canSave()) return;
        capture.run();
        cancelSave();
        handler.postDelayed(save, 600);
    }

    void persist() {
        cancelSave();
        if (canSave()) session.saveWorkspaceIfCurrent(owner, version, snapshot.get());
    }

    private boolean canSave() {
        return !binding && !owner.isEmpty() && current() && !session.changingProject;
    }

    void cancelSave() {
        handler.removeCallbacks(save);
    }

    void dispose() {
        disposed = true;
        cancelSave();
    }
}

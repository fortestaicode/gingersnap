package io.frankheat.gingersnap;

/** A snapshot of one project. Storage is allocated space in its body/workspace files only. */
record ProjectInfo(
        HistoryStore.Project project,
        long hosts,
        int repeaterTabs,
        long lastRequest,
        long bodyStorage,
        long workspaceStorage,
        long measuredAt) {
    long storage() {
        return bodyStorage + workspaceStorage;
    }
}

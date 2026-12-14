package io.frankheat.gingersnap;

import java.util.*;

/** Project-bound selection; callers never receive its mutable collection. */
final class HistorySelectionState {
    private String owner = "";
    private final LinkedHashSet<String> ids = new LinkedHashSet<>();

    String owner() {
        return owner;
    }

    int size() {
        return ids.size();
    }

    boolean isEmpty() {
        return ids.isEmpty();
    }

    boolean contains(String id) {
        return ids.contains(id);
    }

    Set<String> ids() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(ids));
    }

    void toggle(String project, String id) {
        if (!owner.equals(project)) clear();
        owner = project;
        if (!ids.add(id)) ids.remove(id);
    }

    void clear() {
        ids.clear();
        owner = "";
    }

    boolean sync(String project) {
        if (owner.isEmpty() || owner.equals(project)) return false;
        clear();
        return true;
    }

    void restore(String project, String savedOwner, Collection<String> saved) {
        clear();
        if (project.isEmpty() || !project.equals(savedOwner)) return;
        owner = project;
        if (saved != null) for (String id : saved) if (id != null && !id.isEmpty()) ids.add(id);
    }
}

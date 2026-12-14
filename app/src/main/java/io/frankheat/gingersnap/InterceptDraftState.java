package io.frankheat.gingersnap;

import java.util.*;
import static io.frankheat.gingersnap.HttpCodec.*;

/** Session-owned typed drafts; a recreated screen cannot write into another project's state. */
final class InterceptDraftState {
    record Draft(
            Request request,
            Response response,
            String destination,
            String text,
            HttpMessageDocument.Mode mode) {
        Draft {
            Objects.requireNonNull(request);
            Objects.requireNonNull(destination);
            Objects.requireNonNull(text);
            Objects.requireNonNull(mode);
        }
    }

    private String owner = "";
    private final Map<String, Draft> drafts = new HashMap<>();

    synchronized void reset(String project) {
        owner = project;
        drafts.clear();
    }

    synchronized Draft get(String project, String key) {
        return owner.equals(project) ? drafts.get(key) : null;
    }

    synchronized boolean put(String project, String key, Draft draft) {
        if (project.isEmpty() || !owner.equals(project) || key.isEmpty()) return false;
        drafts.put(key, Objects.requireNonNull(draft));
        return true;
    }

    synchronized void retain(String project, Set<String> alive) {
        if (owner.equals(project)) drafts.keySet().retainAll(alive);
    }
}

package io.frankheat.gingersnap;

import java.util.*;
import static io.frankheat.gingersnap.HttpCodec.*;

/** Project-owned drafts. Sending and selection use stable IDs, never strip positions. */
final class RepeaterTabs {
    static final String DEFAULT_URL = "https://example.com/",
            DEFAULT_RAW = "GET / HTTP/1.1\nHost: example.com\n\n";

    record Version(
            String key,
            String url,
            String raw,
            Request original,
            String response,
            String responseId,
            HttpMessageDocument.Mode mode,
            String error,
            Request sentRequest) {
        Version(
                String key,
                String url,
                String raw,
                Request original,
                String response,
                String responseId,
                HttpMessageDocument.Mode mode,
                String error) {
            this(key, url, raw, original, response, responseId, mode, error, null);
        }
    }

    record Draft(
            String id,
            long number,
            String name,
            String url,
            String raw,
            Request original,
            String response,
            String responseId,
            boolean responseSelected,
            HttpMessageDocument.Mode draftMode,
            String error,
            List<Version> history,
            int cursor,
            Version live) {
        Draft {
            history = List.copyOf(history);
        }

        Draft(
                String id,
                long number,
                String name,
                String url,
                String raw,
                Request original,
                String response,
                String responseId,
                boolean responseSelected,
                HttpMessageDocument.Mode draftMode,
                String error) {
            this(
                    id,
                    number,
                    name,
                    url,
                    raw,
                    original,
                    response,
                    responseId,
                    responseSelected,
                    draftMode,
                    error,
                    List.of(),
                    -1,
                    null);
        }

        Draft(
                String id,
                long number,
                String name,
                String url,
                String raw,
                Request original,
                String response,
                String responseId,
                boolean responseSelected,
                HttpMessageDocument.Mode draftMode) {
            this(
                    id,
                    number,
                    name,
                    url,
                    raw,
                    original,
                    response,
                    responseId,
                    responseSelected,
                    draftMode,
                    "");
        }

        Draft(
                String id,
                long number,
                String name,
                String url,
                String raw,
                Request original,
                String response,
                String responseId,
                boolean responseSelected) {
            this(
                    id,
                    number,
                    name,
                    url,
                    raw,
                    original,
                    response,
                    responseId,
                    responseSelected,
                    HttpMessageDocument.Mode.RAW);
        }
    }

    record State(List<Draft> tabs, String selected, long nextNumber) {
        State {
            tabs = List.copyOf(tabs);
        }
    }

    enum Close {
        CURRENT,
        LEFT,
        RIGHT,
        OTHERS
    }

    static final class Entry {
        final String id;
        final long number;
        String name, url, raw, response, responseId, error;
        Request original;
        boolean busy, responseSelected;
        long revision;
        HttpMessageDocument.Mode draftMode;
        ToolMessageWorkspace.ViewState viewState;
        final List<Version> history = new ArrayList<>();
        int cursor = -1;
        Version live, inFlight;

        Version version(String key) {
            return new Version(key, url, raw, original, response, responseId, draftMode, error);
        }

        private static boolean sameDraft(Version a, Version b) {
            return a != null
                    && b != null
                    && a.url().equals(b.url())
                    && a.raw().equals(b.raw())
                    && a.mode() == b.mode();
        }

        private int backIndex() {
            return cursor >= 0
                    ? cursor - 1
                    : history.size()
                            - (history.isEmpty()
                                            || !sameDraft(
                                                    version(""), history.get(history.size() - 1))
                                    ? 1
                                    : 2);
        }

        boolean canBack() {
            return !busy && backIndex() >= 0;
        }

        boolean canForward() {
            return !busy && cursor >= 0;
        }

        boolean navigate(int direction) {
            if (direction < 0 ? !canBack() : !canForward()) return false;
            if (cursor < 0) live = version("");
            int next = direction < 0 ? backIndex() : cursor + 1;
            if (direction > 0
                    && (next >= history.size()
                            || next == history.size() - 1 && sameDraft(live, history.get(next)))) {
                apply(live);
                cursor = -1;
                live = null;
            } else {
                cursor = next;
                apply(history.get(next));
            }
            viewState = null;
            revision++;
            return true;
        }

        private void apply(Version v) {
            url = v.url();
            raw = v.raw();
            original = v.original();
            response = v.response();
            responseId = v.responseId();
            draftMode = v.mode();
            error = v.error();
        }

        String responseStorage() {
            return cursor >= 0 ? history.get(cursor).key() : id;
        }

        void startingSend() {
            inFlight = version("");
            cursor = -1;
            live = null;
        }

        Version completedSend() {
            return completedSend(null);
        }

        Request sentRequest() {
            return history.stream()
                    .filter(v -> v.responseId().equals(responseId))
                    .map(Version::sentRequest)
                    .filter(Objects::nonNull)
                    .findFirst()
                    .orElse(null);
        }

        Version completedSend(Request actual) {
            Version sent = inFlight == null ? version("") : inFlight;
            inFlight = null;
            Version saved =
                    new Version(
                            UUID.randomUUID().toString(),
                            sent.url(),
                            sent.raw(),
                            sent.original(),
                            response,
                            responseId,
                            sent.mode(),
                            error,
                            actual);
            history.add(saved);
            cursor = -1;
            live = null;
            return saved;
        }

        void copyHistory(Entry source) {
            history.clear();
            history.addAll(source.history);
            cursor = source.cursor;
            live = source.live;
        }

        Entry(Draft d) {
            history.addAll(d.history());
            cursor =
                    d.cursor() >= 0 && d.cursor() < history.size() && d.live() != null
                            ? d.cursor()
                            : -1;
            live = cursor < 0 ? null : d.live();
            error = d.error();
            draftMode = d.draftMode();
            id = d.id();
            number = d.number();
            name = d.name();
            url = d.url();
            raw = d.raw();
            original = d.original();
            response = d.response();
            responseId = d.responseId();
            responseSelected = d.responseSelected();
        }

        String label() {
            return name.isBlank() ? Long.toString(number) : name;
        }

        Draft snapshot() {
            return new Draft(
                    id,
                    number,
                    name,
                    url,
                    raw,
                    original,
                    response,
                    responseId,
                    responseSelected,
                    draftMode,
                    error,
                    history,
                    cursor,
                    live);
        }
    }

    private final List<Entry> entries = new ArrayList<>();
    private String selected;
    private long nextNumber;

    RepeaterTabs(State state) {
        nextNumber = Math.max(1, state.nextNumber());
        for (Draft d : state.tabs())
            if (d.number() > 0 && find(d.id()) == null) {
                entries.add(new Entry(d));
                nextNumber = Math.max(nextNumber, d.number() + 1);
            }
        selected = state.selected();
        if (entries.isEmpty()) add(null);
        else if (find(selected) == null) selected = entries.get(0).id;
    }

    static State legacy(
            String url, String raw, Request original, String response, String responseId) {
        String id = UUID.randomUUID().toString();
        return new State(
                List.of(
                        new Draft(
                                id,
                                1,
                                "",
                                url,
                                raw,
                                original,
                                response,
                                responseId,
                                !responseId.isEmpty(),
                                original == null && raw.equals(DEFAULT_RAW)
                                        ? HttpMessageDocument.Mode.PRETTY
                                        : HttpMessageDocument.Mode.RAW)),
                id,
                2);
    }

    Entry add(Request request) {
        if (request != null && !request.content().omission().isEmpty())
            throw new IllegalArgumentException(CapturePolicy.INCOMPLETE);
        long number = nextNumber++;
        Entry entry =
                new Entry(
                        new Draft(
                                UUID.randomUUID().toString(),
                                number,
                                "",
                                request == null ? DEFAULT_URL : request.uri().toString(),
                                request == null
                                        ? DEFAULT_RAW
                                        : RequestDraft.display(
                                                request, HttpMessageDocument.Mode.PRETTY),
                                request,
                                "",
                                "",
                                false,
                                HttpMessageDocument.Mode.PRETTY));
        entries.add(entry);
        selected = entry.id;
        return entry;
    }

    Entry duplicate(String id) {
        Entry source = find(id);
        if (source == null) throw new IllegalArgumentException("Tab no longer exists");
        Request original = source.original;
        if (original != null)
            original =
                    new Request(
                            original.method(),
                            original.uri(),
                            List.copyOf(original.headers()),
                            original.content().onDisk()
                                    ? original.content()
                                    : MessageBody.of(original.body().clone()),
                            original.protocol(),
                            List.copyOf(original.trailers()));
        Entry copy =
                new Entry(
                        new Draft(
                                UUID.randomUUID().toString(),
                                nextNumber++,
                                "",
                                source.url,
                                source.raw,
                                original,
                                "",
                                "",
                                false,
                                source.draftMode));
        entries.add(copy);
        selected = copy.id;
        return copy;
    }

    List<Entry> entries() {
        return Collections.unmodifiableList(entries);
    }

    Entry find(String id) {
        return entries.stream().filter(e -> e.id.equals(id)).findFirst().orElse(null);
    }

    Entry selected() {
        return find(selected);
    }

    void select(String id) {
        if (find(id) != null) selected = id;
    }

    boolean move(String id, int position) {
        Entry entry = find(id);
        if (entry == null) return false;
        int from = entries.indexOf(entry), to = Math.max(0, Math.min(entries.size() - 1, position));
        if (from == to) return false;
        entries.remove(from);
        entries.add(to, entry);
        return true;
    }

    void rename(String id, String name) {
        Entry e = find(id);
        if (e != null) e.name = name.trim();
    }

    void close(String id, Close action) {
        Entry target = find(id);
        if (target == null) return;
        int index = entries.indexOf(target), selectedIndex = entries.indexOf(selected());
        List<Entry> remove = new ArrayList<>();
        for (int i = 0; i < entries.size(); i++)
            if (switch (action) {
                case CURRENT -> i == index;
                case LEFT -> i < index;
                case RIGHT -> i > index;
                case OTHERS -> i != index;
            }) remove.add(entries.get(i));
        entries.removeAll(remove);
        if (entries.isEmpty()) add(null);
        else if (find(selected) == null)
            selected = entries.get(Math.min(Math.max(0, selectedIndex), entries.size() - 1)).id;
    }

    State snapshot() {
        return new State(entries.stream().map(Entry::snapshot).toList(), selected, nextNumber);
    }
}

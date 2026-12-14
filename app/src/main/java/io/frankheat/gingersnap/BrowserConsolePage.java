package io.frankheat.gingersnap;

import android.os.*;
import android.webkit.*;
import org.json.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import static io.frankheat.gingersnap.BrowserConsoleStore.Level;

/** Page/frame evaluation through bounded channels, without a debugger endpoint or app-operation bridge. */
final class BrowserConsolePage {
    final BrowserConsoleStore store;
    final BrowserConsoleStore.Key key;
    final BrowserFrames frames;
    private BrowserFrames.Frame selected;
    private final Runnable frameObserver = this::framesChanged;
    private final WebView view;
    private final BooleanSupplier valid;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final String evaluation, completion;
    private final BrowserPreferences preferences;
    private long document;
    private boolean closed, busy, firstNavigation = true;
    private String pending = "";
    private Runnable timeout, poll;

    BrowserConsolePage(
            WebView view,
            BrowserFrames frames,
            BrowserConsoleStore store,
            String project,
            String tab,
            BooleanSupplier valid) {
        this.view = view;
        this.frames = frames;
        frames.observe(frameObserver);
        this.store = store;
        this.key = new BrowserConsoleStore.Key(project, tab);
        this.valid = valid;
        preferences = new BrowserPreferences(view.getContext());
        evaluation = script(view, "console/evaluate.js");
        completion = script(view, "console/complete.js");
    }

    private static final Map<String, String> SCRIPTS = new HashMap<>();

    static synchronized String script(WebView view, String name) {
        String cached = SCRIPTS.get(name);
        if (cached != null) return cached;
        try (var stream = view.getContext().getAssets().open(name);
                var buffer = new java.io.ByteArrayOutputStream()) {
            byte[] chunk = new byte[4096];
            int count;
            while ((count = stream.read(chunk)) != -1) buffer.write(chunk, 0, count);
            String value =
                    new String(buffer.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
            SCRIPTS.put(name, value);
            return value;
        } catch (java.io.IOException error) {
            throw new IllegalStateException("Console scripts are unavailable", error);
        }
    }

    boolean available() {
        return !closed && valid.getAsBoolean() && frames.available(selected);
    }

    boolean busy() {
        return busy;
    }

    String url() {
        return closed ? "" : selected == null ? Objects.toString(view.getUrl(), "") : selected.url;
    }

    BrowserFrames.Frame selectedFrame() {
        return selected;
    }

    void selectFrame(BrowserFrames.Frame frame) {
        if (selected == frame) return;
        cancel("Evaluation cancelled: execution context changed.");
        document++;
        selected = frame;
        store.changed();
    }

    private void framesChanged() {
        if (closed) return;
        if (selected != null && !frames.available(selected)) {
            document++;
            cancel("Evaluation cancelled: frame changed or was removed.");
        }
        store.changed();
    }

    private void evaluate(String code, ValueCallback<String> callback) {
        frames.evaluate(selected, code)
                .whenComplete(
                        (result, error) -> callback.onReceiveValue(error == null ? result : null));
    }

    void message(ConsoleMessage message) {
        Level level =
                switch (message.messageLevel()) {
                    case ERROR -> Level.ERROR;
                    case WARNING -> Level.WARNING;
                    case DEBUG -> Level.DEBUG;
                    default -> Level.LOG;
                };
        store.add(key, level, message.message(), message.sourceId(), message.lineNumber(), false);
    }

    void navigation(String url) {
        document++;
        cancel("Evaluation cancelled: page changed.");
        selected = null;
        if (!preferences.consolePreserveLog() && !firstNavigation) store.clear(key);
        firstNavigation = false;
        store.add(key, Level.NOTICE, "Navigated to " + url, url, 0, false);
    }

    void changed() {
        store.changed();
    }

    boolean execute(String command) {
        if (!available()
                || busy
                || command.isBlank()
                || command.length() > BrowserConsoleStore.MAX_COMMAND) return false;
        busy = true;
        String token = "__gingersnap_console_" + UUID.randomUUID().toString().replace("-", "");
        pending = token;
        long revision = document;
        store.command(key, command);
        timeout =
                () -> {
                    if (current(token, revision))
                        finish(
                                token,
                                Level.ERROR,
                                "Evaluation timed out. This does not stop JavaScript already running in the page.");
                };
        main.postDelayed(timeout, 15000);
        try {
            evaluate(
                    evaluation
                            + "("
                            + JSONObject.quote(command)
                            + ","
                            + JSONObject.quote(token)
                            + ")",
                    raw -> {
                        if (!current(token, revision)) return;
                        try {
                            JSONObject result = decode(raw);
                            if (result.optBoolean("pending")) {
                                poll(token, revision);
                                return;
                            }
                            finish(
                                    token,
                                    result.optBoolean("ok") ? Level.RESULT : Level.ERROR,
                                    result.optString("text", "undefined"));
                        } catch (Exception error) {
                            finish(token, Level.ERROR, "Could not read the JavaScript result.");
                        }
                    });
        } catch (RuntimeException error) {
            finish(token, Level.ERROR, "JavaScript evaluation is unavailable.");
        }
        return true;
    }

    private void poll(String token, long revision) {
        poll =
                () -> {
                    if (!current(token, revision)) return;
                    String code =
                            "(()=>{const h=window["
                                    + JSONObject.quote(token)
                                    + "];if(!h)return JSON.stringify({lost:true});if(!h.done)return null;return JSON.stringify(h.result);})()";
                    try {
                        evaluate(
                                code,
                                raw -> {
                                    if (!current(token, revision)) return;
                                    if (raw == null || raw.equals("null")) {
                                        poll(token, revision);
                                        return;
                                    }
                                    try {
                                        JSONObject result = decode(raw);
                                        finish(
                                                token,
                                                result.optBoolean("ok")
                                                        ? Level.RESULT
                                                        : Level.ERROR,
                                                result.optBoolean("lost")
                                                        ? "The page no longer contains this evaluation result."
                                                        : result.optString("text", "undefined"));
                                    } catch (Exception error) {
                                        finish(
                                                token,
                                                Level.ERROR,
                                                "Could not read the JavaScript result.");
                                    }
                                });
                    } catch (RuntimeException error) {
                        finish(token, Level.ERROR, "The page is no longer available.");
                    }
                };
        main.postDelayed(poll, 150);
    }

    private boolean current(String token, long revision) {
        return !closed && document == revision && pending.equals(token);
    }

    private void finish(String token, Level level, String text) {
        if (!pending.equals(token)) return;
        clearWork();
        cleanup(token);
        store.add(key, level, text, "", 0, true);
    }

    private void clearWork() {
        pending = "";
        busy = false;
        if (timeout != null) main.removeCallbacks(timeout);
        if (poll != null) main.removeCallbacks(poll);
        timeout = null;
        poll = null;
    }

    private void cleanup(String token) {
        if (closed) return;
        try {
            frames.evaluate(selected, "delete window[" + JSONObject.quote(token) + "]");
        } catch (RuntimeException ignored) {
        }
    }

    private void cancel(String reason) {
        if (busy) {
            String token = pending;
            clearWork();
            cleanup(token);
            store.add(key, Level.NOTICE, reason, "", 0, true);
        }
    }

    CompletableFuture<List<ConsoleCompletion.Candidate>> complete(ConsoleCompletion.Query query) {
        CompletableFuture<List<ConsoleCompletion.Candidate>> future = new CompletableFuture<>();
        if (!available() || query == null) {
            future.complete(List.of());
            return future;
        }
        long revision = document;
        Runnable expiry = () -> future.complete(List.of());
        main.postDelayed(expiry, 1500);
        future.whenComplete((v, e) -> main.removeCallbacks(expiry));
        try {
            evaluate(
                    completion + "(" + JSONObject.quote(query.path()) + ")",
                    raw -> {
                        if (future.isDone()) return;
                        if (closed || revision != document || !available()) {
                            future.complete(List.of());
                            return;
                        }
                        try {
                            Object decoded = new JSONTokener(raw).nextValue();
                            JSONArray values = new JSONArray((String) decoded);
                            List<ConsoleCompletion.Candidate> result = new ArrayList<>();
                            for (int i = 0; i < Math.min(100, values.length()); i++) {
                                JSONObject value = values.getJSONObject(i);
                                String name = value.getString("name");
                                if (name.matches("[A-Za-z_$][A-Za-z0-9_$]*"))
                                    result.add(
                                            new ConsoleCompletion.Candidate(
                                                    name, value.optBoolean("method")));
                            }
                            future.complete(List.copyOf(result));
                        } catch (Exception error) {
                            future.complete(List.of());
                        }
                    });
        } catch (RuntimeException error) {
            future.complete(List.of());
        }
        return future;
    }

    private static JSONObject decode(String raw) throws JSONException {
        Object value = new JSONTokener(raw).nextValue();
        if (!(value instanceof String)) throw new JSONException("No console response");
        return new JSONObject((String) value);
    }

    void dispose() {
        cancel("Evaluation cancelled: browser page closed or recreated.");
        closed = true;
        frames.remove(frameObserver);
        document++;
        main.removeCallbacksAndMessages(null);
        store.changed();
    }
}

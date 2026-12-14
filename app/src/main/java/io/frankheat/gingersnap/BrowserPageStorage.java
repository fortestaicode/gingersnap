package io.frankheat.gingersnap;

import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;
import android.webkit.WebView;
import androidx.webkit.CookieManagerCompat;
import androidx.webkit.WebViewFeature;
import org.json.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;

/** Access to a captured document. Frame channels expose data operations, never native app privileges. */
final class BrowserPageStorage {
    enum Kind {
        LOCAL,
        SESSION,
        COOKIES
    }

    record Entry(String name, String value, String attributes) {}

    final String url, origin;
    final BrowserFrames frames;
    final BrowserFrames.Frame frame;
    private final String cookieUrl;
    private final WebView view;
    private final BooleanSupplier current;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private String documentStamp;

    BrowserPageStorage(WebView view, String url, BooleanSupplier current) {
        this(view, url, current, null, null);
    }

    BrowserPageStorage(WebView view, String url, BooleanSupplier current, BrowserFrames frames) {
        this(view, url, current, frames, null);
    }

    private BrowserPageStorage(
            WebView view,
            String url,
            BooleanSupplier current,
            BrowserFrames frames,
            BrowserFrames.Frame frame) {
        this.view = view;
        this.url = url;
        this.current = current;
        this.frames = frames;
        this.frame = frame;
        if (url == null) throw new IllegalArgumentException("Open an HTTP or HTTPS page first.");
        var parsed = android.net.Uri.parse(url);
        String scheme = parsed.getScheme(), host = parsed.getHost();
        if (frame == null && (!("https".equals(scheme) || "http".equals(scheme)) || host == null))
            throw new IllegalArgumentException("Open an HTTP or HTTPS page first.");
        origin =
                frame == null
                        ? scheme
                                + "://"
                                + (host.contains(":") && !host.startsWith("[")
                                        ? "[" + host + "]"
                                        : host)
                                + (parsed.getPort() == -1 ? "" : ":" + parsed.getPort())
                        : frame.origin;
        cookieUrl =
                frame != null && !("http".equals(scheme) || "https".equals(scheme))
                        ? origin + "/"
                        : url;
    }

    BrowserPageStorage forFrame(BrowserFrames.Frame frame) {
        return frame == null
                ? this
                : new BrowserPageStorage(view, frame.url, current, frames, frame);
    }

    boolean available() {
        return current.getAsBoolean()
                && (frame == null
                        ? url.equals(view.getUrl())
                        : frames != null && frames.available(frame) && url.equals(frame.url));
    }

    boolean cookieDetails() {
        return WebViewFeature.isFeatureSupported(WebViewFeature.GET_COOKIE_INFO);
    }

    CompletableFuture<List<Entry>> read(Kind kind) {
        if (!available()) return failed("The page changed. Close Storage and open it again.");
        if (kind == Kind.COOKIES) return verifyFrame().thenCompose(v -> readCookies());
        return script(
                        "const s="
                                + store(kind)
                                + ";const entries=[];for(let i=0;i<s.length;i++){const key=s.key(i);entries.push([key,s.getItem(key)]);}return entries;")
                .thenApply(
                        result -> {
                            try {
                                JSONArray data = result.getJSONArray("value");
                                List<Entry> entries = new ArrayList<>();
                                for (int i = 0; i < data.length(); i++) {
                                    JSONArray pair = data.getJSONArray(i);
                                    entries.add(
                                            new Entry(pair.getString(0), pair.getString(1), ""));
                                }
                                entries.sort(Comparator.comparing(Entry::name));
                                return List.copyOf(entries);
                            } catch (JSONException e) {
                                throw new IllegalStateException("Invalid storage data", e);
                            }
                        });
    }

    private CompletableFuture<List<Entry>> readCookies() {
        if (!available()) return failed("The page changed. Close Storage and open it again.");
        if (frame != null && !cookieDetails())
            return failed(
                    "Update Android System WebView to inspect embedded-frame cookies safely.");
        CookieManager cookies = CookieManager.getInstance();
        CompletableFuture<List<Entry>> future = new CompletableFuture<>();
        Runnable timeout =
                () ->
                        future.completeExceptionally(
                                new IllegalStateException(
                                        "Cookies did not respond. Refresh Storage to retry."));
        handler.postDelayed(timeout, 10000);
        CompletableFuture.supplyAsync(
                        () -> {
                            List<Entry> entries = new ArrayList<>();
                            if (WebViewFeature.isFeatureSupported(WebViewFeature.GET_COOKIE_INFO))
                                for (String line :
                                        CookieManagerCompat.getCookieInfo(cookies, cookieUrl)) {
                                    Entry entry = cookie(line);
                                    if (frame == null || !partitioned(entry)) entries.add(entry);
                                }
                            else {
                                String line = cookies.getCookie(cookieUrl);
                                if (line != null)
                                    for (String pair : line.split(";\\s*"))
                                        entries.add(cookie(pair));
                            }
                            entries.sort(
                                    Comparator.comparing(Entry::name)
                                            .thenComparing(Entry::attributes));
                            return List.copyOf(entries);
                        })
                .whenComplete(
                        (entries, error) ->
                                handler.post(
                                        () -> {
                                            handler.removeCallbacks(timeout);
                                            if (future.isDone()) return;
                                            if (!available())
                                                future.completeExceptionally(
                                                        new IllegalStateException(
                                                                "The page changed. Close Storage and open it again."));
                                            else if (error != null)
                                                future.completeExceptionally(error);
                                            else future.complete(entries);
                                        }));
        return future;
    }

    private CompletableFuture<Void> verifyFrame() {
        if (frame == null) return CompletableFuture.completedFuture(null);
        return frames.evaluate(frame, "true")
                .thenCompose(
                        value ->
                                available()
                                        ? CompletableFuture.completedFuture(null)
                                        : failed(
                                                "The frame changed. Select its current document again."));
    }

    CompletableFuture<Void> save(Kind kind, Entry original, Entry entry) {
        if (kind == Kind.COOKIES) {
            if (!cookieDetails())
                return failed(
                        "Update Android System WebView to edit cookies with their original attributes.");
            if (frame != null && partitioned(entry))
                return failed("Partitioned cookies cannot be edited safely in embedded frames.");
            try {
                CookieSyntax.check(
                                entry.name(), entry.value(), entry.attributes(), original != null)
                        .requireValid();
            } catch (IllegalArgumentException e) {
                return failed(e);
            }
            if (original != null && !identity(original).equals(identity(entry)))
                return failed(
                        "Cookie name, domain, path and partition identify the cookie. Delete it and add a new cookie to change them.");
            return setCookie(entry, false, original != null);
        }
        String key = JSONObject.quote(entry.name()), value = JSONObject.quote(entry.value());
        String rename =
                original != null && !original.name().equals(entry.name())
                        ? "if(s.getItem("
                                + key
                                + ")!==null)throw Error('A storage item with this name already exists.');"
                        : "";
        String remove =
                original != null && !original.name().equals(entry.name())
                        ? "s.removeItem(" + JSONObject.quote(original.name()) + ");"
                        : "";
        if (original == null)
            rename =
                    "if(s.getItem("
                            + key
                            + ")!==null)throw Error('A storage item with this name already exists.');";
        return script(
                        "const s="
                                + store(kind)
                                + ";"
                                + rename
                                + "s.setItem("
                                + key
                                + ","
                                + value
                                + ");"
                                + remove
                                + "return true;")
                .thenApply(v -> null);
    }

    CompletableFuture<Void> delete(Kind kind, Entry entry) {
        if (kind == Kind.COOKIES)
            return cookieDetails()
                    ? setCookie(entry, true, true)
                    : failed(
                            "Update Android System WebView to delete cookies with their original attributes.");
        return script(
                        store(kind)
                                + ".removeItem("
                                + JSONObject.quote(entry.name())
                                + ");return true;")
                .thenApply(v -> null);
    }

    CompletableFuture<Void> clear(Kind kind) {
        if (kind != Kind.COOKIES)
            return script(store(kind) + ".clear();return true;").thenApply(v -> null);
        return read(kind)
                .thenCompose(
                        entries -> {
                            CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
                            for (Entry entry : entries)
                                chain = chain.thenCompose(v -> delete(kind, entry));
                            return chain;
                        });
    }

    private CompletableFuture<Void> setCookie(Entry entry, boolean delete, boolean fromCookieInfo) {
        return verifyFrame().thenCompose(v -> applyCookie(entry, delete, fromCookieInfo));
    }

    private CompletableFuture<Void> applyCookie(
            Entry entry, boolean delete, boolean fromCookieInfo) {
        if (!available()) return failed("The page changed. Close Storage and open it again.");
        CompletableFuture<Void> future = new CompletableFuture<>();
        String attributes = effectiveAttributes(entry.attributes(), delete, fromCookieInfo);
        String line =
                entry.name()
                        + "="
                        + (delete && !entry.name().isEmpty() ? "" : entry.value())
                        + (attributes.isEmpty() ? "" : "; " + attributes)
                        + (delete ? "; Max-Age=0" : "");
        Runnable timeout =
                () ->
                        future.completeExceptionally(
                                new IllegalStateException(
                                        "Cookie operation timed out. Refresh Storage to check its state."));
        handler.postDelayed(timeout, 10000);
        future.whenComplete((v, error) -> handler.removeCallbacks(timeout));
        try {
            CookieManager.getInstance()
                    .setCookie(
                            cookieUrl,
                            line,
                            accepted -> {
                                if (future.isDone()) return;
                                if (Boolean.TRUE.equals(accepted))
                                    CompletableFuture.runAsync(
                                                    () -> CookieManager.getInstance().flush())
                                            .whenComplete(
                                                    (v, error) ->
                                                            handler.post(
                                                                    () -> {
                                                                        if (error == null)
                                                                            future.complete(null);
                                                                        else
                                                                            future
                                                                                    .completeExceptionally(
                                                                                            error);
                                                                    }));
                                else
                                    future.completeExceptionally(
                                            new IllegalArgumentException(
                                                    "WebView rejected this cookie. Check its domain, path and security attributes."));
                            });
        } catch (RuntimeException e) {
            handler.removeCallbacks(timeout);
            future.completeExceptionally(e);
        }
        return future;
    }

    private CompletableFuture<JSONObject> script(String body) {
        if (!available()) return failed("The page changed. Close Storage and open it again.");
        CompletableFuture<JSONObject> future = new CompletableFuture<>();
        String stamp =
                documentStamp == null
                        ? ""
                        : "if(String(performance.timeOrigin)!=="
                                + JSONObject.quote(documentStamp)
                                + ")throw Error('The page changed. Close Storage and open it again.');";
        String code =
                "(()=>{try{if(location.href!=="
                        + JSONObject.quote(url)
                        + ")throw Error('The page changed. Close Storage and open it again.');"
                        + stamp
                        + "const value=(()=>{"
                        + body
                        + "})();return JSON.stringify({value:value,stamp:String(performance.timeOrigin)});}catch(e){return JSON.stringify({error:String(e.message||e)});}})()";
        Runnable timeout =
                () ->
                        future.completeExceptionally(
                                new IllegalStateException(
                                        "Storage did not respond. Refresh or reopen Storage."));
        handler.postDelayed(timeout, 10000);
        try {
            evaluate(code)
                    .whenComplete(
                            (raw, error) -> {
                                handler.removeCallbacks(timeout);
                                if (future.isDone()) return;
                                if (error != null) {
                                    future.completeExceptionally(error);
                                    return;
                                }
                                if (!available()) {
                                    future.completeExceptionally(
                                            new IllegalStateException(
                                                    "The page changed. Close Storage and open it again."));
                                    return;
                                }
                                try {
                                    Object decoded = new JSONTokener(raw).nextValue();
                                    if (!(decoded instanceof String))
                                        throw new JSONException("No document response");
                                    JSONObject result = new JSONObject((String) decoded);
                                    if (result.has("error"))
                                        throw new IllegalStateException(result.getString("error"));
                                    documentStamp = result.getString("stamp");
                                    future.complete(result);
                                } catch (Exception e) {
                                    future.completeExceptionally(
                                            new IllegalStateException(
                                                    e.getMessage() == null
                                                            ? "Storage is unavailable for this page."
                                                            : e.getMessage(),
                                                    e));
                                }
                            });
        } catch (RuntimeException e) {
            handler.removeCallbacks(timeout);
            future.completeExceptionally(e);
        }
        return future;
    }

    private CompletableFuture<String> evaluate(String code) {
        if (frames != null) return frames.evaluate(frame, code);
        CompletableFuture<String> future = new CompletableFuture<>();
        try {
            view.evaluateJavascript(code, future::complete);
        } catch (RuntimeException error) {
            future.completeExceptionally(error);
        }
        return future;
    }

    private static boolean partitioned(Entry entry) {
        return Arrays.stream(entry.attributes().split(";"))
                .anyMatch(v -> v.trim().equalsIgnoreCase("partitioned"));
    }

    private static String store(Kind kind) {
        return kind == Kind.LOCAL ? "window.localStorage" : "window.sessionStorage";
    }

    static Entry cookie(String line) {
        int end = line.indexOf(';');
        String pair = end < 0 ? line : line.substring(0, end);
        int equal = pair.indexOf('=');
        return new Entry(
                equal < 0 ? "" : pair.substring(0, equal).trim(),
                equal < 0 ? pair.trim() : pair.substring(equal + 1),
                end < 0 ? "" : line.substring(end + 1).trim());
    }

    static void validateCookie(Entry entry) {
        CookieSyntax.check(entry.name(), entry.value(), entry.attributes(), false).requireValid();
    }

    private String identity(Entry entry) {
        String domain = android.net.Uri.parse(cookieUrl).getHost(), path = defaultPath();
        for (String attribute : entry.attributes().split(";")) {
            String[] pair = attribute.trim().split("=", 2);
            if (pair.length == 2) {
                if (pair[0].trim().equalsIgnoreCase("domain"))
                    domain = pair[1].trim().replaceFirst("^\\.", "").toLowerCase(Locale.ROOT);
                if (pair[0].trim().equalsIgnoreCase("path")) path = pair[1].trim();
            }
        }
        return entry.name()
                + "\n"
                + domain
                + "\n"
                + path
                + "\n"
                + Arrays.stream(entry.attributes().split(";"))
                        .anyMatch(a -> a.trim().equalsIgnoreCase("partitioned"));
    }

    private String defaultPath() {
        String path = android.net.Uri.parse(cookieUrl).getPath();
        int last = path == null ? -1 : path.lastIndexOf('/');
        return last <= 0 ? "/" : path.substring(0, last);
    }

    /** Chromium reports a bare host for host-only cookies and a leading dot for domain cookies. */
    static String effectiveAttributes(String raw, boolean delete, boolean fromCookieInfo) {
        List<String> attributes = new ArrayList<>();
        for (String attribute : raw.split(";")) {
            String value = attribute.trim();
            if (value.isEmpty()) continue;
            String[] pair = value.split("=", 2);
            String key = pair[0].trim().toLowerCase(Locale.ROOT);
            if (fromCookieInfo
                    && key.equals("domain")
                    && pair.length == 2
                    && !pair[1].trim().startsWith(".")) continue;
            if (delete && (key.equals("expires") || key.equals("max-age"))) continue;
            attributes.add(value);
        }
        return String.join("; ", attributes);
    }

    private static <T> CompletableFuture<T> failed(Throwable error) {
        CompletableFuture<T> result = new CompletableFuture<>();
        result.completeExceptionally(error);
        return result;
    }

    private static <T> CompletableFuture<T> failed(String message) {
        return failed(new IllegalStateException(message));
    }
}

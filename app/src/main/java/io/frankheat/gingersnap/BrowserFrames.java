package io.frankheat.gingersnap;

import android.net.Uri;
import android.os.*;
import android.webkit.WebView;
import androidx.webkit.*;
import org.json.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;

/** Per-document channels. Page messages return data, never invoke native app operations. UI thread only. */
final class BrowserFrames {
    private static final class Route {
        final String id, origin, token;
        final JavaScriptReplyProxy proxy;
        final boolean main;

        Route(String id, String origin, String token, JavaScriptReplyProxy proxy, boolean main) {
            this.id = id;
            this.origin = origin;
            this.token = token;
            this.proxy = proxy;
            this.main = main;
        }
    }

    static final class Frame {
        final String id;
        String origin, url, stamp, name = "", title = "", parent = "", reason = "unconnected";
        boolean alive = true;
        private Route route, reporter;

        Frame(String id) {
            this.id = id;
        }

        boolean connected() {
            return alive && route != null && reason.isEmpty();
        }
    }

    private record Pending(Frame frame, CompletableFuture<String> future, Runnable timeout) {}

    private final WebView view;
    private final BooleanSupplier valid;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LinkedHashMap<String, Frame> frames = new LinkedHashMap<>();
    private final Map<String, Route> routes = new LinkedHashMap<>();
    private final Map<String, Pending> pending = new HashMap<>();
    private final Set<Runnable> observers = new HashSet<>();
    private final String bridge =
            "__gingersnap_frames_" + UUID.randomUUID().toString().replace("-", "");
    private ScriptHandler script;
    private boolean closed, notifying;
    final boolean supported;

    BrowserFrames(WebView view, BooleanSupplier valid) {
        this.view = view;
        this.valid = valid;
        supported =
                WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
                        && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT);
        if (!supported) return;
        WebViewCompat.addWebMessageListener(
                view,
                bridge,
                Set.of("*"),
                (source, message, origin, isMain, proxy) -> {
                    if (closed
                            || !valid.getAsBoolean()
                            || message.getType() != WebMessageCompat.TYPE_STRING) return;
                    String text = message.getData();
                    if (text == null || text.length() > 2100000) return;
                    String scheme = origin.getScheme();
                    if (!"http".equals(scheme) && !"https".equals(scheme)) return;
                    receive(text, origin.toString(), proxy, isMain);
                });
        script =
                WebViewCompat.addDocumentStartJavaScript(
                        view,
                        BrowserConsolePage.script(view, "browser/frames.js")
                                + "("
                                + JSONObject.quote(bridge)
                                + ")",
                        Set.of("*"));
    }

    String mainUrl() {
        return Objects.toString(view.getUrl(), "");
    }

    List<Frame> entries() {
        return List.copyOf(frames.values());
    }

    int depth(Frame frame) {
        int depth = 0;
        Set<String> seen = new HashSet<>();
        for (Frame parent = frames.get(frame.parent);
                parent != null && depth < 12 && seen.add(parent.id);
                parent = frames.get(parent.parent)) depth++;
        return depth;
    }

    boolean available(Frame frame) {
        return !closed
                && valid.getAsBoolean()
                && (frame == null
                        || frame.connected()
                                && frames.get(frame.id) == frame
                                && routes.get(frame.route.id) == frame.route);
    }

    void observe(Runnable observer) {
        observers.add(observer);
    }

    void remove(Runnable observer) {
        observers.remove(observer);
    }

    private void changed() {
        if (notifying) return;
        notifying = true;
        try {
            for (Runnable observer : List.copyOf(observers)) observer.run();
        } finally {
            notifying = false;
        }
    }

    void refresh() {
        if (closed) return;
        for (Route route : List.copyOf(routes.values()))
            try {
                route.proxy.postMessage(
                        "{\"type\":\"refresh\",\"channel\":" + JSONObject.quote(route.id) + "}");
            } catch (RuntimeException ignored) {
            }
    }

    private void receive(String text, String origin, JavaScriptReplyProxy proxy, boolean isMain) {
        try {
            JSONObject message = new JSONObject(text);
            String type = message.optString("type");
            if (type.equals("ready")) {
                String url = message.optString("url"), token = message.optString("token");
                if (url.length() > 16384
                        || !token.matches("[a-zA-Z0-9-]{1,100}")
                        || !matchesOrigin(url, origin)) return;
                for (Route old : List.copyOf(routes.values()))
                    if (old.proxy == proxy || old.proxy.equals(proxy)) removeRoute(old);
                if (routes.size() >= 64) return;
                Route route = new Route(UUID.randomUUID().toString(), origin, token, proxy, isMain);
                routes.put(route.id, route);
                if (!isMain) {
                    Frame frame = frames.computeIfAbsent(token, Frame::new);
                    frame.route = route;
                    frame.origin = origin;
                    frame.url = url;
                    frame.stamp = token;
                    frame.reason = "";
                    frame.alive = true;
                    frame.name = clip(message.optString("name"));
                    frame.title = clip(message.optString("title"));
                }
                proxy.postMessage(
                        "{\"type\":\"bind\",\"channel\":" + JSONObject.quote(route.id) + "}");
                changed();
                return;
            }
            Route route = routes.get(message.optString("channel"));
            if (route == null
                    || !route.origin.equals(origin)
                    || !(route.proxy == proxy || route.proxy.equals(proxy))) return;
            if (type.equals("closed")) {
                removeRoute(route);
                changed();
                return;
            }
            if (type.equals("inventory")) {
                Frame own = frames.get(route.token);
                String url = message.optString("url");
                if (own != null && url.length() <= 16384 && matchesOrigin(url, origin)) {
                    own.url = url;
                    own.title = clip(message.optString("title"));
                    if (message.optBoolean("current")) own.reason = "";
                    else
                        unavailable(
                                own, "The document was replaced. Refresh contexts to reconnect.");
                }
                inventory(route, message.optJSONArray("rows"));
                return;
            }
            if (type.equals("location")) {
                Frame frame = frames.get(route.token);
                String url = message.optString("url");
                if (frame != null && url.length() <= 16384 && matchesOrigin(url, origin)) {
                    frame.url = url;
                    changed();
                }
                return;
            }
            if (!type.equals("result")) return;
            Pending request = pending.get(message.optString("id"));
            if (request == null || request.frame() == null || request.frame().route != route)
                return;
            if (message.has("error")) {
                if (!message.optBoolean("moved"))
                    unavailable(request.frame(), message.getString("error"));
                request.future()
                        .completeExceptionally(
                                new IllegalStateException(message.getString("error")));
                changed();
            } else request.future().complete(message.getString("result"));
        } catch (JSONException | RuntimeException ignored) {
        }
    }

    private void inventory(Route route, JSONArray rows) throws JSONException {
        if (rows == null || rows.length() > 128) return;
        Set<String> present = new HashSet<>();
        for (int i = 0; i < rows.length() && frames.size() < 192; i++) {
            JSONObject row = rows.getJSONObject(i);
            String id = row.optString("token"),
                    url = row.optString("url"),
                    mode = row.optString("mode");
            if (!id.matches("[a-zA-Z0-9-]{1,100}")
                    || id.equals(route.token)
                    || url.length() > 16384) continue;
            present.add(id);
            Frame frame = frames.computeIfAbsent(id, Frame::new);
            frame.reporter = route;
            frame.parent = row.optString("parent");
            frame.name = clip(row.optString("name"));
            if (!row.optString("title").isEmpty()) frame.title = clip(row.optString("title"));
            if (mode.equals("relay") && matchesOrigin(url, route.origin)) {
                frame.route = route;
                frame.url = url;
                frame.origin = route.origin;
                frame.stamp = id;
                frame.reason = "";
                frame.alive = true;
            } else if (frame.route == null) {
                frame.url = url;
                frame.origin = displayOrigin(url);
                frame.stamp = id;
                frame.reason = row.optString("reason", "unconnected");
            }
        }
        for (Frame frame : List.copyOf(frames.values()))
            if (frame.reporter == route && !present.contains(frame.id)) {
                if (frame.route != null && frame.route.token.equals(frame.id))
                    removeRoute(frame.route);
                else remove(frame);
            }
        changed();
    }

    private static String clip(String value) {
        return BrowserConsoleStore.clip(value, 160);
    }

    static String displayOrigin(String url) {
        Uri uri = Uri.parse(url);
        return uri.getHost() == null ? url : uri.getScheme() + "://" + uri.getEncodedAuthority();
    }

    static boolean matchesOrigin(String url, String origin) {
        if (url.equals("about:blank") || url.equals("about:srcdoc")) return true;
        try {
            Uri target = Uri.parse(url.startsWith("blob:") ? url.substring(5) : url),
                    source = Uri.parse(origin);
            String scheme = target.getScheme(), host = target.getHost();
            if (host == null || !("https".equals(scheme) || "http".equals(scheme))) return false;
            return scheme.equals(source.getScheme())
                    && host.equalsIgnoreCase(source.getHost())
                    && port(target) == port(source);
        } catch (RuntimeException error) {
            return false;
        }
    }

    private static int port(Uri uri) {
        return uri.getPort() < 0 ? ("https".equals(uri.getScheme()) ? 443 : 80) : uri.getPort();
    }

    CompletableFuture<String> evaluate(Frame frame, String code) {
        CompletableFuture<String> future = new CompletableFuture<>();
        if (!available(frame)) {
            future.completeExceptionally(
                    new IllegalStateException(
                            "The frame is unavailable. Refresh contexts and select a connected document."));
            return future;
        }
        if (pending.size() >= 128) {
            future.completeExceptionally(
                    new IllegalStateException("Too many pending frame operations."));
            return future;
        }
        String id = UUID.randomUUID().toString();
        Runnable timeout =
                () -> {
                    if (frame != null) {
                        unavailable(
                                frame, "The frame did not respond. Refresh contexts to reconnect.");
                        changed();
                    }
                    future.completeExceptionally(
                            new IllegalStateException(
                                    "The frame did not respond. It may have navigated or been removed."));
                };
        pending.put(id, new Pending(frame, future, timeout));
        main.postDelayed(timeout, 10000);
        future.whenComplete(
                (v, error) -> {
                    main.removeCallbacks(timeout);
                    pending.remove(id);
                });
        try {
            if (frame == null)
                view.evaluateJavascript(
                        code,
                        result -> {
                            if (available(null)) future.complete(result);
                            else
                                future.completeExceptionally(
                                        new IllegalStateException("The page changed."));
                        });
            else
                frame.route.proxy.postMessage(
                        "{\"type\":\"execute\",\"channel\":"
                                + JSONObject.quote(frame.route.id)
                                + ",\"target\":"
                                + JSONObject.quote(frame.id)
                                + ",\"id\":"
                                + JSONObject.quote(id)
                                + ",\"url\":"
                                + JSONObject.quote(frame.url)
                                + ",\"stamp\":"
                                + JSONObject.quote(frame.stamp)
                                + ",\"code\":"
                                + JSONObject.quote(code)
                                + "}");
        } catch (RuntimeException error) {
            future.completeExceptionally(error);
        }
        return future;
    }

    private void unavailable(Frame frame, String reason) {
        frame.reason = reason;
        for (Pending request : List.copyOf(pending.values()))
            if (request.frame() == frame)
                request.future().completeExceptionally(new IllegalStateException(reason));
    }

    private void remove(Frame frame) {
        frame.alive = false;
        frames.remove(frame.id);
        unavailable(frame, "The frame changed or was removed.");
    }

    private void removeRoute(Route route) {
        if (routes.remove(route.id) == null) return;
        for (Frame frame : List.copyOf(frames.values()))
            if (frame.route == route || frame.reporter == route) {
                Route child = frame.route;
                remove(frame);
                if (child != null && child != route && child.token.equals(frame.id))
                    removeRoute(child);
            }
    }

    void navigation() {
        for (Frame frame : List.copyOf(frames.values())) remove(frame);
        routes.clear();
        for (Pending request : List.copyOf(pending.values()))
            request.future().completeExceptionally(new IllegalStateException("The page changed."));
        changed();
    }

    void dispose() {
        closed = true;
        navigation();
        observers.clear();
        if (script != null) script.remove();
        if (supported) WebViewCompat.removeWebMessageListener(view, bridge);
        main.removeCallbacksAndMessages(null);
    }
}

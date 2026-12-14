package io.frankheat.gingersnap;

import android.content.Context;
import androidx.core.content.ContextCompat;
import androidx.webkit.ProxyConfig;
import androidx.webkit.ProxyController;
import androidx.webkit.WebViewFeature;
import java.util.function.Consumer;

/** WebView routing only: Session and ProxyService retain ownership of the actual proxy engine. */
final class BrowserProxyRoute {
    private final Context context;
    private final Session session;
    private final Runnable changed;
    private final Consumer<String> error;
    private final BrowserProxyRouteState state = new BrowserProxyRouteState();
    private boolean disposed;

    BrowserProxyRoute(Context context, Session session, Runnable changed, Consumer<String> error) {
        this.context = context;
        this.session = session;
        this.changed = changed;
        this.error = error;
    }

    BrowserProxyRouteState.Status status() {
        return state.status();
    }

    void configureIfChanged() {
        if (!disposed && !state.requested(session.proxyPort(), session.proxyEnabled())) configure();
    }

    void configure() {
        if (disposed) return;
        int port = session.proxyPort();
        boolean enabled = session.proxyEnabled();
        var request = state.begin(port, enabled);
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            if (!enabled) acknowledge(request);
            else
                error.accept(
                        context.getString(
                                R.string
                                        .ui_update_android_system_webview_proxy_configuration_is_not_supporte));
            return;
        }
        try {
            ProxyConfig.Builder route = new ProxyConfig.Builder().removeImplicitRules();
            if (enabled) route.addProxyRule("http://127.0.0.1:" + port);
            else route.addDirect();
            ProxyController.getInstance()
                    .setProxyOverride(
                            route.build(),
                            ContextCompat.getMainExecutor(context),
                            () -> acknowledge(request));
        } catch (Exception failure) {
            error.accept(context.getString(R.string.ui_webview_setup) + failure.getMessage());
        }
    }

    private void acknowledge(BrowserProxyRouteState.Configuration request) {
        if (state.complete(request, session.proxyPort(), session.proxyEnabled())) changed.run();
        else configureIfChanged();
    }

    boolean canBrowse() {
        var route = state.status();
        boolean enabled = session.proxyEnabled();
        ProxyEngine engine = session.engine;
        if (!route.ready() || route.enabled() != enabled) {
            error.accept(context.getString(R.string.browser_connection_updating));
            return false;
        }
        if (session.changingProject || engine == null) return false;
        if (!enabled) return true;
        if (route.port() != session.proxyPort()
                || engine.running() && engine.port() != route.port()) {
            error.accept(context.getString(R.string.proxy_port_updating));
            return false;
        }
        if (!engine.running()) {
            error.accept(context.getString(R.string.ui_start_the_proxy_from_the_top_bar));
            return false;
        }
        return true;
    }

    boolean connectionReady() {
        ProxyEngine engine = session.engine;
        var route = state.status();
        if (!route.ready()
                || route.enabled() != session.proxyEnabled()
                || engine == null
                || session.changingProject) return false;
        return !session.proxyEnabled()
                || route.port() == session.proxyPort()
                        && engine.running()
                        && engine.port() == route.port();
    }

    void dispose() {
        disposed = true;
        state.dispose();
    }
}

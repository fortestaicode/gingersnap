package io.frankheat.gingersnap;

import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Message;
import android.webkit.*;
import io.frankheat.gingersnap.BrowserTabs.Tab;
import static io.frankheat.gingersnap.BrowserAddress.valid;

/** One client per WebView. A suspended tab can later get another view with the same tab ID. */
final class BrowserWebViewClient extends WebViewClient implements DownloadListener {
    private final BrowserTabs tabs;
    private final Tab tab;
    private final WebView view;
    private final Context context;
    private final BrowserTabs.Listener listener;
    private final BrowserTabPreviews previews;
    private final BrowserConsoleStore consoleStore;
    private final String project;

    BrowserWebViewClient(
            BrowserTabs tabs,
            Tab tab,
            BrowserTabs.Listener listener,
            BrowserTabPreviews previews,
            BrowserConsoleStore consoleStore,
            String project) {
        this.tabs = tabs;
        this.tab = tab;
        this.view = tab.view;
        this.context = view.getContext();
        this.listener = listener;
        this.previews = previews;
        this.consoleStore = consoleStore;
        this.project = project;
    }

    void attach() {
        view.setDownloadListener(this);
        view.setWebViewClient(this);
        view.setWebChromeClient(new Chrome());
    }

    private void navigationFailed(boolean certificateFailure) {
        tab.finishDisplayTransition();
        tab.failed = true;
        if (certificateFailure) tab.certificateFailure = true;
        tab.loading = false;
        tab.progress = 100;
        listener.changed(false);
    }

    private boolean current(WebView source) {
        return source == view && tab.view == view;
    }

    @Override
    public void onDownloadStart(
            String url, String downloadAgent, String disposition, String mime, long length) {
        if (!current(view) || !listener.canLoad()) return;
        listener.download(
                new DownloadController.Info(
                        url,
                        downloadAgent,
                        disposition,
                        mime,
                        length,
                        CookieManager.getInstance().getCookie(url),
                        tab.navigationAt));
        tab.finishDisplayTransition();
        tab.loading = false;
        tab.progress = 100;
        tab.url = tab.documentUrl;
        tab.title = tab.documentTitle;
        tab.hasPage = !tab.documentUrl.isBlank();
        listener.changed(true);
    }

    @Override
    public boolean shouldOverrideUrlLoading(WebView source, WebResourceRequest request) {
        if (!current(source)) return true;
        if (request.isForMainFrame() && request.hasGesture() && !request.isRedirect())
            tab.finishDisplayTransition();
        if (request.isForMainFrame() && !request.isRedirect())
            tab.navigationAt = System.currentTimeMillis() - 1000;
        if (!valid(request.getUrl().toString())) {
            listener.message(
                    context.getString(R.string.ui_this_browser_supports_http_and_https_urls));
            return true;
        }
        if (!listener.canLoad()) {
            listener.message(context.getString(R.string.browser_connection_updating));
            return true;
        }
        if (request.isForMainFrame()) tab.prepareNavigation();
        return false;
    }

    @Override
    public void onPageStarted(WebView source, String url, Bitmap icon) {
        if (!current(source)) return;
        if (!tab.cachePrepared) tab.prepareNavigation();
        tab.cachePrepared = false;
        tab.documentRevision++;
        tab.committedRevision = -1;
        if (tab.console != null && project.equals(listener.consoleProject()))
            tab.console.navigation(url);
        if (tab.frames != null) tab.frames.navigation();
        if (!tab.loading) tab.navigationAt = System.currentTimeMillis() - 1000;
        if (valid(url) || url.equals("about:blank")) {
            tab.url = url;
            tab.hasPage = true;
        }
        previews.navigation(tab);
        tab.icon = null;
        tab.loading = true;
        tab.loaded = true;
        tab.failed = false;
        tab.certificateFailure = false;
        tab.visitRecorded = false;
        listener.changed(true);
    }

    @Override
    public void doUpdateVisitedHistory(WebView source, String url, boolean reload) {
        if (!current(source)
                || !valid(url)
                || source.getProgress() < 100
                || !BrowserAddress.sameDocument(tab.url, url)) return;
        tab.url = url;
        tab.loading = false;
        tab.progress = 100;
        tab.previewEligible = true;
        previews.request(tab);
        listener.changed(true);
    }

    @Override
    public void onPageCommitVisible(WebView source, String url) {
        if (!current(source) || !valid(url) || !url.equals(tab.url)) return;
        tab.documentUrl = url;
        tab.documentTitle = source.getTitle() == null ? "" : source.getTitle();
        tab.committedRevision = tab.documentRevision;
        tab.previewEligible = true;
        prepareDisplayMode(source);
        previews.request(tab);
    }

    @Override
    public void onPageFinished(WebView source, String url) {
        if (!current(source) || !url.equals(tab.url)) return;
        tab.loading = false;
        tab.progress = 100;
        tab.previewEligible = true;
        if (tab.failed) tab.finishDisplayTransition();
        else prepareDisplayMode(source);
        if (!tab.failed && !tab.visitRecorded && valid(url)) {
            tab.visitRecorded = true;
            listener.visited(url, source.getTitle() == null ? tab.title : source.getTitle());
        }
        previews.request(tab);
        listener.changed(true);
        if (tab.console != null) tab.console.changed();
        tabs.trim(false);
    }

    @Override
    public void onReceivedSslError(WebView source, SslErrorHandler handler, SslError error) {
        handler.cancel();
        // WebView also reports certificate errors for icons and embedded resources.
        // Only the pending top-level navigation owns the page failure UI.
        if (!current(source)
                || !tab.loading
                || !BrowserAddress.sameDocument(tab.url, error.getUrl())) return;
        navigationFailed(true);
        if (tabs.active() == tab) listener.tlsError();
    }

    @Override
    public void onReceivedError(
            WebView source, WebResourceRequest request, WebResourceError error) {
        if (!current(source) || !request.isForMainFrame()) return;
        navigationFailed(false);
        if (tab.console != null)
            consoleStore.add(
                    tab.console.key,
                    BrowserConsoleStore.Level.ERROR,
                    String.valueOf(error.getDescription()),
                    request.getUrl().toString(),
                    0,
                    false);
        if (tabs.active() == tab)
            listener.message(context.getString(R.string.ui_navigation) + error.getDescription());
    }

    @Override
    public void onFormResubmission(WebView source, Message dontResend, Message resend) {
        dontResend.sendToTarget();
        if (!current(source)) return;
        tab.finishDisplayTransition();
        listener.changed(false);
        listener.message(context.getString(R.string.tabs_no_resubmit));
    }

    @Override
    public boolean onRenderProcessGone(WebView source, RenderProcessGoneDetail detail) {
        if (!current(source)) return true;
        tabs.rendererGone(tab);
        return true;
    }

    /** A same-URL reload can finish the old document before committing its replacement. */
    private void prepareDisplayMode(WebView source) {
        if (!tab.pendingDisplayMode
                || tab.failed
                || tab.documentRevision <= tab.displayModeAfterRevision
                || tab.committedRevision != tab.documentRevision) return;
        long revision = tab.documentRevision;
        String url = tab.url;
        tab.displayMode.prepareFrame(
                tab.desktop,
                () ->
                        current(source)
                                && tab.pendingDisplayMode
                                && !tab.failed
                                && tab.documentRevision == revision
                                && tab.committedRevision == revision
                                && url.equals(tab.url),
                () -> {
                    tab.finishDisplayTransition();
                    previews.request(tab);
                    listener.changed(false);
                });
    }

    private final class Chrome extends WebChromeClient {
        @Override
        public boolean onShowFileChooser(
                WebView source, ValueCallback<Uri[]> callback, FileChooserParams params) {
            return current(source)
                    && tabs.active() == tab
                    && listener.chooseFiles(tab, callback, params);
        }

        @Override
        public boolean onConsoleMessage(ConsoleMessage message) {
            if (!current(view) || tab.console == null || !project.equals(listener.consoleProject()))
                return false;
            tab.console.message(message);
            return true;
        }

        @Override
        public void onProgressChanged(WebView source, int value) {
            if (!current(source)) return;
            tab.progress = value;
            listener.changed(false);
        }

        @Override
        public void onReceivedTitle(WebView source, String title) {
            if (!current(source) || !tab.hasPage) return;
            tab.title = title == null ? "" : title.substring(0, Math.min(160, title.length()));
            if (tab.documentUrl.equals(tab.url)) tab.documentTitle = tab.title;
            listener.changed(true);
        }

        @Override
        public void onReceivedIcon(WebView source, Bitmap icon) {
            if (!current(source) || icon == null) return;
            tab.icon = Bitmap.createScaledBitmap(icon, 64, 64, true);
            if (valid(tab.url)) listener.favicon(tab.url, tab.icon);
            listener.changed(false);
        }

        @Override
        public boolean onCreateWindow(
                WebView source, boolean dialog, boolean gesture, Message result) {
            if (!gesture || !listener.canLoad() || !current(source)) return false;
            Tab child = tabs.newTab("", true, tab.id);
            if (child == null) return false;
            child.hasPage = true;
            child.loaded = true;
            ((WebView.WebViewTransport) result.obj).setWebView(child.view);
            result.sendToTarget();
            listener.changed(true);
            return true;
        }

        @Override
        public void onCloseWindow(WebView source) {
            if (current(source)) tabs.close(tab.id);
        }
    }
}

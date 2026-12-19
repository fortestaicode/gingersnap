package io.frankheat.gingersnap;

import android.annotation.SuppressLint;
import android.content.*;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.webkit.*;
import android.widget.FrameLayout;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import static io.frankheat.gingersnap.BrowserAddress.valid;

/** Owns all tab lifecycles. All methods/callbacks run on the main thread; no app JavaScript bridge. */
final class BrowserTabs {
    static final int MAX_LIVE = 4;

    interface Listener {
        boolean canLoad();

        void changed(boolean save);

        void message(String text);

        void tlsError();

        default boolean chooseFiles(
                Tab tab, ValueCallback<Uri[]> callback, WebChromeClient.FileChooserParams params) {
            return false;
        }

        default void download(DownloadController.Info info) {}

        default void visited(String url, String title) {}

        default void favicon(String url, Bitmap icon) {}

        default BrowserConsoleStore consoleStore() {
            return null;
        }

        default String consoleProject() {
            return "";
        }
    }

    static final class Tab {
        final String id;
        String previewUrl = "";
        String url, title, opener = "", documentUrl = "", documentTitle = "";
        boolean pendingDisplayMode,
                desktop,
                hasPage,
                loaded,
                loading,
                failed,
                certificateFailure,
                visitRecorded,
                capturePending,
                cachePrepared,
                visualReady,
                previewEligible,
                previewBorrowed,
                previewFocusable,
                previewTouchFocusable;
        int progress = 100;
        long documentRevision,
                committedRevision = -1,
                displayModeAfterRevision,
                previewToken,
                used,
                navigationAt = System.currentTimeMillis();
        WebView view;
        ValueCallback<Uri[]> fileChoice;
        BrowserFrames frames;
        BrowserConsolePage console;
        BrowserDisplayMode displayMode;
        Bundle history;
        Bitmap icon, preview;

        void finishFileChoice(Uri[] files) {
            var callback = fileChoice;
            fileChoice = null;
            if (callback != null) callback.onReceiveValue(files);
        }

        /** LOAD_NO_CACHE bypasses the HTTP cache, but Blink can share memory resources across tabs. */
        void prepareNavigation() {
            finishFileChoice(null);
            if (view != null && view.getSettings().getCacheMode() == WebSettings.LOAD_NO_CACHE) {
                view.clearCache(false);
                cachePrepared = true;
            }
        }

        void finishDisplayTransition() {
            pendingDisplayMode = false;
            if (view != null) view.setAlpha(1f);
        }

        Tab(BrowserState.Tab saved) {
            id = saved.id();
            url = saved.url();
            title = saved.title();
            hasPage = saved.hasPage();
            desktop = saved.desktop();
        }
    }

    private final BrowserConsoleStore consoleStore;
    private final BrowserTabPreviews previews;
    private final Context context;
    private final FrameLayout host;
    private final Listener listener;
    private final List<Tab> tabs = new ArrayList<>();
    private String selected = "";
    private boolean paused, closed;
    private long clock;

    BrowserTabs(Context context, FrameLayout host, Listener listener) {
        this.context = context;
        previews =
                new BrowserTabPreviews(
                        this,
                        Session.get(context).previews,
                        () -> !closed && !paused,
                        () -> listener.changed(false));
        this.host = host;
        this.listener = listener;
        BrowserConsoleStore supplied = listener.consoleStore();
        consoleStore = supplied == null ? new BrowserConsoleStore() : supplied;
    }

    List<Tab> tabs() {
        return List.copyOf(tabs);
    }

    BrowserConsolePage console() {
        Tab tab = active();
        if (tab == null) return null;
        ensureView(tab);
        return tab.console;
    }

    Tab active() {
        return find(selected);
    }

    Tab find(String id) {
        return tabs.stream().filter(t -> t.id.equals(id)).findFirst().orElse(null);
    }

    private Tab owner(WebView view) {
        return tabs.stream().filter(t -> t.view == view).findFirst().orElse(null);
    }

    record Navigation(String url, Bundle state) {}

    record Recreation(String owner, Map<String, Navigation> navigation) {
        Recreation {
            navigation = Map.copyOf(navigation);
        }
    }

    /** In-memory configuration handoff only: no Activity/WebView references or Binder payload. */
    Recreation recreationState(String owner) {
        Map<String, Navigation> saved = new HashMap<>();
        if (!closed)
            for (Tab tab : tabs) {
                Bundle history = tab.history;
                if (tab.view != null) {
                    Bundle state = new Bundle();
                    WebBackForwardList list = tab.view.saveState(state);
                    if (list != null && list.getSize() > 0) history = state;
                }
                if (tab.hasPage && history != null)
                    saved.put(tab.id, new Navigation(tab.url, new Bundle(history)));
            }
        return new Recreation(owner, saved);
    }

    BrowserState snapshot() {
        return new BrowserState(
                tabs.stream()
                        .map(t -> new BrowserState.Tab(t.id, t.url, t.title, t.hasPage, t.desktop))
                        .toList(),
                selected);
    }

    void restore(BrowserState state) {
        restore(state, null);
    }

    void restore(BrowserState state, Recreation recreation) {
        captureActivePreview();
        destroyViews();
        tabs.clear();
        closed = false;
        String project = listener.consoleProject();
        previews.setProject(project);
        for (BrowserState.Tab saved : state.tabs()) {
            Tab tab = new Tab(saved);
            Navigation navigation =
                    recreation != null && project.equals(recreation.owner())
                            ? recreation.navigation().get(tab.id)
                            : null;
            if (navigation != null && tab.hasPage && tab.url.equals(navigation.url()))
                tab.history = new Bundle(navigation.state());
            tabs.add(tab);
            previews.load(tab);
        }
        selected = state.selected();
        activate(active(), false);
    }

    Tab newTab(String url, boolean select) {
        return newTab(url, select, "");
    }

    Tab newTab(String url, boolean select, String opener) {
        if (tabs.size() >= BrowserState.MAX_TABS) {
            listener.message(context.getString(R.string.tabs_limit, BrowserState.MAX_TABS));
            return null;
        }
        if (url == null) url = "";
        if (!url.isEmpty() && !valid(url)) {
            listener.message(
                    context.getString(R.string.ui_this_browser_supports_http_and_https_urls));
            return null;
        }
        Tab tab =
                new Tab(
                        new BrowserState.Tab(
                                UUID.randomUUID().toString(), url, "", !url.isEmpty()));
        tab.opener = opener;
        tab.used = ++clock;
        tabs.add(tab);
        if (select) {
            captureActivePreview();
            selected = tab.id;
            activate(tab, true);
        } else {
            if (tab.hasPage && listener.canLoad()) {
                ensureView(tab);
                tab.navigationAt = System.currentTimeMillis();
                tab.loaded = true;
                tab.loading = true;
                tab.progress = 0;
                tab.prepareNavigation();
                tab.view.loadUrl(tab.url);
                trim(false);
            }
            listener.changed(true);
        }
        return tab;
    }

    void select(String id) {
        Tab tab = find(id);
        if (tab == null) return;
        captureActivePreview();
        selected = id;
        activate(tab, true);
    }

    private void activate(Tab tab, boolean save) {
        if (tab == null || closed) return;
        tab.used = ++clock;
        ensureView(tab);
        previews.cancel(tab);
        for (Tab other : tabs)
            if (other.view != null) {
                if (other != tab) other.finishFileChoice(null);
                other.view.setId(other == tab ? R.id.webview : View.NO_ID);
                other.view.setVisibility(other == tab ? View.VISIBLE : View.INVISIBLE);
                if (other == tab && !paused) other.view.onResume();
                else other.view.onPause();
            }
        tab.view.bringToFront();
        ensureActiveLoaded();
        if (tab.loaded) previews.request(tab);
        trim(false);
        listener.changed(save);
    }

    /** Capture the last drawable frame immediately, then refresh after Chromium commits its current DOM. */
    void captureActivePreview() {
        Tab tab = active();
        previews.capture(tab);
        previews.request(tab);
    }

    void captureOverviewPreviews() {
        captureActivePreview();
        for (Tab tab : tabs) {
            if (tab.preview == null) previews.load(tab);
            if (tab != active()) previews.request(tab);
        }
    }

    void ensureActiveLoaded() {
        Tab tab = active();
        if (tab == null || closed) return;
        ensureView(tab);
        if (!tab.hasPage || tab.loaded || !listener.canLoad()) return;
        tab.navigationAt = System.currentTimeMillis();
        tab.loaded = true;
        tab.loading = true;
        tab.progress = 0;
        tab.prepareNavigation();
        if (tab.history != null) {
            Bundle history = tab.history;
            tab.history = null;
            if (tab.view.restoreState(history) != null) return;
        }
        if (valid(tab.url)) tab.view.loadUrl(tab.url);
        else {
            tab.loaded = false;
            tab.loading = false;
        }
    }

    boolean navigate(String url) {
        Tab tab = active();
        if (tab == null || !valid(url)) return false;
        if (!listener.canLoad()) return false;
        ensureView(tab);
        tab.finishDisplayTransition();
        tab.navigationAt = System.currentTimeMillis();
        tab.url = url;
        tab.hasPage = true;
        tab.loaded = true;
        tab.loading = true;
        tab.progress = 0;
        tab.history = null;
        previews.navigation(tab);
        tab.prepareNavigation();
        tab.view.loadUrl(url);
        listener.changed(true);
        return true;
    }

    void back() {
        Tab tab = active();
        if (tab != null && tab.view != null && tab.view.canGoBack() && listener.canLoad()) {
            tab.navigationAt = System.currentTimeMillis();
            tab.finishDisplayTransition();
            tab.prepareNavigation();
            tab.view.goBack();
        }
    }

    void forward() {
        Tab tab = active();
        if (tab != null && tab.view != null && tab.view.canGoForward() && listener.canLoad()) {
            tab.navigationAt = System.currentTimeMillis();
            tab.finishDisplayTransition();
            tab.prepareNavigation();
            tab.view.goForward();
        }
    }

    void reload() {
        Tab tab = active();
        if (tab == null || !listener.canLoad()) return;
        if (!tab.loaded) ensureActiveLoaded();
        else if (tab.view != null) {
            tab.navigationAt = System.currentTimeMillis();
            tab.prepareNavigation();
            tab.view.reload();
        }
    }

    void stop() {
        Tab tab = active();
        if (tab != null && tab.view != null) {
            tab.finishDisplayTransition();
            tab.view.stopLoading();
            tab.loading = false;
            tab.progress = 100;
            listener.changed(false);
        }
    }

    void applyPreferences() {
        String agent = new BrowserPreferences(context).userAgent();
        for (Tab tab : tabs) if (tab.displayMode != null) tab.displayMode.apply(tab.desktop, agent);
        applyCachePreferences();
    }

    void setDesktop(boolean desktop) {
        Tab tab = active();
        if (tab == null
                || closed
                || tab.loading
                || tab.pendingDisplayMode
                || tab.desktop == desktop
                || !listener.canLoad()) return;
        tab.desktop = desktop;
        ensureView(tab);
        // Keep intermediate reload/scale frames out of the visible page. Alpha preserves rendering
        // callbacks.
        tab.pendingDisplayMode = tab.hasPage && tab.loaded && valid(tab.url);
        tab.view.setAlpha(tab.pendingDisplayMode ? 0f : 1f);
        tab.displayModeAfterRevision = tab.documentRevision;
        tab.displayMode.apply(desktop, new BrowserPreferences(context).userAgent());
        if (tab.hasPage && tab.loaded && valid(tab.url)) {
            tab.view.setInitialScale(0);
            reload();
        }
        listener.changed(true);
    }

    void applyCachePreferences() {
        int mode =
                new BrowserPreferences(context).disableCache()
                        ? WebSettings.LOAD_NO_CACHE
                        : WebSettings.LOAD_DEFAULT;
        WebView memoryCache = null;
        for (Tab tab : tabs)
            if (tab.view != null) {
                if (mode == WebSettings.LOAD_NO_CACHE
                        && tab.view.getSettings().getCacheMode() != mode) memoryCache = tab.view;
                tab.view.getSettings().setCacheMode(mode);
            }
        if (memoryCache != null) memoryCache.clearCache(false);
    }

    CompletableFuture<Void> clearBrowsingData(boolean history, boolean cookies, boolean cache) {
        for (Tab tab : tabs) {
            if (history) tab.history = null;
            if (tab.view != null && history) tab.view.clearHistory();
        }
        if (cache) {
            previews.clearAll(tabs);
            WebView view =
                    tabs.stream()
                            .filter(t -> t.view != null)
                            .map(t -> t.view)
                            .findFirst()
                            .orElse(null);
            boolean temporary = view == null;
            if (temporary) view = new WebView(context);
            try {
                view.clearCache(true);
            } finally {
                if (temporary) view.destroy();
            }
        }
        if (!cookies) return CompletableFuture.completedFuture(null);
        WebStorage.getInstance().deleteAllData();
        var removed = new CompletableFuture<Void>();
        var manager = CookieManager.getInstance();
        manager.removeAllCookies(ignored -> removed.complete(null));
        return removed.thenRunAsync(manager::flush);
    }

    void close(String id) {
        Tab tab = find(id);
        if (tab == null) return;
        int position = tabs.indexOf(tab);
        boolean current = id.equals(selected);
        previews.remove(tab);
        destroy(tab);
        tabs.remove(tab);
        if (tabs.isEmpty()) {
            selected = "";
            newTab("", true);
            return;
        }
        if (current) {
            selected =
                    find(tab.opener) != null
                            ? tab.opener
                            : tabs.get(Math.min(position, tabs.size() - 1)).id;
            activate(active(), true);
        } else listener.changed(true);
    }

    record ClosedTab(
            Tab tab, int position, String fallback, String placeholder, boolean wasSelected) {}

    ClosedTab closeForUndo(String id) {
        Tab tab = find(id);
        if (tab == null) return null;
        int position = tabs.indexOf(tab);
        boolean last = tabs.size() == 1, wasSelected = id.equals(selected);
        previews.capture(tab);
        if (tab.view != null) {
            Bundle saved = new Bundle();
            tab.view.saveState(saved);
            tab.history = saved;
        }
        close(id);
        return new ClosedTab(tab, position, selected, last ? selected : "", wasSelected);
    }

    boolean undoClose(ClosedTab closedTab) {
        if (closed || closedTab == null || find(closedTab.tab.id) != null) return false;
        Tab placeholder = find(closedTab.placeholder);
        boolean removePlaceholder =
                placeholder != null
                        && tabs.size() == 1
                        && !placeholder.hasPage
                        && placeholder.url.isEmpty();
        if (tabs.size() >= BrowserState.MAX_TABS && !removePlaceholder) {
            listener.message(context.getString(R.string.tabs_limit, BrowserState.MAX_TABS));
            return false;
        }
        boolean select = closedTab.wasSelected && selected.equals(closedTab.fallback);
        if (removePlaceholder) {
            destroy(placeholder);
            tabs.remove(placeholder);
        }
        tabs.add(Math.min(closedTab.position, tabs.size()), closedTab.tab);
        if (select) {
            selected = closedTab.tab.id;
            activate(closedTab.tab, true);
        } else listener.changed(true);
        return true;
    }

    void closeAll() {
        String owner = previews.project();
        restore(BrowserState.blank());
        previews.clearProject(owner);
        listener.changed(true);
    }

    void stopAll() {
        for (Tab tab : tabs)
            if (tab.view != null) {
                tab.finishDisplayTransition();
                tab.view.stopLoading();
                tab.loading = false;
                tab.progress = 100;
            }
        listener.changed(false);
    }

    void pause() {
        captureActivePreview();
        paused = true;
        for (Tab tab : tabs) if (tab.view != null) tab.view.onPause();
        CookieManager.getInstance().flush();
    }

    void resume() {
        paused = false;
        Tab tab = active();
        if (tab != null && tab.view != null) {
            tab.view.onResume();
            previews.request(tab);
        }
    }

    void trim(boolean memoryPressure) {
        while (tabs.stream().filter(t -> t.view != null).count()
                > (memoryPressure ? 1 : MAX_LIVE)) {
            Set<String> openers = new HashSet<>();
            for (Tab t : tabs) if (t.view != null && !t.opener.isEmpty()) openers.add(t.opener);
            Tab victim =
                    tabs.stream()
                            .filter(
                                    t ->
                                            t.view != null
                                                    && !t.id.equals(selected)
                                                    && (memoryPressure || !openers.contains(t.id)))
                            .min(Comparator.comparingLong(t -> t.used))
                            .orElse(null);
            if (victim == null) break;
            if (!memoryPressure || victim.preview == null) previews.capture(victim);
            Bundle state = new Bundle();
            victim.view.saveState(state);
            victim.history = state;
            destroy(victim);
        }
        if (memoryPressure)
            for (Tab tab : tabs)
                if (tab != active()) {
                    tab.preview = null;
                    tab.previewUrl = "";
                }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void ensureView(Tab tab) {
        if (tab.view != null || closed) return;
        WebView view = new WebView(context);
        tab.view = view;
        tab.loaded = false;
        tab.visualReady = false;
        tab.previewEligible = false;
        String consoleProject = listener.consoleProject();
        tab.frames =
                new BrowserFrames(
                        view,
                        () ->
                                !closed
                                        && tab.view == view
                                        && consoleProject.equals(listener.consoleProject()));
        tab.console =
                new BrowserConsolePage(
                        view,
                        tab.frames,
                        consoleStore,
                        consoleProject,
                        tab.id,
                        () ->
                                !closed
                                        && owner(view) == tab
                                        && active() == tab
                                        && tab.view == view
                                        && tab.hasPage
                                        && tab.loaded
                                        && !tab.loading
                                        && !tab.failed
                                        && consoleProject.equals(listener.consoleProject()));
        view.setSaveFromParentEnabled(false);
        view.setId(tab.id.equals(selected) ? R.id.webview : View.NO_ID);
        view.setVisibility(tab.id.equals(selected) ? View.VISIBLE : View.INVISIBLE);
        WebSettings settings = view.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        BrowserPreferences prefs = new BrowserPreferences(context);
        tab.displayMode = new BrowserDisplayMode(view);
        tab.displayMode.apply(tab.desktop, prefs.userAgent());
        settings.setCacheMode(
                prefs.disableCache() ? WebSettings.LOAD_NO_CACHE : WebSettings.LOAD_DEFAULT);
        settings.setSupportMultipleWindows(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, false);
        new BrowserWebViewClient(this, tab, listener, previews, consoleStore, consoleProject)
                .attach();
        view.setOnLongClickListener(
                source -> {
                    WebView.HitTestResult hit = view.getHitTestResult();
                    if (hit == null) return false;
                    int type = hit.getType();
                    if (type != WebView.HitTestResult.SRC_ANCHOR_TYPE
                            && type != WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
                            && type != WebView.HitTestResult.IMAGE_TYPE) return false;
                    long revision = tab.documentRevision;
                    String extra = hit.getExtra();
                    Message message =
                            Message.obtain(
                                    new Handler(Looper.getMainLooper()) {
                                        @Override
                                        public void handleMessage(Message msg) {
                                            if (owner(view) != tab
                                                    || active() != tab
                                                    || tab.documentRevision != revision) return;
                                            String link = msg.getData().getString("url", "");
                                            String image = msg.getData().getString("src", "");
                                            String text = msg.getData().getString("title", "");
                                            if (type == WebView.HitTestResult.IMAGE_TYPE) link = "";
                                            if (link.isBlank()
                                                    && type
                                                            == WebView.HitTestResult
                                                                    .SRC_ANCHOR_TYPE) link = extra;
                                            if (image.isBlank()
                                                    && (type == WebView.HitTestResult.IMAGE_TYPE
                                                            || type
                                                                    == WebView.HitTestResult
                                                                            .SRC_IMAGE_ANCHOR_TYPE))
                                                image = extra;
                                            showContextMenu(tab, view, revision, link, text, image);
                                        }
                                    });
                    view.requestFocusNodeHref(message);
                    return true;
                });
        host.addView(view, new FrameLayout.LayoutParams(-1, -1));
        if (paused || !tab.id.equals(selected)) view.onPause();
    }

    private void showContextMenu(
            Tab tab, WebView view, long revision, String link, String text, String image) {
        String linkUrl = link == null ? "" : link, imageUrl = image == null ? "" : image;
        boolean hasLink = valid(linkUrl), hasImage = valid(imageUrl);
        if (!hasLink && !hasImage) return;
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        java.util.function.BiConsumer<Integer, Runnable> add =
                (label, action) -> {
                    labels.add(context.getString(label));
                    actions.add(action);
                };
        if (hasLink) {
            add.accept(R.string.tabs_open_new, () -> newTab(linkUrl, true, tab.id));
            add.accept(R.string.tabs_open_background, () -> newTab(linkUrl, false, tab.id));
            add.accept(R.string.tabs_copy_link, () -> copyText("Link", linkUrl));
            if (text != null && !text.isBlank())
                add.accept(R.string.tabs_copy_link_text, () -> copyText("Link text", text));
        } else if (hasImage)
            add.accept(R.string.tabs_copy_link, () -> copyText("Image address", imageUrl));
        if (hasImage) {
            add.accept(R.string.tabs_open_image, () -> newTab(imageUrl, true, tab.id));
            add.accept(
                    R.string.tabs_copy_image,
                    () ->
                            BrowserImageClipboard.copy(
                                    context,
                                    imageUrl,
                                    view.getSettings().getUserAgentString(),
                                    CookieManager.getInstance().getCookie(imageUrl),
                                    tab.url,
                                    listener::message));
            add.accept(
                    R.string.tabs_save_image,
                    () -> {
                        if (listener.canLoad())
                            listener.download(
                                    new DownloadController.Info(
                                            imageUrl,
                                            view.getSettings().getUserAgentString(),
                                            "",
                                            "image/*",
                                            -1,
                                            CookieManager.getInstance().getCookie(imageUrl),
                                            tab.navigationAt));
                    });
            add.accept(R.string.tabs_copy_image_address, () -> copyText("Image address", imageUrl));
        }
        var title = new com.google.android.material.textview.MaterialTextView(context);
        title.setTextAppearance(R.style.TextAppearance_Gingersnap_TitleLarge_Emphasized);
        title.setTextSize(20);
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        title.setTextColor(
                com.google.android.material.color.MaterialColors.getColor(
                        title, com.google.android.material.R.attr.colorOnSurface));
        title.setText(hasLink ? linkUrl : imageUrl);
        title.setMaxLines(2);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setTextDirection(View.TEXT_DIRECTION_LTR);
        float density = context.getResources().getDisplayMetrics().density;
        title.setPadding(
                Math.round(24 * density),
                Math.round(24 * density),
                Math.round(24 * density),
                Math.round(12 * density));
        androidx.core.view.ViewCompat.setAccessibilityHeading(title, true);
        new MaterialAlertDialogBuilder(context)
                .setCustomTitle(title)
                .setItems(
                        labels.toArray(new String[0]),
                        (dialog, which) -> {
                            if (owner(view) == tab
                                    && active() == tab
                                    && tab.documentRevision == revision) actions.get(which).run();
                        })
                .show();
    }

    private void copyText(String label, String value) {
        context.getSystemService(ClipboardManager.class)
                .setPrimaryClip(ClipData.newPlainText(label, value));
        if (Build.VERSION.SDK_INT < 33) listener.message("Copied to clipboard");
    }

    void rendererGone(Tab tab) {
        destroy(tab);
        listener.changed(true);
        listener.message(context.getString(R.string.tabs_renderer_stopped));
    }

    private void destroy(Tab tab) {
        WebView view = tab.view;
        if (view == null) return;
        tab.finishFileChoice(null);
        previews.cancel(tab);
        if (tab.console != null) {
            tab.console.dispose();
            tab.console = null;
        }
        if (tab.frames != null) {
            tab.frames.dispose();
            tab.frames = null;
        }
        tab.pendingDisplayMode = false;
        tab.view = null;
        tab.displayMode = null;
        tab.cachePrepared = false;
        tab.loaded = false;
        tab.loading = false;
        tab.progress = 100;
        view.setDownloadListener(null);
        view.stopLoading();
        view.setOnLongClickListener(null);
        view.setWebChromeClient(null);
        view.setWebViewClient(new WebViewClient());
        host.removeView(view);
        view.destroy();
    }

    private void destroyViews() {
        for (Tab tab : tabs) destroy(tab);
    }

    void destroy() {
        captureActivePreview();
        closed = true;
        destroyViews();
        tabs.clear();
    }
}

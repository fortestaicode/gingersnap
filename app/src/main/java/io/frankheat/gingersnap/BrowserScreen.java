package io.frankheat.gingersnap;

import android.net.Uri;
import android.view.View;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.widget.LinearLayout;
import androidx.appcompat.app.AppCompatActivity;

/** Composes the browser controls and keeps them synchronized with the active tab. */
final class BrowserScreen
        implements BrowserAddressController.Actions, BrowserHub.Actions, BrowserTabs.Listener {
    interface Host {
        boolean visible();

        void releaseFocus();

        void layoutChanged();

        void saveDraft();

        void toggleInterception();

        void openIntercept();

        void saveDownload(DownloadStore.Item item);

        void message(String text);

        void tlsError();
    }

    private final AppCompatActivity activity;
    private final Session session;
    private final ProjectWorkspaceController workspace;
    private final BrowserProxyRoute route;
    private final Host host;
    private final BrowserPreferences preferences;
    private final BrowserLibrary library;
    private final BrowserPage page;
    private final BrowserFileChooser fileChooser;
    private final BrowserToolbar toolbar;
    final LinearLayout root;
    final BrowserTabs tabs;
    final BrowserFindBar find;
    final BrowserAddressController addressBar;
    final BrowserTabsOverview overview;
    final BrowserHub hub;

    BrowserScreen(
            AppCompatActivity activity,
            ScreenWidgets widgets,
            Session session,
            ProjectWorkspaceController workspace,
            BrowserProxyRoute route,
            Host host) {
        this.activity = activity;
        this.session = session;
        this.workspace = workspace;
        this.route = route;
        this.host = host;
        preferences = new BrowserPreferences(activity);
        library = BrowserLibrary.get(activity);
        root = widgets.column(0);
        page = new BrowserPage(activity, widgets, this, this::refreshAllowed);
        tabs = page.tabs;
        fileChooser =
                new BrowserFileChooser(
                        activity,
                        tab ->
                                tabs.active() == tab
                                        && host.visible()
                                        && canLoad()
                                        && !session.changingProject
                                        && !activity.isFinishing(),
                        host::message);
        addressBar = new BrowserAddressController(activity, library, preferences, this, page);
        toolbar =
                new BrowserToolbar(
                        activity,
                        widgets,
                        addressBar.row,
                        () -> {
                            if (tabs.newTab("", true) != null) addressBar.focus();
                        },
                        this::overview,
                        host::toggleInterception,
                        host::openIntercept,
                        this::showMenu);
        find = new BrowserFindBar(activity, this::findVisibilityChanged);
        root.addView(addressBar.row);
        root.addView(page.progress);
        root.addView(toolbar.pendingBanner);
        root.addView(addressBar.suggestionsView(), new LinearLayout.LayoutParams(-1, 0, 1));
        root.addView(page.viewport);
        root.addView(find, new LinearLayout.LayoutParams(-1, -2));
        overview =
                new BrowserTabsOverview(
                        activity,
                        session,
                        tabs,
                        workspace::owner,
                        workspace::version,
                        addressBar::focus);
        hub = new BrowserHub(activity, preferences, library, this);
    }

    private boolean refreshAllowed() {
        return host.visible() && !addressBar.searching() && !find.active();
    }

    private void findVisibilityChanged() {
        host.layoutChanged();
        addressBar.row.setVisibility(find.active() ? View.GONE : View.VISIBLE);
    }

    void updateVisibility() {
        addressBar.renderControls();
        toolbar.setSearching(addressBar.searching());
        page.updateVisibility(addressBar.searching(), host.visible(), find.active());
    }

    void renderInterception(boolean enabled, int count) {
        toolbar.renderInterception(enabled, count, addressBar.searching());
    }

    void reset() {
        page.reset();
    }

    void cancelGestures() {
        page.cancelGestures();
    }

    @Override
    public void renderBrowser() {
        var tab = tabs.active();
        if (tab == null) return;
        find.sync(tab);
        hub.updateMenu();
        addressBar.sync(tab);
        page.render(tab, addressBar.searching());
        toolbar.renderTabs(tabs.tabs().size());
        overview.refresh();
        host.layoutChanged();
    }

    private void showMenu() {
        addressBar.cancel();
        long version = session.projectVersion();
        root.post(
                () -> {
                    if (!activity.isDestroyed()
                            && host.visible()
                            && !session.projectId().isEmpty()
                            && workspace.version() == version
                            && session.projectVersion() == version)
                        hub.show(BrowserHub.Screen.MENU);
                });
    }

    @Override
    public void overview() {
        addressBar.cancel();
        overview.show();
    }

    @Override
    public boolean canBrowse() {
        return route.canBrowse();
    }

    @Override
    public void navigate(String url) {
        tabs.navigate(url);
    }

    @Override
    public void releaseFocus() {
        host.releaseFocus();
    }

    @Override
    public void closeFind() {
        find.close();
    }

    @Override
    public void changed() {
        host.layoutChanged();
    }

    @Override
    public void saveDraft() {
        host.saveDraft();
    }

    @Override
    public void error(String value) {
        message(value);
    }

    @Override
    public void findInPage() {
        addressBar.cancel();
        find.open(tabs.active());
    }

    @Override
    public BrowserConsolePage console() {
        return tabs.console();
    }

    @Override
    public BrowserPageStorage storage() {
        BrowserTabs.Tab tab = tabs.active();
        if (tab == null
                || tab.view == null
                || !tab.loaded
                || tab.loading
                || tab.failed
                || !tab.hasPage) return null;
        WebView source = tab.view;
        String url = source.getUrl();
        long revision = tab.documentRevision;
        try {
            return new BrowserPageStorage(
                    source,
                    url,
                    () ->
                            !activity.isDestroyed()
                                    && tabs.active() == tab
                                    && tab.view == source
                                    && !tab.loading
                                    && !tab.failed
                                    && tab.documentRevision == revision,
                    tab.frames);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    @Override
    public BrowserHub.Page page() {
        BrowserTabs.Tab tab = tabs.active();
        boolean running = route.connectionReady();
        return new BrowserHub.Page(
                tab.url,
                tab.title,
                tab.view != null && tab.view.canGoBack(),
                tab.view != null && tab.view.canGoForward(),
                tab.loading || tab.pendingDisplayMode,
                tab.hasPage,
                running,
                tab.desktop);
    }

    @Override
    public void back() {
        if (canBrowse()) tabs.back();
    }

    @Override
    public void forward() {
        if (canBrowse()) tabs.forward();
    }

    @Override
    public void reload() {
        if (canBrowse()) {
            if (tabs.active().loading || tabs.active().pendingDisplayMode) tabs.stop();
            else tabs.reload();
        }
    }

    @Override
    public void open(String url) {
        addressBar.text(url);
        addressBar.submit();
    }

    @Override
    public void desktopSiteChanged(boolean desktop) {
        tabs.setDesktop(desktop);
    }

    @Override
    public void userAgentChanged() {
        tabs.applyPreferences();
    }

    @Override
    public void cacheModeChanged() {
        tabs.applyCachePreferences();
    }

    @Override
    public void message(String text) {
        host.message(text);
    }

    @Override
    public void saveDownload(DownloadStore.Item item) {
        host.saveDownload(item);
    }

    @Override
    public java.util.concurrent.CompletableFuture<Void> clearWebData(
            boolean history, boolean cookies, boolean cache) {
        return tabs.clearBrowsingData(history, cookies, cache);
    }

    @Override
    public BrowserConsoleStore consoleStore() {
        return session.console;
    }

    @Override
    public String consoleProject() {
        return session.projectId();
    }

    @Override
    public boolean canLoad() {
        return route.connectionReady() && workspace.current();
    }

    @Override
    public void changed(boolean save) {
        renderBrowser();
        if (save) host.saveDraft();
    }

    @Override
    public boolean chooseFiles(
            BrowserTabs.Tab tab,
            ValueCallback<Uri[]> callback,
            WebChromeClient.FileChooserParams params) {
        return fileChooser.show(tab, callback, params);
    }

    @Override
    public void download(DownloadController.Info info) {
        try {
            DownloadController.get(activity).start(info);
            message("Download started · Browser menu → Downloads");
        } catch (Exception e) {
            message(e.getMessage());
        }
    }

    @Override
    public void favicon(String url, android.graphics.Bitmap icon) {
        if (!preferences.saveHistory()) return;
        library.favicon(url, icon)
                .thenRun(
                        () ->
                                activity.runOnUiThread(
                                        () -> {
                                            if (!activity.isDestroyed() && hub != null)
                                                hub.libraryChanged();
                                        }));
    }

    @Override
    public void visited(String url, String title) {
        if (!preferences.saveHistory()) return;
        library.visit(url, title)
                .exceptionally(
                        error -> {
                            activity.runOnUiThread(
                                    () -> {
                                        if (!activity.isDestroyed())
                                            message(
                                                    activity.getString(
                                                            R.string.browser_library_error));
                                    });
                            return null;
                        });
    }

    @Override
    public void tlsError() {
        host.tlsError();
    }
}

package io.frankheat.gingersnap;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textview.MaterialTextView;
import java.util.function.BooleanSupplier;

/** Presents the active browser tab and owns the gestures and loading indicators for its viewport. */
final class BrowserPage implements BrowserAddressGestures.Listener {
    final BrowserTabs tabs;
    final FrameLayout viewport;
    final LinearProgressIndicator progress;
    private final BrowserRefreshLayout refresh;
    private final BrowserTabTransition transition;
    private final ScrollView welcomeOverlay;
    private final MaterialTextView welcomeTitle, restoreNotice;
    private final BooleanSupplier refreshAllowed;
    private final BrowserTabs.Listener tabListener;
    private BrowserTabs.Tab displayedTab;
    private boolean reloading;

    BrowserPage(
            Context context,
            ScreenWidgets widgets,
            BrowserTabs.Listener tabListener,
            BooleanSupplier refreshAllowed) {
        this.tabListener = tabListener;
        this.refreshAllowed = refreshAllowed;
        progress = new LinearProgressIndicator(context);
        progress.setMax(100);
        progress.setLayoutParams(new LinearLayout.LayoutParams(-1, widgets.dp(3)));
        progress.setVisibility(View.INVISIBLE);

        viewport = new FrameLayout(context);
        viewport.setLayoutParams(new LinearLayout.LayoutParams(-1, 0, 1));
        FrameLayout page = new FrameLayout(context);
        page.setId(R.id.browser_swipe_page);
        viewport.addView(page, new FrameLayout.LayoutParams(-1, -1));

        refresh = new BrowserRefreshLayout(context);
        refresh.setId(R.id.browser_refresh);
        refresh.setColorSchemeColors(widgets.color(androidx.appcompat.R.attr.colorPrimary));
        refresh.setProgressBackgroundColorSchemeColor(
                widgets.color(com.google.android.material.R.attr.colorSurfaceContainerHigh));
        refresh.setDistanceToTriggerSync(widgets.dp(80));
        FrameLayout webHost = new FrameLayout(context);
        refresh.addView(webHost, new FrameLayout.LayoutParams(-1, -1));
        page.addView(refresh, new FrameLayout.LayoutParams(-1, -1));

        tabs = new BrowserTabs(context, webHost, tabListener);
        refresh.setOnChildScrollUpCallback(
                (parent, child) ->
                        !canRefresh(displayedTab) || displayedTab.view.canScrollVertically(-1));
        refresh.setOnRefreshListener(
                () -> {
                    if (!canRefresh(displayedTab)) {
                        clearRefresh();
                        return;
                    }
                    reloading = true;
                    tabs.reload();
                });

        var welcome = widgets.card();
        LinearLayout intro = widgets.column(24);
        restoreNotice = widgets.text(context.getString(R.string.tabs_restore_hint), 14, true);
        restoreNotice.setVisibility(View.GONE);
        intro.addView(restoreNotice);
        widgets.gap(intro, 12);
        welcomeTitle = widgets.text(context.getString(R.string.tabs_new), 28, true);
        intro.addView(welcomeTitle);
        widgets.gap(intro, 12);
        intro.addView(widgets.text(context.getString(R.string.browser_empty_hint), 16, false));
        int surface = widgets.color(com.google.android.material.R.attr.colorSurface);
        welcome.setStrokeWidth(0);
        welcome.setCardBackgroundColor(surface);
        welcome.addView(intro);
        welcomeOverlay = new ScrollView(context);
        welcomeOverlay.setFillViewport(true);
        welcomeOverlay.setBackgroundColor(surface);
        LinearLayout welcomeContent = widgets.column(20);
        welcomeContent.setGravity(Gravity.CENTER);
        welcomeContent.addView(welcome, new LinearLayout.LayoutParams(-1, -2));
        AdaptiveLayout.readable(welcomeContent, welcome);
        welcomeOverlay.addView(welcomeContent, new ScrollView.LayoutParams(-1, -2));
        page.addView(welcomeOverlay, new FrameLayout.LayoutParams(-1, -1));
        transition = new BrowserTabTransition(viewport, page, tabs);
    }

    private boolean canRefresh(BrowserTabs.Tab tab) {
        return tab != null
                && tab == tabs.active()
                && tab.hasPage
                && tab.loaded
                && !tab.loading
                && tab.view != null
                && refreshAllowed.getAsBoolean()
                && tabListener.canLoad();
    }

    void render(BrowserTabs.Tab tab, boolean searching) {
        transition.sync();
        // The refresh listener fires after the swipe animation. Cancel an outstanding swipe
        // when its tab is replaced, including replacement by a tab with the same saved ID.
        if (displayedTab != tab || (reloading ? !tab.loading : tab.loading)) clearRefresh();
        displayedTab = tab;
        updateProgressVisibility(searching);
        progress.setProgressCompat(tab.progress, true);
        welcomeTitle.setText(tab.hasPage ? R.string.browser_ready : R.string.tabs_new);
        welcomeOverlay.setVisibility(!tab.hasPage || !tab.loaded ? View.VISIBLE : View.GONE);
        restoreNotice.setVisibility(tab.hasPage && !tab.loaded ? View.VISIBLE : View.GONE);
    }

    void updateVisibility(boolean searching, boolean browserSelected, boolean finding) {
        viewport.setVisibility(searching ? View.GONE : View.VISIBLE);
        updateProgressVisibility(searching);
        if (searching || !browserSelected) cancelGestures();
        else if (finding && !reloading) clearRefresh();
    }

    private void updateProgressVisibility(boolean searching) {
        boolean loading =
                displayedTab != null && (displayedTab.loading || displayedTab.pendingDisplayMode);
        progress.setVisibility(searching ? View.GONE : loading ? View.VISIBLE : View.INVISIBLE);
    }

    private void clearRefresh() {
        refresh.setRefreshing(false);
        reloading = false;
    }

    void reset() {
        displayedTab = null;
        clearRefresh();
        transition.cancel();
    }

    void cancelGestures() {
        transition.cancel();
        if (!reloading) clearRefresh();
    }

    @Override
    public void drag(float distance) {
        transition.drag(distance);
    }

    @Override
    public void release(boolean commit) {
        transition.release(commit);
    }

    @Override
    public boolean settling() {
        return transition.settling();
    }
}

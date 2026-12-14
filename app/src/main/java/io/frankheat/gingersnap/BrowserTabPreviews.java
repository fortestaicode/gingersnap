package io.frankheat.gingersnap;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.view.View;
import android.webkit.WebView;
import java.util.List;
import java.util.function.BooleanSupplier;
import io.frankheat.gingersnap.BrowserTabs.Tab;

/** Captures WebView frames on the UI thread. BrowserPreviewStore owns disk and memory caching. */
final class BrowserTabPreviews {
    private final BrowserTabs tabs;
    private final BrowserPreviewStore store;
    private final BooleanSupplier canCapture;
    private final Runnable changed;
    private String project = "";

    BrowserTabPreviews(
            BrowserTabs tabs,
            BrowserPreviewStore store,
            BooleanSupplier canCapture,
            Runnable changed) {
        this.tabs = tabs;
        this.store = store;
        this.canCapture = canCapture;
        this.changed = changed;
    }

    void setProject(String project) {
        this.project = project;
    }

    String project() {
        return project;
    }

    void clearProject(String owner) {
        store.clearProject(owner);
    }

    void clearAll(List<Tab> openTabs) {
        store.clearAll();
        for (Tab tab : openTabs) {
            cancel(tab);
            tab.preview = null;
            tab.previewUrl = "";
        }
    }

    void remove(Tab tab) {
        store.remove(project, tab.id);
    }

    void navigation(Tab tab) {
        cancel(tab);
        tab.visualReady = false;
        tab.previewEligible = false;
        if (!tab.previewUrl.equals(tab.url)) {
            tab.preview = null;
            tab.previewUrl = "";
            load(tab);
        }
    }

    void load(Tab tab) {
        if (!tab.hasPage) return;
        String owner = project, url = tab.url;
        store.load(
                owner,
                tab.id,
                url,
                bitmap -> {
                    if (project.equals(owner)
                            && tabs.find(tab.id) == tab
                            && tab.url.equals(url)
                            && tab.preview == null
                            && bitmap != null) {
                        tab.preview = bitmap;
                        tab.previewUrl = url;
                        changed.run();
                    }
                });
    }

    void capture(Tab tab) {
        if (tab == null
                || tab.pendingDisplayMode
                || !tab.hasPage
                || !tab.loaded
                || !tab.visualReady
                || tab.view == null
                || tab.view.getWidth() == 0
                || tab.view.getHeight() == 0) return;
        int height =
                Math.max(
                        1,
                        Math.min(
                                BrowserPreviewStore.MAX_HEIGHT,
                                Math.round(
                                        BrowserPreviewStore.WIDTH
                                                * tab.view.getHeight()
                                                / (float) tab.view.getWidth())));
        Bitmap bitmap =
                Bitmap.createBitmap(BrowserPreviewStore.WIDTH, height, Bitmap.Config.RGB_565);
        Canvas canvas = new Canvas(bitmap);
        canvas.drawColor(Color.WHITE);
        float scale = bitmap.getWidth() / (float) tab.view.getWidth();
        canvas.scale(scale, scale);
        tab.view.draw(canvas);
        tab.preview = bitmap;
        tab.previewUrl = tab.url;
        store.save(project, tab.id, tab.url, bitmap);
    }

    void cancel(Tab tab) {
        tab.previewToken++;
        tab.capturePending = false;
        if (tab.view != null) {
            if (tab.previewBorrowed) {
                tab.view.setFocusable(tab.previewFocusable);
                tab.view.setFocusableInTouchMode(tab.previewTouchFocusable);
                tab.previewBorrowed = false;
            }
            tab.view.getSettings().setOffscreenPreRaster(false);
            if (tabs.active() != tab) {
                tab.view.setVisibility(View.INVISIBLE);
                tab.view.onPause();
            }
        }
    }

    void request(Tab tab) {
        request(tab, 0);
    }

    private void request(Tab tab, int attempt) {
        if (tab == null
                || !canCapture.getAsBoolean()
                || !tab.hasPage
                || !tab.loaded
                || !tab.previewEligible
                || tab.failed
                || tab.view == null
                || tab.capturePending) return;
        WebView source = tab.view;
        long token = ++tab.previewToken, revision = tab.documentRevision;
        String owner = project, url = tab.url;
        tab.capturePending = true;
        if (source.getWidth() == 0 || source.getHeight() == 0) {
            source.postDelayed(
                    () -> {
                        if (tab.view != source || token != tab.previewToken) return;
                        tab.capturePending = false;
                        if (attempt < 5) request(tab, attempt + 1);
                    },
                    50);
            return;
        }
        if (tabs.active() != tab) {
            tab.previewBorrowed = true;
            tab.previewFocusable = source.isFocusable();
            tab.previewTouchFocusable = source.isFocusableInTouchMode();
            source.setFocusable(false);
            source.setFocusableInTouchMode(false);
            source.onResume();
            source.getSettings().setOffscreenPreRaster(true);
            source.setVisibility(View.VISIBLE);
            Tab selected = tabs.active();
            if (selected != null && selected.view != null) selected.view.bringToFront();
        }
        source.postDelayed(
                () -> {
                    if (tab.view == source && token == tab.previewToken && tab.capturePending)
                        cancel(tab);
                },
                2000);
        source.postVisualStateCallback(
                token,
                new WebView.VisualStateCallback() {
                    @Override
                    public void onComplete(long requestId) {
                        if (tab.view != source
                                || token != tab.previewToken
                                || tab.documentRevision != revision
                                || !project.equals(owner)
                                || !tab.url.equals(url)) return;
                        tab.visualReady = true;
                        source.postOnAnimation(
                                () -> {
                                    if (tab.view != source || token != tab.previewToken) return;
                                    capture(tab);
                                    cancel(tab);
                                    changed.run();
                                });
                    }
                });
    }
}

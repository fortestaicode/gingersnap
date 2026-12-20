package io.frankheat.gingersnap;

import android.content.*;
import android.content.res.ColorStateList;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.*;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.bottomsheet.*;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.*;
import com.google.android.material.textview.MaterialTextView;
import java.text.DateFormat;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** Browser-only navigation surface. Storage, settings and WebView actions stay independent. */
final class BrowserHub {
    enum Screen {
        MENU,
        HISTORY,
        BOOKMARKS,
        DOWNLOADS,
        SETTINGS,
        STORAGE,
        CONSOLE
    }

    record Page(
            String url,
            String title,
            boolean back,
            boolean forward,
            boolean loading,
            boolean hasPage,
            boolean running,
            boolean desktop) {}

    interface Actions {
        Page page();

        void back();

        void forward();

        void reload();

        void open(String url);

        default void findInPage() {}

        default void desktopSiteChanged(boolean desktop) {}

        default BrowserPageStorage storage() {
            return null;
        }

        default BrowserConsolePage console() {
            return null;
        }

        default void saveDownload(DownloadStore.Item item) {}

        void userAgentChanged();

        default void cacheModeChanged() {}

        CompletableFuture<Void> clearWebData(boolean history, boolean cookies, boolean cache);

        void message(String text);
    }

    private final AppCompatActivity activity;
    private final BrowserPreferences prefs;
    private final BrowserLibrary library;
    private final Actions actions;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Runnable pendingSearch;
    private BrowserStorageView storageView;
    private BrowserConsoleView consoleView;
    private androidx.appcompat.app.AppCompatDialog dialog;
    private LinearLayout root;
    private Screen screen;
    private long generation, queryGeneration;
    private MenuTile back, forward, reload;
    private MaterialButton bookmark, findInPage, more;
    private MaterialTextView count, empty;
    private com.google.android.material.materialswitch.MaterialSwitch desktopSite;
    private TextInputEditText search;
    private LibraryAdapter adapter;
    private int limit = 100;

    BrowserHub(
            AppCompatActivity activity,
            BrowserPreferences prefs,
            BrowserLibrary library,
            Actions actions) {
        this.activity = activity;
        this.prefs = prefs;
        this.library = library;
        this.actions = actions;
    }

    private void releaseScreen() {
        generation++;
        if (pendingSearch != null) handler.removeCallbacks(pendingSearch);
        pendingSearch = null;
        if (adapter != null) adapter.selectionBack.remove();
        adapter = null;
        search = null;
        count = empty = null;
        bookmark = findInPage = more = null;
        back = forward = reload = null;
        desktopSite = null;
        root = null;
        if (consoleView != null) {
            consoleView.dispose();
            consoleView = null;
        }
        if (storageView != null) {
            storageView.dispose();
            storageView = null;
        }
    }

    String consoleTab() {
        return dialog != null && screen == Screen.CONSOLE && consoleView != null
                ? consoleView.tab()
                : "";
    }

    void dismiss() {
        if (dialog == null) return;
        android.app.Dialog closing = dialog;
        dialog = null;
        releaseScreen();
        closing.dismiss();
    }

    void show(Screen target) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        boolean fullscreen = target != Screen.MENU;
        if (dialog != null && fullscreen == (dialog instanceof BottomSheetDialog)) dismiss();
        else releaseScreen();
        screen = target;
        if (dialog == null) {
            dialog =
                    fullscreen
                            ? new androidx.appcompat.app.AppCompatDialog(
                                    activity, R.style.Theme_Gingersnap_Fullscreen)
                            : new BottomSheetDialog(activity);
            android.app.Dialog opened = dialog;
            opened.setOnDismissListener(
                    d -> {
                        if (dialog == opened) {
                            releaseScreen();
                            dialog = null;
                        }
                    });
        }
        root = column(0);
        root.setId(R.id.browser_hub);
        root.setFocusableInTouchMode(true);
        if (target == Screen.MENU) {
            BottomSheetDragHandleView handle = new BottomSheetDragHandleView(activity);
            handle.setId(R.id.browser_menu_handle);
            LinearLayout.LayoutParams handleParams = new LinearLayout.LayoutParams(dp(48), dp(40));
            handleParams.gravity = Gravity.CENTER_HORIZONTAL;
            root.addView(handle, handleParams);
        } else {
            MaterialToolbar heading = new MaterialToolbar(activity);
            heading.setTitle(title(target));
            heading.setNavigationIcon(R.drawable.ic_back);
            heading.setNavigationIconTint(color(com.google.android.material.R.attr.colorOnSurface));
            heading.setNavigationContentDescription(R.string.ui_back);
            heading.setNavigationOnClickListener(
                    v -> {
                        if (target == Screen.HISTORY && adapter != null && adapter.clearSelection())
                            return;
                        if (target == Screen.DOWNLOADS
                                && Session.get(activity).projectId().isEmpty()) dismiss();
                        else show(Screen.MENU);
                    });
            if (target == Screen.HISTORY) {
                MenuItem clear =
                        heading.getMenu()
                                .add(
                                        0,
                                        R.id.browser_history_clear,
                                        0,
                                        R.string.browser_clear_history);
                clear.setIcon(R.drawable.ic_delete);
                clear.setContentDescription(s(R.string.browser_clear_history));
                clear.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
                clear.getIcon()
                        .mutate()
                        .setTint(color(com.google.android.material.R.attr.colorOnSurface));
                heading.setOnMenuItemClickListener(
                        item -> {
                            if (adapter != null) adapter.confirmRemoval();
                            return true;
                        });
            }
            if (target == Screen.HISTORY || target == Screen.BOOKMARKS)
                adapter = new LibraryAdapter(heading);
            root.addView(heading, new LinearLayout.LayoutParams(-1, dp(56)));
            if (target != Screen.CONSOLE) AdaptiveLayout.readable(root, heading);
        }
        if (target == Screen.MENU) buildMenu();
        else if (target == Screen.HISTORY || target == Screen.BOOKMARKS) buildLibrary();
        else if (target == Screen.SETTINGS) buildSettings();
        else if (target == Screen.CONSOLE) {
            consoleView = new BrowserConsoleView(activity, actions.console());
            root.addView(consoleView, new LinearLayout.LayoutParams(-1, 0, 1));
        } else if (target == Screen.STORAGE) {
            storageView = new BrowserStorageView(activity, actions.storage());
            root.addView(storageView, new LinearLayout.LayoutParams(-1, 0, 1));
        } else buildDownloads();
        if (fullscreen) {
            root.setBackgroundColor(color(com.google.android.material.R.attr.colorSurface));
            WindowInsetsLayout.install(dialog.getWindow(), root);
        }
        dialog.setContentView(root);
        if (dialog instanceof BottomSheetDialog sheet) {
            dialog.show();
            sheet.getBehavior().setDraggable(true);
            sheet.getBehavior().setHideable(true);
            sheet.getBehavior().setSkipCollapsed(true);
            sheet.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED);
        } else {
            root.setLayoutParams(new android.widget.FrameLayout.LayoutParams(-1, -1));
            dialog.setCanceledOnTouchOutside(false);
            dialog.show();
            Window window = dialog.getWindow();
            if (window != null) {
                window.setLayout(-1, -1);
                window.setStatusBarColor(color(com.google.android.material.R.attr.colorSurface));
                window.setNavigationBarColor(
                        color(com.google.android.material.R.attr.colorSurface));
                boolean dark =
                        (activity.getResources().getConfiguration().uiMode
                                        & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
                var bars =
                        androidx.core.view.WindowCompat.getInsetsController(
                                window, window.getDecorView());
                bars.setAppearanceLightStatusBars(!dark);
                bars.setAppearanceLightNavigationBars(!dark);
                window.setBackgroundDrawable(
                        new android.graphics.drawable.ColorDrawable(
                                color(com.google.android.material.R.attr.colorSurface)));
            }
        }
        if (fullscreen) {
            View content = root;
            content.post(() -> androidx.core.view.ViewCompat.requestApplyInsets(content));
        }
        if (target == Screen.HISTORY || target == Screen.BOOKMARKS) loadLibrary();
    }

    private int title(Screen target) {
        return switch (target) {
            case MENU -> R.string.ui_browser;
            case HISTORY -> R.string.browser_history;
            case BOOKMARKS -> R.string.browser_bookmarks;
            case DOWNLOADS -> R.string.browser_downloads;
            case SETTINGS -> R.string.browser_settings;
            case STORAGE -> R.string.browser_storage;
            case CONSOLE -> R.string.browser_console;
        };
    }

    private void buildMenu() {
        LinearLayout content = column(12);
        content.setPadding(dp(16), 0, dp(16), dp(16));
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(content);
        root.addView(scroll);
        LinearLayout navigation = row();
        back =
                new MenuTile(
                        R.string.ui_back,
                        R.drawable.ic_back,
                        () -> {
                            dismiss();
                            actions.back();
                        });
        back.setId(R.id.browser_back);
        forward =
                new MenuTile(
                        R.string.ui_forward,
                        R.drawable.ic_forward,
                        () -> {
                            dismiss();
                            actions.forward();
                        });
        forward.setId(R.id.browser_forward);
        reload =
                new MenuTile(
                        R.string.ui_reload,
                        R.drawable.ic_refresh,
                        () -> {
                            dismiss();
                            actions.reload();
                        });
        reload.setId(R.id.browser_reload);
        for (MenuTile item : new MenuTile[] {back, forward, reload})
            navigation.addView(item, new LinearLayout.LayoutParams(0, dp(72), 1));
        content.addView(navigation);
        gap(content, 12);
        bookmark =
                button(
                        R.string.browser_bookmark_page,
                        R.drawable.ic_bookmark,
                        () -> editBookmark(actions.page()));
        bookmark.setId(R.id.browser_bookmark_page);
        findInPage =
                button(
                        R.string.browser_find_in_page,
                        R.drawable.ic_search,
                        () -> {
                            dismiss();
                            actions.findInPage();
                        });
        findInPage.setId(R.id.browser_find_menu);
        MaterialButton storage =
                button(R.string.browser_storage, R.drawable.ic_storage, () -> show(Screen.STORAGE));
        storage.setId(R.id.browser_storage_menu);
        storage.setEnabled(actions.storage() != null);
        MaterialButton console =
                button(R.string.browser_console, R.drawable.ic_console, () -> show(Screen.CONSOLE));
        console.setId(R.id.browser_console_menu);
        console.setEnabled(actions.page().hasPage && BrowserAddress.valid(actions.page().url));
        desktopSite = new com.google.android.material.materialswitch.MaterialSwitch(activity);
        desktopSite.setId(R.id.browser_desktop_site);
        desktopSite.setText(R.string.browser_desktop_site);
        desktopSite.setTypeface(findInPage.getTypeface());
        desktopSite.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, findInPage.getTextSize());
        desktopSite.setLetterSpacing(findInPage.getLetterSpacing());
        desktopSite.setMinHeight(dp(56));
        desktopSite.setPadding(dp(12), dp(4), dp(12), dp(4));
        var desktopIcon =
                androidx.appcompat.content.res.AppCompatResources.getDrawable(
                        activity, R.drawable.ic_desktop);
        desktopIcon.setBounds(0, 0, dp(24), dp(24));
        desktopSite.setCompoundDrawablesRelative(desktopIcon, null, null, null);
        desktopSite.setCompoundDrawablePadding(dp(16));
        androidx.core.widget.TextViewCompat.setCompoundDrawableTintList(
                desktopSite,
                ColorStateList.valueOf(color(com.google.android.material.R.attr.colorOnSurface)));
        desktopSite.setChecked(actions.page().desktop);
        desktopSite.setOnCheckedChangeListener(
                (button, checked) -> {
                    dismiss();
                    actions.desktopSiteChanged(checked);
                });
        menuRows(content, bookmark, findInPage, storage, console, desktopSite);
        gap(content, 12);
        LinearLayout shortcuts = row();
        content.addView(shortcuts);
        MenuTile history =
                new MenuTile(
                        R.string.browser_history_short,
                        R.drawable.ic_history,
                        () -> show(Screen.HISTORY));
        history.setContentDescription(s(R.string.browser_history));
        MenuTile bookmarks =
                new MenuTile(
                        R.string.browser_bookmarks,
                        R.drawable.ic_bookmark,
                        () -> show(Screen.BOOKMARKS));
        MenuTile downloads =
                new MenuTile(
                        R.string.browser_downloads,
                        R.drawable.ic_download,
                        () -> show(Screen.DOWNLOADS));
        MenuTile[] libraryButtons = {history, bookmarks, downloads};
        for (int i = 0; i < libraryButtons.length; i++) {
            MenuTile item = libraryButtons[i];
            boolean rtl =
                    activity.getResources().getConfiguration().getLayoutDirection()
                            == View.LAYOUT_DIRECTION_RTL;
            int left = (rtl ? i == libraryButtons.length - 1 : i == 0) ? 28 : 4,
                    right = (rtl ? i == 0 : i == libraryButtons.length - 1) ? 28 : 4;
            menuSurface(item, left, right, right, left);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(80), 1);
            if (i > 0) params.setMarginStart(dp(2));
            shortcuts.addView(item, params);
        }
        gap(content, 12);
        MaterialButton settings =
                button(
                        R.string.settings_title,
                        R.drawable.ic_settings,
                        () -> show(Screen.SETTINGS));
        settings.setContentDescription(s(R.string.browser_settings));
        menuRows(content, settings);
        updateMenu();
    }

    /** Separate icon and label views avoid compound-drawable offsets in icon-top buttons. */
    private final class MenuTile extends com.google.android.material.card.MaterialCardView {
        private final androidx.appcompat.widget.AppCompatImageView icon;
        private final MaterialTextView label;

        MenuTile(int title, int drawable, Runnable action) {
            super(activity);
            setCardElevation(0);
            setStrokeWidth(0);
            setRadius(dp(12));
            setCardBackgroundColor(android.graphics.Color.TRANSPARENT);
            setUseCompatPadding(false);
            setPreventCornerOverlap(false);
            setContentPadding(0, 0, 0, 0);
            setMinimumWidth(0);
            setClickable(true);
            setFocusable(true);
            setContentDescription(s(title));
            setOnClickListener(v -> action.run());
            LinearLayout contents = column(0);
            contents.setGravity(Gravity.CENTER);
            contents.setPadding(dp(4), dp(6), dp(4), dp(6));
            contents.setImportantForAccessibility(
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            addView(contents, new FrameLayout.LayoutParams(-1, -1));
            ColorStateList foreground =
                    new ColorStateList(
                            new int[][] {new int[] {-android.R.attr.state_enabled}, new int[] {}},
                            new int[] {
                                androidx.core.graphics.ColorUtils.setAlphaComponent(
                                        color(com.google.android.material.R.attr.colorOnSurface),
                                        97),
                                color(com.google.android.material.R.attr.colorOnSurface)
                            });
            icon = new androidx.appcompat.widget.AppCompatImageView(activity);
            icon.setImageResource(drawable);
            androidx.core.widget.ImageViewCompat.setImageTintList(icon, foreground);
            icon.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(24), dp(24));
            iconParams.gravity = Gravity.CENTER_HORIZONTAL;
            contents.addView(icon, iconParams);
            label = text(s(title), 12);
            label.setTextColor(foreground);
            label.setGravity(Gravity.CENTER);
            label.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
            label.setIncludeFontPadding(false);
            label.setMaxLines(1);
            label.setEllipsize(TextUtils.TruncateAt.END);
            label.setMinHeight(dp(20));
            LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(-1, -2);
            labelParams.topMargin = dp(6);
            contents.addView(label, labelParams);
        }

        void setText(int title) {
            label.setText(title);
            setContentDescription(s(title));
        }

        void setIconResource(int drawable) {
            icon.setImageResource(drawable);
        }

        @Override
        public void setEnabled(boolean enabled) {
            super.setEnabled(enabled);
            if (icon != null) icon.setEnabled(enabled);
            if (label != null) label.setEnabled(enabled);
        }
    }

    /** Each action owns its surface; only the outside corners form the larger group outline. */
    private void menuRows(LinearLayout parent, View... items) {
        for (int i = 0; i < items.length; i++) {
            View item = items[i];
            var surface = new com.google.android.material.card.MaterialCardView(activity);
            int top = i == 0 ? 28 : 4, bottom = i == items.length - 1 ? 28 : 4;
            menuSurface(surface, top, top, bottom, bottom);
            if (item instanceof MaterialButton button) {
                button.setInsetTop(0);
                button.setInsetBottom(0);
                button.setMinHeight(dp(56));
                button.setShapeAppearanceModel(surface.getShapeAppearanceModel());
            }
            surface.addView(item, new FrameLayout.LayoutParams(-1, -2));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
            if (i > 0) params.topMargin = dp(2);
            parent.addView(surface, params);
        }
    }

    private void menuSurface(
            com.google.android.material.card.MaterialCardView card,
            int topLeft,
            int topRight,
            int bottomRight,
            int bottomLeft) {
        card.setCardElevation(0);
        card.setStrokeWidth(0);
        card.setUseCompatPadding(false);
        card.setPreventCornerOverlap(false);
        card.setContentPadding(0, 0, 0, 0);
        card.setCardBackgroundColor(
                color(com.google.android.material.R.attr.colorSurfaceContainerLowest));
        card.setShapeAppearanceModel(
                card.getShapeAppearanceModel().toBuilder()
                        .setTopLeftCornerSize(dp(topLeft))
                        .setTopRightCornerSize(dp(topRight))
                        .setBottomRightCornerSize(dp(bottomRight))
                        .setBottomLeftCornerSize(dp(bottomLeft))
                        .build());
        card.setClipToOutline(true);
    }

    void updateMenu() {
        if (dialog != null && screen == Screen.CONSOLE && consoleView != null) {
            consoleView.pageChanged();
            return;
        }
        if (dialog == null || screen != Screen.MENU || back == null) return;
        Page page = actions.page();
        back.setEnabled(page.running && page.back);
        forward.setEnabled(page.running && page.forward);
        reload.setEnabled(page.running && page.hasPage);
        reload.setText(page.loading ? R.string.browser_stop_loading : R.string.ui_reload);
        reload.setIconResource(page.loading ? R.drawable.ic_close : R.drawable.ic_refresh);
        View storageAction = root.findViewById(R.id.browser_storage_menu);
        if (storageAction != null) storageAction.setEnabled(actions.storage() != null);
        bookmark.setEnabled(page.hasPage && BrowserAddress.valid(page.url));
        findInPage.setEnabled(page.hasPage);
        desktopSite.setEnabled(page.running && !page.loading);
    }

    private void buildLibrary() {
        limit = 100;
        LinearLayout content = column(16);
        root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
        AdaptiveLayout.readable(root, content);
        TextInputLayout box =
                new TextInputLayout(
                        activity, null, com.google.android.material.R.attr.textInputOutlinedStyle);
        box.setHint(
                s(
                        screen == Screen.HISTORY
                                ? R.string.browser_search_history
                                : R.string.browser_search_bookmarks));
        search = new TextInputEditText(box.getContext());
        search.setId(R.id.browser_library_search);
        search.setSingleLine(true);
        search.setTextSize(16);
        box.addView(search);
        content.addView(box);
        if (screen == Screen.HISTORY) {
            content.setPadding(0, dp(16), 0, dp(16));
            ((LinearLayout.LayoutParams) box.getLayoutParams()).setMargins(dp(16), 0, dp(16), 0);
        }
        count = null;
        if (screen != Screen.HISTORY) {
            count = text("", 12);
            content.addView(count);
        }
        FrameLayout listBody = new FrameLayout(activity);
        content.addView(listBody, new LinearLayout.LayoutParams(-1, 0, 1));
        RecyclerView list = new RecyclerView(activity);
        list.setId(R.id.browser_library_list);
        list.setLayoutManager(new LinearLayoutManager(activity));
        list.setAdapter(adapter);
        listBody.addView(list, new FrameLayout.LayoutParams(-1, -1));
        empty =
                text(
                        s(
                                screen == Screen.HISTORY
                                        ? R.string.browser_history_empty
                                        : R.string.browser_bookmarks_empty),
                        16);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(24), dp(24), dp(24), dp(24));
        listBody.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        more =
                button(
                        R.string.browser_load_more,
                        0,
                        () -> {
                            limit += 100;
                            loadLibrary();
                        });
        more.setVisibility(View.GONE);
        content.addView(more);
        var field = search;
        search.addTextChangedListener(
                new TextWatcher() {
                    public void beforeTextChanged(CharSequence t, int a, int c, int f) {}

                    public void onTextChanged(CharSequence t, int a, int b, int c) {
                        if (search != field) return;
                        adapter.clearSelection();
                        queryGeneration++;
                        if (pendingSearch != null) handler.removeCallbacks(pendingSearch);
                        pendingSearch =
                                () -> {
                                    limit = 100;
                                    loadLibrary();
                                };
                        handler.postDelayed(pendingSearch, 150);
                    }

                    public void afterTextChanged(Editable e) {}
                });
    }

    private BrowserLibrary.Kind kind() {
        return screen == Screen.HISTORY
                ? BrowserLibrary.Kind.HISTORY
                : BrowserLibrary.Kind.BOOKMARKS;
    }

    void libraryChanged() {
        if (dialog != null && (screen == Screen.HISTORY || screen == Screen.BOOKMARKS))
            loadLibrary();
    }

    private void loadLibrary() {
        if (dialog == null || (screen != Screen.HISTORY && screen != Screen.BOOKMARKS)) return;
        long request = ++queryGeneration;
        String query = search.getText().toString().trim();
        later(
                library.page(kind(), query, limit),
                page -> {
                    if (request != queryGeneration) return;
                    adapter.submit(page.entries());
                    if (count != null)
                        count.setText(
                                activity.getResources()
                                        .getQuantityString(
                                                R.plurals.browser_library_count,
                                                page.total(),
                                                page.entries().size(),
                                                page.total()));
                    empty.setText(
                            s(
                                    !query.isEmpty()
                                            ? R.string.browser_no_matches
                                            : screen == Screen.HISTORY
                                                    ? R.string.browser_history_empty
                                                    : R.string.browser_bookmarks_empty));
                    empty.setVisibility(page.entries().isEmpty() ? View.VISIBLE : View.GONE);
                    more.setVisibility(
                            page.entries().size() < page.total() ? View.VISIBLE : View.GONE);
                });
    }

    private void confirmClearHistory() {
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.browser_clear_history)
                .setMessage(R.string.browser_clear_history_message)
                .setNegativeButton(R.string.ui_cancel, null)
                .setPositiveButton(
                        R.string.ui_clear,
                        (d, w) -> clearBrowsingData(true, false, false, this::loadLibrary))
                .show();
    }

    private void editBookmark(Page page) {
        if (!BrowserAddress.valid(page.url)) return;
        later(
                library.bookmark(page.url),
                existing -> {
                    TextInputLayout box =
                            new TextInputLayout(
                                    activity,
                                    null,
                                    com.google.android.material.R.attr.textInputOutlinedStyle);
                    box.setHint(s(R.string.browser_bookmark_title));
                    TextInputEditText title = new TextInputEditText(box.getContext());
                    title.setId(R.id.browser_bookmark_title);
                    title.setSingleLine(true);
                    title.setFilters(new InputFilter[] {new InputFilter.LengthFilter(512)});
                    title.setText(existing == null ? page.title : existing.title());
                    box.addView(title);
                    LinearLayout fields = column(24);
                    fields.addView(box);
                    fields.addView(text(page.url, 12));
                    new MaterialAlertDialogBuilder(activity)
                            .setTitle(
                                    existing == null
                                            ? R.string.browser_bookmark_page
                                            : R.string.browser_edit_bookmark)
                            .setView(fields)
                            .setNegativeButton(R.string.ui_cancel, null)
                            .setPositiveButton(
                                    R.string.browser_save,
                                    (d, w) ->
                                            later(
                                                    library.bookmark(
                                                            page.url, title.getText().toString()),
                                                    v ->
                                                            notice(
                                                                    s(
                                                                            R.string
                                                                                    .browser_bookmark_saved))))
                            .show();
                });
    }

    private void buildSettings() {
        LinearLayout content = column(20);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        AdaptiveLayout.readable(root, scroll);
        content.addView(text(s(R.string.browser_settings_description), 14));
        gap(content, 16);
        MaterialButton engine =
                setting(
                        R.string.browser_search_engine,
                        prefs.searchEngine().label,
                        () -> {
                            BrowserAddress.Engine[] values = BrowserAddress.Engine.values();
                            String[] labels =
                                    Arrays.stream(values).map(v -> v.label).toArray(String[]::new);
                            new MaterialAlertDialogBuilder(activity)
                                    .setTitle(R.string.browser_search_engine)
                                    .setSingleChoiceItems(
                                            labels,
                                            prefs.searchEngine().ordinal(),
                                            (d, which) -> {
                                                prefs.setSearchEngine(values[which]);
                                                d.dismiss();
                                                show(Screen.SETTINGS);
                                            })
                                    .setNegativeButton(R.string.ui_cancel, null)
                                    .show();
                        });
        engine.setId(R.id.browser_search_engine);
        content.addView(engine);
        MaterialButton agent =
                setting(
                        R.string.browser_user_agent,
                        prefs.userAgent().isEmpty()
                                ? s(R.string.browser_user_agent_default)
                                : s(R.string.browser_user_agent_custom),
                        this::editUserAgent);
        agent.setId(R.id.browser_user_agent);
        content.addView(agent);
        com.google.android.material.materialswitch.MaterialSwitch historySwitch =
                new com.google.android.material.materialswitch.MaterialSwitch(activity);
        historySwitch.setText(R.string.browser_save_history);
        historySwitch.setChecked(prefs.saveHistory());
        historySwitch.setMinHeight(dp(56));
        historySwitch.setOnCheckedChangeListener(
                (button, checked) -> prefs.setSaveHistory(checked));
        content.addView(historySwitch);
        com.google.android.material.materialswitch.MaterialSwitch cacheSwitch =
                new com.google.android.material.materialswitch.MaterialSwitch(activity);
        cacheSwitch.setId(R.id.browser_disable_cache);
        cacheSwitch.setText(R.string.browser_disable_cache);
        cacheSwitch.setChecked(prefs.disableCache());
        cacheSwitch.setMinHeight(dp(56));
        cacheSwitch.setOnCheckedChangeListener(
                (button, checked) -> {
                    prefs.setDisableCache(checked);
                    actions.cacheModeChanged();
                });
        content.addView(cacheSwitch);
        content.addView(text(s(R.string.browser_disable_cache_description), 14));
        divider(content);
        MaterialButton data =
                button(R.string.browser_clear_data, R.drawable.ic_delete, this::clearData);
        data.setId(R.id.browser_data);
        content.addView(data);
        content.addView(text(s(R.string.browser_shared_data), 14));
    }

    private void editUserAgent() {
        TextInputLayout box =
                new TextInputLayout(
                        activity, null, com.google.android.material.R.attr.textInputOutlinedStyle);
        box.setHint(s(R.string.browser_user_agent));
        box.setHelperText(s(R.string.browser_user_agent_hint));
        TextInputEditText field = new TextInputEditText(box.getContext());
        field.setId(R.id.browser_user_agent_value);
        field.setText(prefs.userAgent());
        field.setSingleLine(true);
        field.setFilters(new InputFilter[] {new InputFilter.LengthFilter(512)});
        box.addView(field);
        LinearLayout content = column(24);
        content.addView(box);
        androidx.appcompat.app.AlertDialog edit =
                new MaterialAlertDialogBuilder(activity)
                        .setTitle(R.string.browser_user_agent)
                        .setView(content)
                        .setNegativeButton(R.string.ui_cancel, null)
                        .setNeutralButton(
                                R.string.browser_reset_default,
                                (d, w) -> {
                                    prefs.setUserAgent("");
                                    actions.userAgentChanged();
                                    show(Screen.SETTINGS);
                                })
                        .setPositiveButton(R.string.browser_save, null)
                        .create();
        edit.setOnShowListener(
                d ->
                        edit.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)
                                .setOnClickListener(
                                        v -> {
                                            try {
                                                prefs.setUserAgent(field.getText().toString());
                                                actions.userAgentChanged();
                                                edit.dismiss();
                                                show(Screen.SETTINGS);
                                            } catch (IllegalArgumentException e) {
                                                box.setError(e.getMessage());
                                            }
                                        }));
        InputDialogs.show(edit, field);
    }

    private void clearData() {
        boolean[] selected = {true, false, false};
        String[] options = {
            s(R.string.browser_history), s(R.string.browser_cookies), s(R.string.browser_cache)
        };
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.browser_clear_data)
                .setMultiChoiceItems(options, selected, (d, i, checked) -> selected[i] = checked)
                .setNegativeButton(R.string.ui_cancel, null)
                .setPositiveButton(
                        R.string.ui_clear,
                        (d, w) -> {
                            if (!selected[0] && !selected[1] && !selected[2]) return;
                            new MaterialAlertDialogBuilder(activity)
                                    .setTitle(R.string.browser_clear_data)
                                    .setMessage(R.string.browser_clear_data_message)
                                    .setNegativeButton(R.string.ui_cancel, null)
                                    .setPositiveButton(
                                            R.string.ui_clear,
                                            (confirm, which) ->
                                                    clearBrowsingData(
                                                            selected[0],
                                                            selected[1],
                                                            selected[2],
                                                            () ->
                                                                    notice(
                                                                            s(
                                                                                    R.string
                                                                                            .browser_data_cleared))))
                                    .show();
                        })
                .show();
    }

    // A confirmed deletion must finish even when the user leaves this screen.
    void clearBrowsingData(boolean history, boolean cookies, boolean cache, Runnable completed) {
        var records = history ? library.clearHistory() : CompletableFuture.completedFuture(null);
        CompletableFuture<Void> webData;
        try {
            webData = actions.clearWebData(history, cookies, cache);
        } catch (RuntimeException failure) {
            notice(s(R.string.browser_library_error));
            return;
        }
        later(CompletableFuture.allOf(records, webData), ignored -> completed.run());
    }

    private void buildDownloads() {
        DownloadsView downloads =
                new DownloadsView(
                        activity,
                        new DownloadsView.Actions() {
                            public void save(DownloadStore.Item item) {
                                actions.saveDownload(item);
                            }

                            public void message(String text) {
                                notice(text);
                            }
                        });
        root.addView(downloads, new LinearLayout.LayoutParams(-1, 0, 1));
        AdaptiveLayout.readable(root, downloads);
    }

    private <T> void later(CompletableFuture<T> task, Consumer<T> done) {
        long expected = generation;
        task.whenComplete(
                (value, error) ->
                        activity.runOnUiThread(
                                () -> {
                                    if (activity.isDestroyed()
                                            || dialog == null
                                            || !dialog.isShowing()
                                            || generation != expected) return;
                                    if (error != null) {
                                        notice(s(R.string.browser_library_error));
                                    } else done.accept(value);
                                }));
    }

    void downloadMessage(String text) {
        notice(text);
    }

    private void notice(String text) {
        if (dialog != null && dialog.isShowing() && root.isAttachedToWindow())
            com.google.android.material.snackbar.Snackbar.make(
                            root, text, com.google.android.material.snackbar.Snackbar.LENGTH_LONG)
                    .show();
        else actions.message(text);
    }

    private class LibraryAdapter extends RecyclerView.Adapter<LibraryHolder> {
        private record Row(BrowserLibrary.Entry entry, String day) {}

        private final BrowserLibrary.Kind type = kind();
        private final DateFormat
                time = DateFormat.getTimeInstance(DateFormat.SHORT, Locale.ENGLISH),
                dateTime =
                        DateFormat.getDateTimeInstance(
                                DateFormat.SHORT, DateFormat.SHORT, Locale.ENGLISH);
        private List<Row> rows = List.of();

        private final MaterialToolbar heading;
        private final Set<Long> selected = new HashSet<>();
        private final androidx.activity.OnBackPressedCallback selectionBack =
                new androidx.activity.OnBackPressedCallback(false) {
                    public void handleOnBackPressed() {
                        clearSelection();
                    }
                };

        LibraryAdapter(MaterialToolbar heading) {
            this.heading = heading;
            if (type == BrowserLibrary.Kind.HISTORY)
                dialog.getOnBackPressedDispatcher().addCallback(selectionBack);
        }

        private void toggle(long id) {
            if (!selected.add(id)) selected.remove(id);
            updateSelection();
        }

        private boolean clearSelection() {
            if (selected.isEmpty()) return false;
            selected.clear();
            updateSelection();
            return true;
        }

        private void updateSelection() {
            boolean active = !selected.isEmpty();
            selectionBack.setEnabled(active);
            heading.setTitle(
                    active
                            ? activity.getString(R.string.history_selected_count, selected.size())
                            : s(R.string.browser_history));
            heading.setNavigationIcon(active ? R.drawable.ic_close : R.drawable.ic_back);
            heading.setNavigationContentDescription(active ? R.string.ui_cancel : R.string.ui_back);
            int action = active ? R.string.browser_remove_selected : R.string.browser_clear_history;
            heading.getMenu()
                    .findItem(R.id.browser_history_clear)
                    .setTitle(action)
                    .setContentDescription(s(action));
            notifyItemRangeChanged(0, rows.size(), "selection");
        }

        private void confirmRemoval() {
            if (selected.isEmpty()) {
                confirmClearHistory();
                return;
            }
            var ids = Set.copyOf(selected);
            new MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.browser_remove_selected)
                    .setMessage(R.string.browser_remove_selected_confirm)
                    .setNegativeButton(R.string.ui_cancel, null)
                    .setPositiveButton(
                            R.string.browser_remove,
                            (d, w) -> {
                                if (adapter != this) return;
                                later(library.deleteVisits(ids), ignored -> loadLibrary());
                            })
                    .show();
        }

        void submit(List<BrowserLibrary.Entry> entries) {
            List<Row> grouped = new ArrayList<>();
            java.time.LocalDate previous = null;
            var timezone = TimeZone.getDefault();
            time.setTimeZone(timezone);
            dateTime.setTimeZone(timezone);
            var zone = timezone.toZoneId();
            var format =
                    java.time.format.DateTimeFormatter.ofPattern(
                            "EEEE, d MMMM yyyy", Locale.ENGLISH);
            for (var entry : entries) {
                if (type == BrowserLibrary.Kind.HISTORY) {
                    var day =
                            java.time.Instant.ofEpochMilli(entry.time()).atZone(zone).toLocalDate();
                    if (!day.equals(previous)) {
                        grouped.add(new Row(null, format.format(day)));
                        previous = day;
                    }
                }
                grouped.add(new Row(entry, null));
            }
            if (!selected.isEmpty()) {
                Set<Long> visible = new HashSet<>();
                for (var entry : entries) visible.add(entry.id());
                if (selected.retainAll(visible)) updateSelection();
            }
            rows = List.copyOf(grouped);
            notifyDataSetChanged();
        }

        @Override
        public int getItemViewType(int position) {
            return rows.get(position).day() != null ? 0 : 1;
        }

        public LibraryHolder onCreateViewHolder(ViewGroup parent, int type) {
            if (type == 0) {
                MaterialTextView heading = text("", 14);
                heading.setId(R.id.browser_history_day);
                heading.setTextAppearance(R.style.TextAppearance_Gingersnap_TitleSmall);
                heading.setTextColor(color(com.google.android.material.R.attr.colorOnSurface));
                heading.setPadding(dp(24), dp(20), dp(24), dp(8));
                heading.setLayoutParams(new RecyclerView.LayoutParams(-1, -2));
                androidx.core.view.ViewCompat.setAccessibilityHeading(heading, true);
                return new LibraryHolder(heading);
            }
            LinearLayout line = row();
            line.setLayoutParams(new RecyclerView.LayoutParams(-1, -2));
            boolean history = this.type == BrowserLibrary.Kind.HISTORY;
            int inset = history ? dp(16) : 0;
            line.setPadding(inset, dp(8), inset, dp(8));
            if (history) {
                var ripple = new android.util.TypedValue();
                activity.getTheme()
                        .resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
                line.setBackgroundResource(ripple.resourceId);
                line.setFocusable(true);
            }
            ImageView favicon = new ImageView(activity);
            favicon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            favicon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(28), dp(28));
            iconParams.setMarginStart(dp(8));
            iconParams.setMarginEnd(dp(8));
            line.addView(favicon, iconParams);
            LinearLayout labels = column(8);
            line.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
            MaterialTextView title = text("", 16), url = text("", 13), date = text("", 12);
            title.setMaxLines(2);
            url.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            url.setEllipsize(TextUtils.TruncateAt.END);
            labels.addView(title);
            labels.addView(url);
            labels.addView(date);
            if (!history) {
                labels.setBackground(ExpressiveUi.rowRipple(labels));
                labels.setFocusable(true);
            }
            MaterialButton remove = button(R.string.browser_remove, R.drawable.ic_close, () -> {});
            remove.setText("");
            remove.setContentDescription(s(R.string.browser_remove));
            remove.setGravity(Gravity.CENTER);
            remove.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
            remove.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
            remove.setIconPadding(0);
            remove.setPadding(dp(12), 0, dp(12), 0);
            remove.setMinHeight(0);
            remove.setMinimumHeight(0);
            remove.setInsetTop(0);
            remove.setInsetBottom(0);
            line.addView(remove, new LinearLayout.LayoutParams(dp(48), dp(48)));
            return new LibraryHolder(line, labels, title, url, date, remove, favicon);
        }

        public void onBindViewHolder(LibraryHolder holder, int position) {
            Row row = rows.get(position);
            if (row.day() != null) {
                holder.title.setText(row.day());
                return;
            }
            BrowserLibrary.Entry entry = row.entry();
            holder.title.setText(entry.title());
            holder.url.setText(entry.url());
            holder.date.setText(
                    (type == BrowserLibrary.Kind.HISTORY ? time : dateTime)
                            .format(new Date(entry.time())));
            boolean history = type == BrowserLibrary.Kind.HISTORY;
            boolean checked = selected.contains(entry.id());
            holder.itemView.setSelected(checked);
            holder.remove.setVisibility(selected.isEmpty() ? View.VISIBLE : View.INVISIBLE);
            if (checked) {
                holder.favicon.setImageTintList(null);
                holder.favicon.setImageResource(R.drawable.ic_visit_selected);
            } else if (entry.favicon() != null) {
                holder.favicon.setImageTintList(null);
                holder.favicon.setImageBitmap(entry.favicon());
            } else {
                holder.favicon.setImageResource(R.drawable.ic_browser);
                holder.favicon.setImageTintList(
                        ColorStateList.valueOf(
                                color(com.google.android.material.R.attr.colorOnSurfaceVariant)));
            }
            View.OnClickListener open =
                    v -> {
                        if (adapter != this) return;
                        if (!selected.isEmpty()) {
                            toggle(entry.id());
                            return;
                        }
                        dismiss();
                        actions.open(entry.url());
                    };
            View target = history ? holder.itemView : holder.labels;
            target.setContentDescription(entry.title() + ", " + entry.url());
            target.setOnClickListener(open);
            if (history) {
                target.setOnLongClickListener(
                        v -> {
                            if (adapter != this) return false;
                            toggle(entry.id());
                            return true;
                        });
            } else holder.favicon.setOnClickListener(open);
            holder.remove.setContentDescription(
                    activity.getString(R.string.browser_remove_named, entry.title()));
            holder.remove.setOnClickListener(
                    v -> {
                        if (adapter == this && selected.isEmpty())
                            later(library.delete(type, entry.id()), ignored -> loadLibrary());
                    });
        }

        public int getItemCount() {
            return rows.size();
        }
    }

    private static class LibraryHolder extends RecyclerView.ViewHolder {
        final LinearLayout labels;
        final MaterialTextView title, url, date;
        final MaterialButton remove;
        final ImageView favicon;

        LibraryHolder(MaterialTextView heading) {
            super(heading);
            labels = null;
            title = heading;
            url = null;
            date = null;
            remove = null;
            favicon = null;
        }

        LibraryHolder(
                View item,
                LinearLayout labels,
                MaterialTextView title,
                MaterialTextView url,
                MaterialTextView date,
                MaterialButton remove,
                ImageView favicon) {
            super(item);
            this.favicon = favicon;
            this.labels = labels;
            this.title = title;
            this.url = url;
            this.date = date;
            this.remove = remove;
        }
    }

    private MaterialButton setting(int title, String value, Runnable action) {
        MaterialButton button = button(title, 0, action);
        button.setTextSize(16);
        SpannableString label = new SpannableString(s(title) + "\n" + value);
        int start = s(title).length() + 1;
        label.setSpan(
                new android.text.style.RelativeSizeSpan(.875f),
                start,
                label.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        label.setSpan(
                new android.text.style.ForegroundColorSpan(
                        color(com.google.android.material.R.attr.colorOnSurfaceVariant)),
                start,
                label.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        button.setText(label);
        return button;
    }

    private MaterialButton button(int label, int icon, Runnable action) {
        MaterialButton b =
                new MaterialButton(
                        new androidx.appcompat.view.ContextThemeWrapper(
                                activity, R.style.ThemeOverlay_Gingersnap_TextButton));
        b.setText(label);
        b.setAllCaps(false);
        b.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        b.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        b.setMinHeight(dp(52));
        b.setMinimumWidth(0);
        b.setMinWidth(0);
        b.setPadding(dp(12), dp(4), dp(12), dp(4));
        b.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
        if (icon != 0) {
            b.setIconResource(icon);
            b.setIconSize(dp(24));
            b.setIconGravity(MaterialButton.ICON_GRAVITY_START);
            b.setIconTint(
                    new ColorStateList(
                            new int[][] {new int[] {-android.R.attr.state_enabled}, new int[] {}},
                            new int[] {
                                androidx.core.graphics.ColorUtils.setAlphaComponent(
                                        color(com.google.android.material.R.attr.colorOnSurface),
                                        97),
                                color(com.google.android.material.R.attr.colorOnSurface)
                            }));
            b.setIconPadding(dp(16));
        }
        b.setTextColor(
                new ColorStateList(
                        new int[][] {new int[] {-android.R.attr.state_enabled}, new int[] {}},
                        new int[] {
                            androidx.core.graphics.ColorUtils.setAlphaComponent(
                                    color(com.google.android.material.R.attr.colorOnSurface), 97),
                            color(com.google.android.material.R.attr.colorOnSurface)
                        }));
        b.setOnClickListener(v -> action.run());
        return b;
    }

    private LinearLayout column(int padding) {
        LinearLayout v = new LinearLayout(activity);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setPadding(dp(padding), dp(padding), dp(padding), dp(padding));
        return v;
    }

    private LinearLayout row() {
        LinearLayout v = new LinearLayout(activity);
        v.setGravity(Gravity.CENTER_VERTICAL);
        return v;
    }

    private MaterialTextView text(String label, int size) {
        MaterialTextView t = new MaterialTextView(activity);
        t.setText(label);
        t.setTextSize(size);
        t.setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant));
        return t;
    }

    private void divider(LinearLayout parent) {
        View line = new View(activity);
        line.setBackgroundColor(color(com.google.android.material.R.attr.colorOutlineVariant));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, dp(1));
        p.setMargins(dp(12), dp(8), dp(12), dp(8));
        parent.addView(line, p);
    }

    private void gap(LinearLayout parent, int height) {
        parent.addView(new View(activity), new LinearLayout.LayoutParams(1, dp(height)));
    }

    private int color(int attr) {
        return com.google.android.material.color.MaterialColors.getColor(
                activity, attr, "BrowserHub");
    }

    private String s(int id) {
        return activity.getString(id);
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
}

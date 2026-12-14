package io.frankheat.gingersnap;

import android.content.Context;
import android.content.res.Configuration;
import android.view.*;
import android.widget.*;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatDialog;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.PopupMenu;
import androidx.recyclerview.widget.*;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.snackbar.Snackbar;
import java.util.*;
import java.util.function.Supplier;
import java.util.function.LongSupplier;

/** Owns the tab overview window and its project-bound actions; BrowserTabs owns browser state. */
final class BrowserTabsOverview {
    private final Context context;
    private final Session session;
    private final BrowserTabs browserTabs;
    private final Supplier<String> displayedProject;
    private final LongSupplier displayedVersion;
    private final Runnable focusAddress;
    private final ScreenWidgets widgets;
    private OverviewWindow current;
    private boolean disposed;

    private static final class OverviewWindow {
        final String owner;
        final long version;
        final Set<PopupMenu> menus = new HashSet<>();
        AppCompatDialog dialog;
        AlertDialog confirmation;
        RecyclerView list;
        BrowserTabCardsAdapter adapter;

        OverviewWindow(String owner, long version) {
            this.owner = owner;
            this.version = version;
        }
    }

    BrowserTabsOverview(
            Context context,
            Session session,
            BrowserTabs tabs,
            Supplier<String> displayedProject,
            LongSupplier displayedVersion,
            Runnable focusAddress) {
        this.context = context;
        this.session = session;
        browserTabs = tabs;
        this.displayedProject = displayedProject;
        this.displayedVersion = displayedVersion;
        this.focusAddress = focusAddress;
        widgets = new ScreenWidgets(context);
    }

    AppCompatDialog dialog() {
        return current == null ? null : current.dialog;
    }

    private int dp(int value) {
        return widgets.dp(value);
    }

    private int color(int attr) {
        return widgets.color(attr);
    }

    private boolean validProject() {
        return !session.changingProject
                && displayedVersion.getAsLong() == session.projectVersion()
                && !displayedProject.get().isEmpty()
                && displayedProject.get().equals(session.projectId());
    }

    private boolean current(OverviewWindow opening) {
        return !disposed
                && current == opening
                && opening.owner.equals(displayedProject.get())
                && opening.version == session.projectVersion()
                && validProject()
                && opening.dialog != null
                && opening.dialog.isShowing();
    }

    void refresh() {
        if (current != null && current(current)) update(current);
    }

    private void update(OverviewWindow opening) {
        opening.adapter.update(browserTabs.tabs(), browserTabs.active());
    }

    void projectChanged() {
        dismiss();
    }

    void dismiss() {
        OverviewWindow closing = current;
        if (closing != null) {
            current = null;
            if (closing.dialog != null) closing.dialog.dismiss();
            release(closing);
        }
    }

    private void release(OverviewWindow closing) {
        if (current == closing) current = null;
        if (closing.confirmation != null) closing.confirmation.dismiss();
        for (var menu : List.copyOf(closing.menus)) menu.dismiss();
        closing.menus.clear();
        if (closing.list != null) closing.list.setAdapter(null);
    }

    void dispose() {
        disposed = true;
        dismiss();
    }

    void configurationChanged() {
        var opening = current;
        if (opening == null || !current(opening)) return;
        View content = opening.dialog.findViewById(R.id.browser_tabs_overview);
        if (content != null) resize(opening, content);
        if (opening.list != null) refreshGrid(opening, opening.list);
    }

    private int gridColumns() {
        return gridColumns(dp(context.getResources().getConfiguration().screenWidthDp - 40));
    }

    private int gridColumns(int width) {
        return BrowserTabCardsAdapter.gridColumns(context, width);
    }

    void show() {
        if (disposed || !validProject()) return;
        // Dialog dismissal can be reported after an immediate reopen on the same UI turn.
        if (current != null) {
            if (current.dialog != null && current.dialog.isShowing()) return;
            release(current);
        }
        var opening = new OverviewWindow(displayedProject.get(), session.projectVersion());
        current = opening;
        browserTabs.captureOverviewPreviews();
        opening.dialog =
                new androidx.appcompat.app.AppCompatDialog(
                        context, R.style.Theme_Gingersnap_Fullscreen);
        LinearLayout content = widgets.column(0);
        content.setId(R.id.browser_tabs_overview);
        content.setBackgroundColor(color(com.google.android.material.R.attr.colorSurface));
        MaterialToolbar heading = new MaterialToolbar(context);
        heading.setTitle(R.string.tabs_title);
        heading.setNavigationIcon(R.drawable.ic_back);
        heading.setNavigationIconTint(color(com.google.android.material.R.attr.colorOnSurface));
        heading.setNavigationContentDescription(R.string.ui_back);
        heading.setNavigationOnClickListener(v -> opening.dialog.dismiss());
        var add = heading.getMenu().add(0, R.id.tabs_overview_new, 0, R.string.tabs_new);
        add.setIcon(R.drawable.ic_add);
        add.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        var more = heading.getMenu().add(0, R.id.tabs_options, 1, R.string.tabs_options);
        more.setIcon(R.drawable.ic_more);
        more.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        for (var item : new MenuItem[] {add, more})
            item.getIcon()
                    .mutate()
                    .setTint(color(com.google.android.material.R.attr.colorOnSurface));
        heading.setOnMenuItemClickListener(
                item -> {
                    if (!current(opening)) return true;
                    if (item.getItemId() == R.id.tabs_overview_new) {
                        if (browserTabs.newTab("", true) != null) {
                            opening.dialog.dismiss();
                            focusAddress.run();
                        }
                        return true;
                    }
                    androidx.appcompat.widget.PopupMenu menu =
                            new androidx.appcompat.widget.PopupMenu(
                                    context, heading.findViewById(R.id.tabs_options));
                    menu.getMenu().add(R.string.tabs_close_all);
                    menu.setOnMenuItemClickListener(
                            option -> {
                                if (!current(opening)) return true;
                                opening.confirmation =
                                        new MaterialAlertDialogBuilder(context)
                                                .setTitle(R.string.tabs_close_all)
                                                .setMessage(R.string.tabs_close_all_message)
                                                .setNegativeButton(R.string.ui_cancel, null)
                                                .setPositiveButton(
                                                        R.string.ui_close,
                                                        (d, w) -> {
                                                            if (current(opening))
                                                                browserTabs.closeAll();
                                                        })
                                                .show();
                                return true;
                            });
                    opening.menus.add(menu);
                    menu.setOnDismissListener(opening.menus::remove);
                    menu.show();
                    return true;
                });
        content.addView(heading, new LinearLayout.LayoutParams(-1, dp(56)));
        RecyclerView list = new RecyclerView(context);
        list.setId(R.id.browser_tabs_list);
        list.setLayoutManager(new GridLayoutManager(context, gridColumns()));
        list.setPadding(dp(20), dp(12), dp(20), dp(20));
        list.setClipToPadding(false);
        opening.list = list;
        opening.adapter =
                new BrowserTabCardsAdapter(
                        context,
                        list,
                        tab -> {
                            if (current(opening) && browserTabs.find(tab.id) == tab) {
                                browserTabs.select(tab.id);
                                opening.dialog.dismiss();
                            }
                        },
                        tab -> {
                            if (current(opening) && browserTabs.find(tab.id) == tab)
                                browserTabs.close(tab.id);
                        });
        list.setAdapter(opening.adapter);
        list.addOnLayoutChangeListener(
                (view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
                    if (right - left != oldRight - oldLeft) refreshGrid(opening, list);
                });
        content.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        new ItemTouchHelper(
                        new ItemTouchHelper.SimpleCallback(
                                0, ItemTouchHelper.LEFT | ItemTouchHelper.RIGHT) {
                            @Override
                            public boolean onMove(
                                    @NonNull RecyclerView recycler,
                                    @NonNull RecyclerView.ViewHolder from,
                                    @NonNull RecyclerView.ViewHolder to) {
                                return false;
                            }

                            @Override
                            public void onSwiped(
                                    @NonNull RecyclerView.ViewHolder holder, int direction) {
                                Object tag = holder.itemView.getTag();
                                if (!(tag instanceof String key)
                                        || !key.startsWith("select:")
                                        || !current(opening)) return;
                                BrowserTabs.ClosedTab closed =
                                        browserTabs.closeForUndo(key.substring(7));
                                if (closed == null) return;
                                Snackbar.make(content, R.string.tabs_closed, Snackbar.LENGTH_LONG)
                                        .setAction(
                                                R.string.ui_undo,
                                                v -> {
                                                    if (current(opening))
                                                        browserTabs.undoClose(closed);
                                                })
                                        .show();
                            }

                            @Override
                            public void onChildDraw(
                                    @NonNull android.graphics.Canvas canvas,
                                    @NonNull RecyclerView recycler,
                                    @NonNull RecyclerView.ViewHolder holder,
                                    float dx,
                                    float dy,
                                    int state,
                                    boolean active) {
                                holder.itemView.setAlpha(
                                        1f
                                                - Math.min(
                                                        .7f,
                                                        Math.abs(dx)
                                                                / Math.max(
                                                                        1,
                                                                        holder.itemView
                                                                                .getWidth())));
                                super.onChildDraw(canvas, recycler, holder, dx, dy, state, active);
                            }

                            @Override
                            public void clearView(
                                    @NonNull RecyclerView recycler,
                                    @NonNull RecyclerView.ViewHolder holder) {
                                super.clearView(recycler, holder);
                                holder.itemView.setAlpha(1f);
                            }
                        })
                .attachToRecyclerView(list);

        WindowInsetsLayout.install(opening.dialog.getWindow(), content);
        opening.dialog.setContentView(content);
        content.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        opening.dialog.setCanceledOnTouchOutside(false);
        opening.dialog
                .getWindow()
                .setSoftInputMode(
                        WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
        opening.dialog.setOnDismissListener(d -> release(opening));
        opening.dialog.show();
        resize(opening, content);
        Window window = opening.dialog.getWindow();
        window.setStatusBarColor(color(com.google.android.material.R.attr.colorSurface));
        window.setNavigationBarColor(color(com.google.android.material.R.attr.colorSurface));
        window.setBackgroundDrawable(
                new android.graphics.drawable.ColorDrawable(
                        color(com.google.android.material.R.attr.colorSurface)));
        boolean dark =
                (context.getResources().getConfiguration().uiMode
                                & Configuration.UI_MODE_NIGHT_MASK)
                        == Configuration.UI_MODE_NIGHT_YES;
        var bars =
                androidx.core.view.WindowCompat.getInsetsController(window, window.getDecorView());
        bars.setAppearanceLightStatusBars(!dark);
        bars.setAppearanceLightNavigationBars(!dark);
        content.post(() -> androidx.core.view.ViewCompat.requestApplyInsets(content));
        update(opening);
    }

    private void resize(OverviewWindow opening, View content) {
        content.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        opening.dialog.getWindow().setLayout(-1, -1);
    }

    private void refreshGrid(OverviewWindow opening, RecyclerView list) {
        list.post(
                () -> {
                    if (!current(opening) || list.getAdapter() != opening.adapter) return;
                    if (list.getLayoutManager() instanceof GridLayoutManager grid)
                        grid.setSpanCount(
                                gridColumns(
                                        list.getWidth()
                                                - list.getPaddingLeft()
                                                - list.getPaddingRight()));
                    if (opening.adapter != null)
                        opening.adapter.notifyItemRangeChanged(
                                0, opening.adapter.getItemCount(), "resize");
                });
    }
}

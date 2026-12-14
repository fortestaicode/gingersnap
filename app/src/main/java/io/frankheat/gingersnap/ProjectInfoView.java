package io.frankheat.gingersnap;

import android.content.Context;
import android.view.*;
import android.widget.LinearLayout;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.textview.MaterialTextView;
import java.text.DateFormat;
import java.text.NumberFormat;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/** Read-only, explicitly refreshed project snapshot. Never polls storage during live capture. */
final class ProjectInfoView extends LinearLayout {
    private final Supplier<CompletableFuture<ProjectInfo>> load;
    private final MaterialTextView status,
            name,
            requests,
            hosts,
            tabs,
            storage,
            bodies,
            workspace,
            created,
            lastRequest;
    private final MenuItem refresh;
    private final DateFormat date = DateFormat.getDateInstance(DateFormat.MEDIUM, Locale.ENGLISH),
            time = DateFormat.getTimeInstance(DateFormat.SHORT, Locale.ENGLISH);
    private boolean loading;
    private long generation;
    private CompletableFuture<ProjectInfo> pending;

    ProjectInfoView(Context context, Supplier<CompletableFuture<ProjectInfo>> load, Runnable back) {
        super(context);
        this.load = load;
        setOrientation(VERTICAL);
        setId(R.id.project_info_screen);
        MaterialToolbar toolbar = new MaterialToolbar(context);
        toolbar.setTitle(R.string.project_info_title);
        toolbar.setTitleTextAppearance(
                context, R.style.TextAppearance_Gingersnap_TitleLarge_Emphasized);
        toolbar.setNavigationIcon(R.drawable.ic_back);
        toolbar.setNavigationIconTint(color(com.google.android.material.R.attr.colorOnSurface));
        toolbar.setNavigationContentDescription(R.string.ui_back);
        toolbar.setNavigationOnClickListener(v -> back.run());
        refresh =
                toolbar.getMenu()
                        .add(0, R.id.project_info_refresh, 0, R.string.project_info_refresh);
        refresh.setIcon(R.drawable.ic_refresh);
        refresh.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        refresh.setContentDescription(context.getString(R.string.project_info_refresh));
        refresh.getIcon()
                .mutate()
                .setTint(color(com.google.android.material.R.attr.colorOnSurface));
        toolbar.setOnMenuItemClickListener(
                item -> {
                    reload();
                    return true;
                });
        addView(toolbar, new LayoutParams(-1, dp(56)));
        gap(this, 12);
        name = text("", 24, true);
        name.setId(R.id.project_info_name);
        name.setTextAppearance(R.style.TextAppearance_Gingersnap_HeadlineSmall_Emphasized);
        name.setTextIsSelectable(true);
        addView(name);
        gap(this, 4);
        status = text("", 12, false);
        status.setId(R.id.project_info_status);
        addView(status);
        gap(this, 20);
        LinearLayout traffic = section(R.string.project_info_traffic);
        requests = stat(traffic, R.string.project_info_requests, R.id.project_info_requests);
        hosts = stat(traffic, R.string.project_info_hosts, R.id.project_info_hosts);
        tabs = stat(traffic, R.string.project_info_tabs, R.id.project_info_tabs);
        LinearLayout files = section(R.string.project_info_storage);
        storage = stat(files, R.string.project_info_files, R.id.project_info_storage);
        bodies = stat(files, R.string.project_info_bodies, R.id.project_info_bodies);
        workspace = stat(files, R.string.project_info_workspace, R.id.project_info_workspace);
        gap(files, 8);
        files.addView(text(context.getString(R.string.project_info_storage_help), 12, false));
        LinearLayout details = section(R.string.project_info_dates);
        created = stat(details, R.string.project_info_created, R.id.project_info_created);
        lastRequest =
                stat(details, R.string.project_info_last_request, R.id.project_info_last_request);
        reload();
    }

    private void reload() {
        if (loading) return;
        loading = true;
        long request = ++generation;
        refresh.setEnabled(false);
        status.setText(R.string.projects_loading);
        status.setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant));
        try {
            pending = load.get();
            pending.whenComplete(
                    (info, error) ->
                            post(
                                    () -> {
                                        if (request != generation) return;
                                        loading = false;
                                        refresh.setEnabled(true);
                                        if (error != null) {
                                            status.setText(R.string.project_info_failed);
                                            status.setTextColor(
                                                    color(androidx.appcompat.R.attr.colorError));
                                            return;
                                        }
                                        name.setText(info.project().name());
                                        NumberFormat numbers =
                                                NumberFormat.getIntegerInstance(Locale.ENGLISH);
                                        requests.setText(numbers.format(info.project().count()));
                                        hosts.setText(numbers.format(info.hosts()));
                                        tabs.setText(numbers.format(info.repeaterTabs()));
                                        storage.setText(bytes(info.storage()));
                                        bodies.setText(bytes(info.bodyStorage()));
                                        workspace.setText(bytes(info.workspaceStorage()));
                                        created.setText(timestamp(info.project().created()));
                                        lastRequest.setText(
                                                info.lastRequest() < 0
                                                        ? getContext()
                                                                .getString(
                                                                        R.string
                                                                                .project_info_no_requests)
                                                        : timestamp(info.lastRequest()));
                                        status.setText(
                                                getContext()
                                                        .getString(
                                                                R.string.project_info_updated,
                                                                DateFormat.getTimeInstance(
                                                                                DateFormat.MEDIUM,
                                                                                Locale.ENGLISH)
                                                                        .format(
                                                                                new Date(
                                                                                        info
                                                                                                .measuredAt()))));
                                    }));
        } catch (Exception error) {
            loading = false;
            refresh.setEnabled(true);
            status.setText(R.string.project_info_failed);
            status.setTextColor(color(androidx.appcompat.R.attr.colorError));
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        generation++;
        if (pending != null) pending.cancel(false);
        super.onDetachedFromWindow();
    }

    private String timestamp(long value) {
        Date moment = new Date(value);
        return date.format(moment) + "\n" + time.format(moment);
    }

    private String bytes(long size) {
        return android.text.format.Formatter.formatShortFileSize(getContext(), size);
    }

    private LinearLayout section(int title) {
        MaterialCardView card = new MaterialCardView(getContext());
        card.setCardElevation(0);
        card.setStrokeWidth(0);
        card.setRadius(dp(28));
        card.setCardBackgroundColor(
                color(com.google.android.material.R.attr.colorSurfaceContainerLow));
        LinearLayout body = new LinearLayout(getContext());
        body.setOrientation(VERTICAL);
        body.setPadding(dp(16), dp(16), dp(16), dp(16));
        var heading = text(getContext().getString(title), 18, true);
        heading.setTextAppearance(R.style.TextAppearance_Gingersnap_TitleMedium_Emphasized);
        body.addView(heading);
        gap(body, 8);
        card.addView(body);
        LayoutParams params = new LayoutParams(-1, -2);
        params.bottomMargin = dp(16);
        addView(card, params);
        return body;
    }

    private MaterialTextView stat(LinearLayout parent, int label, int id) {
        LinearLayout row = new LinearLayout(getContext());
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));
        MaterialTextView caption = text(getContext().getString(label), 14, false);
        caption.setPadding(0, 0, dp(12), 0);
        row.addView(caption, new LayoutParams(0, -2, 1));
        MaterialTextView value = text("—", 18, true);
        value.setId(id);
        value.setGravity(Gravity.END);
        row.addView(value, new LayoutParams(0, -2, 1));
        parent.addView(row, new LayoutParams(-1, -2));
        return value;
    }

    private MaterialTextView text(String value, int size, boolean bold) {
        MaterialTextView view = new MaterialTextView(getContext());
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(
                color(
                        bold
                                ? com.google.android.material.R.attr.colorOnSurface
                                : com.google.android.material.R.attr.colorOnSurfaceVariant));
        if (bold) view.setTypeface(view.getTypeface(), android.graphics.Typeface.BOLD);
        return view;
    }

    private void gap(LinearLayout parent, int size) {
        parent.addView(new View(getContext()), new LayoutParams(1, dp(size)));
    }

    private int color(int attr) {
        return MaterialColors.getColor(this, attr);
    }

    private int dp(int size) {
        return Math.round(size * getResources().getDisplayMetrics().density);
    }
}

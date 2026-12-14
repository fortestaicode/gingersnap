package io.frankheat.gingersnap;

import android.content.Context;
import android.view.*;
import android.widget.*;
import com.google.android.material.chip.Chip;
import java.util.*;
import java.util.function.Consumer;

/** Visible, individually removable criteria; absent entirely for the default view. */
@android.annotation.SuppressLint("ViewConstructor")
final class HistoryQueryBar extends HorizontalScrollView {
    private final LinearLayout row;
    private final Consumer<HistoryQuery> apply;
    private final Runnable edit, sort;
    private HistoryQuery shown;

    HistoryQueryBar(Context context, Consumer<HistoryQuery> apply, Runnable edit, Runnable sort) {
        super(context);
        this.apply = apply;
        this.edit = edit;
        this.sort = sort;
        setId(R.id.history_query_bar);
        setHorizontalScrollBarEnabled(false);
        row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        addView(row, new LayoutParams(-2, -2));
        setVisibility(GONE);
    }

    void render(HistoryQuery query) {
        HistoryQuery q = query.withText("");
        if (q.equals(shown)) return;
        shown = q;
        row.removeAllViews();
        if (q.sort != HistoryQuery.Sort.TIME || q.ascending) {
            var field =
                    q.sort == HistoryQuery.Sort.TIME
                            ? HistoryCardLayout.Field.DATE
                            : HistoryCardLayout.Field.valueOf(q.sort.name());
            String label =
                    getContext()
                            .getString(
                                    R.string.ux_sort_chip,
                                    getContext().getString(field.label),
                                    getContext()
                                            .getString(
                                                    q.ascending
                                                            ? R.string.history_ascending
                                                            : R.string.history_descending));
            chip(
                    label,
                    sort,
                    () ->
                            apply.accept(
                                    new HistoryQuery.Builder(shown)
                                            .order(HistoryQuery.Sort.TIME, false)
                                            .build()));
        }
        for (var filter : HistoryQueryPresentation.active(q))
            chip(
                    label(q, filter),
                    edit,
                    () -> apply.accept(HistoryQueryPresentation.remove(shown, filter)));
        setVisibility(row.getChildCount() == 0 ? GONE : VISIBLE);
    }

    private String label(HistoryQuery q, HistoryQueryPresentation.Filter filter) {
        return switch (filter) {
            case STATUS ->
                    String.join(
                            ", ",
                            new TreeSet<>(q.statusClasses)
                                    .stream()
                                            .map(
                                                    n ->
                                                            n == 0
                                                                    ? getContext()
                                                                            .getString(
                                                                                    R.string
                                                                                            .history_filter_no_response)
                                                                    : n + "xx")
                                            .toList());
            case TOOLS -> String.join(", ", new TreeSet<>(q.sources));
            case SHOW ->
                    getContext()
                            .getString(
                                    R.string.ux_show_extensions,
                                    String.join(", ", new TreeSet<>(q.showExtensions)));
            case HIDE ->
                    getContext()
                            .getString(
                                    R.string.ux_hide_extensions,
                                    String.join(", ", new TreeSet<>(q.hideExtensions)));
            case SCOPE -> getContext().getString(R.string.history_filter_scope);
            case CASE -> getContext().getString(R.string.history_filter_case);
            case NEGATIVE -> getContext().getString(R.string.history_filter_negative);
            case LOCATION ->
                    String.join(
                            ", ",
                            new TreeSet<>(q.parts)
                                    .stream()
                                            .map(
                                                    part ->
                                                            getContext()
                                                                    .getString(
                                                                            R.string.ux_search_area,
                                                                            getContext()
                                                                                    .getString(
                                                                                            part < 2
                                                                                                    ? R
                                                                                                            .string
                                                                                                            .ui_request
                                                                                                    : R
                                                                                                            .string
                                                                                                            .ui_response),
                                                                            getContext()
                                                                                    .getString(
                                                                                            part % 2
                                                                                                            == 0
                                                                                                    ? R
                                                                                                            .string
                                                                                                            .history_filter_headers
                                                                                                    : R
                                                                                                            .string
                                                                                                            .history_filter_body)))
                                            .toList());
            case HOST -> q.host;
            case METHOD -> q.method;
            case SOURCE -> q.source;
            case EXTENSION -> "." + q.extension;
            case STATUS_RANGE -> getContext().getString(R.string.history_field_status);
            case LENGTH -> getContext().getString(R.string.history_field_response_length);
            case TIME -> getContext().getString(R.string.history_field_response_time);
            case NODE -> getContext().getString(R.string.sitemap_title);
        };
    }

    private void chip(String label, Runnable click, Runnable remove) {
        Chip chip =
                new Chip(
                        new androidx.appcompat.view.ContextThemeWrapper(
                                getContext(), R.style.ThemeOverlay_Gingersnap_FilterChip));
        chip.setText(label);
        chip.setCheckable(false);
        chip.setChipStrokeWidth(0);
        chip.setShapeAppearanceModel(
                chip.getShapeAppearanceModel().toBuilder()
                        .setAllCornerSizes(24 * getResources().getDisplayMetrics().density)
                        .build());
        chip.setChipBackgroundColor(
                android.content.res.ColorStateList.valueOf(
                        com.google.android.material.color.MaterialColors.getColor(
                                this,
                                com.google.android.material.R.attr.colorSurfaceContainerHigh)));
        chip.setTextColor(
                com.google.android.material.color.MaterialColors.getColor(
                        this, com.google.android.material.R.attr.colorOnSurface));
        chip.setEnsureMinTouchTargetSize(true);
        chip.setMaxWidth(Math.round(240 * getResources().getDisplayMetrics().density));
        chip.setEllipsize(android.text.TextUtils.TruncateAt.END);
        chip.setCloseIconResource(R.drawable.ic_close);
        chip.setCloseIconVisible(true);
        chip.setCloseIconContentDescription(
                getContext().getString(R.string.ux_remove_criterion, label));
        chip.setOnClickListener(v -> click.run());
        chip.setOnCloseIconClickListener(v -> remove.run());
        var params = new LinearLayout.LayoutParams(-2, -2);
        params.setMarginEnd(Math.round(8 * getResources().getDisplayMetrics().density));
        row.addView(chip, params);
    }
}

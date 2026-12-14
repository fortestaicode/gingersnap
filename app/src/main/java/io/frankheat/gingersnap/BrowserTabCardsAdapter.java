package io.frankheat.gingersnap;

import android.content.res.ColorStateList;
import android.text.TextUtils;
import android.graphics.Bitmap;
import android.view.*;
import android.widget.*;
import androidx.annotation.NonNull;
import androidx.core.view.ViewCompat;
import androidx.recyclerview.widget.*;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.textview.MaterialTextView;
import java.util.List;

/** Renders tab cards and forwards actions; does not mutate tabs or own navigation windows. */
final class BrowserTabCardsAdapter extends RecyclerView.Adapter<BrowserTabCardsAdapter.TabHolder> {
    final RecyclerView list;

    private final android.content.Context context;
    private final ScreenWidgets widgets;
    private final java.util.function.Consumer<BrowserTabs.Tab> select, close;

    // Tabs mutate in place. Compare only what the card actually draws.
    private record Card(
            BrowserTabs.Tab tab,
            String title,
            boolean selected,
            boolean hasPage,
            Bitmap icon,
            Bitmap preview) {}

    BrowserTabCardsAdapter(
            android.content.Context context,
            RecyclerView list,
            java.util.function.Consumer<BrowserTabs.Tab> select,
            java.util.function.Consumer<BrowserTabs.Tab> close) {
        this.context = context;
        this.list = list;
        this.widgets = new ScreenWidgets(context);
        this.select = select;
        this.close = close;
    }

    private List<Card> items = List.of();

    void update(List<BrowserTabs.Tab> current, BrowserTabs.Tab selected) {
        List<Card> previous = items;
        List<Card> next = new java.util.ArrayList<>(current.size());
        for (var tab : current)
            next.add(
                    new Card(tab, title(tab), tab == selected, tab.hasPage, tab.icon, tab.preview));
        if (previous.equals(next)) return;
        // A swiped card must be removed at its own position even if selection changes too.
        var changes =
                DiffUtil.calculateDiff(
                        new DiffUtil.Callback() {
                            public int getOldListSize() {
                                return previous.size();
                            }

                            public int getNewListSize() {
                                return next.size();
                            }

                            public boolean areItemsTheSame(int oldIndex, int newIndex) {
                                return previous.get(oldIndex).tab() == next.get(newIndex).tab();
                            }

                            public boolean areContentsTheSame(int oldIndex, int newIndex) {
                                return previous.get(oldIndex).equals(next.get(newIndex));
                            }

                            public Object getChangePayload(int oldIndex, int newIndex) {
                                return "card";
                            }
                        });
        items = next;
        changes.dispatchUpdatesTo(this);
    }

    @NonNull
    public TabHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
        MaterialCardView card = widgets.card();
        card.setCardBackgroundColor(
                color(com.google.android.material.R.attr.colorSurfaceContainerLowest));
        card.setRadius(dp(16));
        card.setCardElevation(0);
        card.setUseCompatPadding(false);
        card.setPreventCornerOverlap(false);
        card.setContentPadding(0, 0, 0, 0);
        card.setClipToOutline(true);
        card.setLayoutParams(margins(-1, tabCardHeight(list), 4, 6));
        card.setClickable(true);
        card.setFocusable(true);
        LinearLayout body = widgets.column(0);
        LinearLayout top = widgets.row();
        top.setPadding(dp(8), 0, 0, 0);
        ImageView icon = new ImageView(context);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        top.addView(icon, new LinearLayout.LayoutParams(dp(16), dp(16)));
        MaterialTextView title = widgets.text("", 12, false);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setIncludeFontPadding(false);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(0, -2, 1);
        titleParams.setMarginStart(dp(6));
        top.addView(title, titleParams);
        MaterialButton close =
                widgets.iconButton(getString(R.string.tabs_close), R.drawable.ic_close, () -> {});
        close.setIconSize(dp(20));
        top.addView(close);
        body.addView(top, new LinearLayout.LayoutParams(-1, dp(48)));
        FrameLayout viewport = new FrameLayout(context);
        viewport.setBackgroundColor(
                color(com.google.android.material.R.attr.colorSurfaceContainerLow));
        body.addView(viewport, new LinearLayout.LayoutParams(-1, 0, 1));
        ImageView preview = new ImageView(context);
        preview.setScaleType(ImageView.ScaleType.CENTER_CROP);
        preview.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        viewport.addView(preview, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout placeholder = widgets.column(12);
        placeholder.setGravity(Gravity.CENTER);
        ImageView fallback = new ImageView(context);
        fallback.setImageResource(R.drawable.ic_browser);
        fallback.setImageTintList(
                ColorStateList.valueOf(
                        color(com.google.android.material.R.attr.colorOnSurfaceVariant)));
        placeholder.addView(fallback, new LinearLayout.LayoutParams(dp(32), dp(32)));
        MaterialTextView hint = widgets.text("", 12, false);
        hint.setGravity(Gravity.CENTER);
        widgets.gap(placeholder, 8);
        placeholder.addView(hint);
        viewport.addView(placeholder, new FrameLayout.LayoutParams(-1, -1));
        card.addView(body, new FrameLayout.LayoutParams(-1, -1));
        return new TabHolder(card, title, hint, icon, close, preview, placeholder);
    }

    public void onBindViewHolder(@NonNull TabHolder holder, int position) {
        ViewGroup.LayoutParams size = holder.card.getLayoutParams();
        int height = tabCardHeight(list);
        if (size.height != height) {
            size.height = height;
            holder.card.setLayoutParams(size);
        }
        Card card = items.get(position);
        BrowserTabs.Tab entry = card.tab();
        boolean selected = card.selected();
        holder.card.setStrokeWidth(dp(selected ? 3 : 1));
        holder.card.setStrokeColor(
                selected
                        ? color(androidx.appcompat.R.attr.colorPrimary)
                        : color(com.google.android.material.R.attr.colorOutlineVariant));
        holder.card.setSelected(selected);
        holder.title.setText(card.title());
        holder.hint.setText(card.hasPage() ? R.string.tabs_preview_unavailable : R.string.tabs_new);
        holder.preview.setImageBitmap(card.preview());
        holder.preview.setVisibility(card.preview() == null ? View.GONE : View.VISIBLE);
        holder.placeholder.setVisibility(card.preview() == null ? View.VISIBLE : View.GONE);
        if (card.icon() != null) {
            holder.icon.setImageTintList(null);
            holder.icon.setImageBitmap(card.icon());
        } else {
            holder.icon.setImageResource(R.drawable.ic_browser);
            holder.icon.setImageTintList(
                    ColorStateList.valueOf(
                            color(com.google.android.material.R.attr.colorOnSurfaceVariant)));
        }
        holder.card.setTag("select:" + entry.id);
        holder.card.setContentDescription(
                getString(R.string.tabs_switch_to, card.title())
                        + (selected ? ", " + getString(R.string.tabs_current) : ""));
        ViewCompat.setStateDescription(
                holder.card, selected ? getString(R.string.tabs_current) : null);
        holder.card.setOnClickListener(v -> select.accept(entry));
        holder.close.setTag("close:" + entry.id);
        holder.close.setContentDescription(getString(R.string.tabs_close_named, card.title()));
        holder.close.setOnClickListener(v -> close.accept(entry));
    }

    public int getItemCount() {
        return items.size();
    }

    private int tabCardHeight(RecyclerView list) {
        int width = list.getMeasuredWidth() - list.getPaddingLeft() - list.getPaddingRight();
        if (width <= 0) width = dp(context.getResources().getConfiguration().screenWidthDp - 40);
        int columns =
                list.getLayoutManager() instanceof GridLayoutManager grid
                        ? grid.getSpanCount()
                        : gridColumns(context, width);
        return dp(48) + Math.round(Math.max(1, width / columns - dp(8)) * 1.15f);
    }

    static final class TabHolder extends RecyclerView.ViewHolder {
        final MaterialCardView card;
        final MaterialTextView title, hint;
        final ImageView icon, preview;
        final MaterialButton close;
        final View placeholder;

        TabHolder(
                MaterialCardView card,
                MaterialTextView title,
                MaterialTextView hint,
                ImageView icon,
                MaterialButton close,
                ImageView preview,
                View placeholder) {
            super(card);
            this.card = card;
            this.title = title;
            this.hint = hint;
            this.icon = icon;
            this.close = close;
            this.preview = preview;
            this.placeholder = placeholder;
        }
    }

    private String getString(int id, Object... args) {
        return context.getString(id, args);
    }

    private int dp(int value) {
        return widgets.dp(value);
    }

    private int color(int attr) {
        return widgets.color(attr);
    }

    private String title(BrowserTabs.Tab tab) {
        return tab.title.isBlank()
                ? (tab.url.isBlank() ? getString(R.string.tabs_new) : tab.url)
                : tab.title;
    }

    private LinearLayout.LayoutParams margins(int width, int height, int horizontal, int vertical) {
        var params = new LinearLayout.LayoutParams(width, height);
        params.setMargins(dp(horizontal), dp(vertical), dp(horizontal), dp(vertical));
        return params;
    }

    static int gridColumns(android.content.Context context, int pixels) {
        float width = pixels / context.getResources().getDisplayMetrics().density;
        return width >= 840 ? 4 : width >= 600 ? 3 : 2;
    }
}

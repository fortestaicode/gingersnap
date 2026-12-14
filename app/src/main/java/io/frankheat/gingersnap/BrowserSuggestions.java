package io.frankheat.gingersnap;

import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.os.*;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.*;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.textview.MaterialTextView;
import java.util.*;
import java.util.function.Consumer;

/** Local suggestions only: typing never makes a network request. */
final class BrowserSuggestions extends LinearLayout {
    private record Item(
            String title,
            String subtitle,
            String value,
            int icon,
            Bitmap favicon,
            boolean heading) {}

    private final AppCompatActivity activity;
    private final BrowserLibrary library;
    private final BrowserPreferences prefs;
    private final Consumer<String> open, refine;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final SuggestionsAdapter adapter = new SuggestionsAdapter();
    private final MaterialTextView empty;
    private Runnable pending;
    private long generation;

    BrowserSuggestions(
            AppCompatActivity activity,
            BrowserLibrary library,
            BrowserPreferences prefs,
            Consumer<String> open,
            Consumer<String> refine) {
        super(activity);
        this.activity = activity;
        this.library = library;
        this.prefs = prefs;
        this.open = open;
        this.refine = refine;
        setOrientation(VERTICAL);
        setId(R.id.browser_suggestions);
        setVisibility(GONE);
        RecyclerView list = new RecyclerView(activity);
        list.setLayoutManager(new LinearLayoutManager(activity));
        list.setAdapter(adapter);
        list.setItemAnimator(null);
        addView(list, new LayoutParams(-1, 0, 1));
        empty = new MaterialTextView(activity);
        empty.setText(R.string.browser_suggestions_empty);
        empty.setTextSize(14);
        empty.setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant));
        empty.setPadding(dp(24), dp(24), dp(24), dp(24));
        addView(empty, 0);
    }

    void show() {
        setVisibility(VISIBLE);
        update("");
    }

    void hide() {
        setVisibility(GONE);
        generation++;
        if (pending != null) handler.removeCallbacks(pending);
        pending = null;
        if (!adapter.items.isEmpty()) {
            int count = adapter.items.size();
            adapter.items = List.of();
            adapter.notifyItemRangeRemoved(0, count);
        }
    }

    void update(String text) {
        String query = text.trim();
        long version = ++generation;
        if (pending != null) handler.removeCallbacks(pending);
        pending =
                () -> {
                    pending = null;
                    library.suggestions(query)
                            .whenComplete(
                                    (results, error) ->
                                            activity.runOnUiThread(
                                                    () -> {
                                                        if (activity.isDestroyed()
                                                                || version != generation
                                                                || getVisibility() != VISIBLE)
                                                            return;
                                                        showResults(query, results);
                                                    }));
                };
        handler.postDelayed(pending, query.isEmpty() ? 0 : 120);
    }

    private void showResults(String query, BrowserLibrary.Suggestions results) {
        List<Item> items = new ArrayList<>();
        if (!query.isEmpty()) {
            var engine = prefs.searchEngine();
            String subtitle = activity.getString(R.string.browser_search_with, engine.label);
            try {
                if (!BrowserAddress.resolve(query, engine).equals(engine.search(query)))
                    subtitle = activity.getString(R.string.ui_open_address);
            } catch (java.io.IOException ignored) {
                // Keep the search suggestion while the user is typing an incomplete URL.
            }
            items.add(new Item(query, subtitle, query, R.drawable.ic_search, null, false));
        }
        if (results != null && !results.searches().isEmpty()) {
            items.add(heading(R.string.browser_recent_searches));
            for (String term : results.searches())
                items.add(new Item(term, "", term, R.drawable.ic_history, null, false));
        }
        if (results != null && !results.pages().isEmpty()) {
            items.add(
                    heading(
                            query.isEmpty()
                                    ? R.string.browser_frequent_pages
                                    : R.string.browser_history));
            for (var page : results.pages())
                items.add(
                        new Item(
                                page.title(),
                                page.url(),
                                page.url(),
                                R.drawable.ic_browser,
                                page.favicon(),
                                false));
        }
        var previous = adapter.items;
        adapter.items = items;
        ScreenWidgets.updateRows(adapter, previous, items);
        empty.setVisibility(items.isEmpty() ? VISIBLE : GONE);
    }

    private Item heading(int text) {
        return new Item(activity.getString(text), "", "", 0, null, true);
    }

    private final class SuggestionsAdapter extends RecyclerView.Adapter<Holder> {
        List<Item> items = List.of();

        public Holder onCreateViewHolder(ViewGroup parent, int type) {
            LinearLayout line = new LinearLayout(activity);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setPadding(dp(16), dp(8), dp(4), dp(8));
            line.setLayoutParams(new RecyclerView.LayoutParams(-1, -2));
            ImageView icon = new ImageView(activity);
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            icon.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            LayoutParams imageParams = new LayoutParams(dp(24), dp(24));
            imageParams.setMarginEnd(dp(16));
            line.addView(icon, imageParams);
            LinearLayout labels = new LinearLayout(activity);
            labels.setOrientation(VERTICAL);
            MaterialTextView title = new MaterialTextView(activity),
                    subtitle = new MaterialTextView(activity);
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            subtitle.setSingleLine(true);
            subtitle.setEllipsize(TextUtils.TruncateAt.END);
            subtitle.setTextSize(12);
            subtitle.setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant));
            labels.addView(title);
            labels.addView(subtitle);
            line.addView(labels, new LayoutParams(0, -2, 1));
            MaterialButton refine =
                    new MaterialButton(
                            new androidx.appcompat.view.ContextThemeWrapper(
                                    activity, R.style.ThemeOverlay_Gingersnap_TextButton));
            refine.setIconResource(R.drawable.ic_refine);
            refine.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
            refine.setIconPadding(0);
            refine.setPadding(dp(12), 0, dp(12), 0);
            refine.setMinWidth(0);
            refine.setMinimumWidth(0);
            line.addView(refine, new LayoutParams(dp(48), dp(48)));
            return new Holder(line, title, subtitle, icon, refine);
        }

        public void onBindViewHolder(Holder holder, int position) {
            Item item = items.get(position);
            holder.title.setText(item.title);
            holder.title.setTextSize(item.heading ? 12 : 16);
            holder.title.setTextColor(
                    color(
                            item.heading
                                    ? com.google.android.material.R.attr.colorOnSurfaceVariant
                                    : com.google.android.material.R.attr.colorOnSurface));
            holder.subtitle.setText(item.subtitle);
            holder.subtitle.setVisibility(item.subtitle.isEmpty() ? GONE : VISIBLE);
            holder.icon.setVisibility(item.heading ? GONE : VISIBLE);
            holder.refine.setVisibility(item.heading ? GONE : VISIBLE);
            holder.line.setMinimumHeight(dp(item.heading ? 36 : 64));
            holder.line.setClickable(!item.heading);
            holder.line.setFocusable(!item.heading);
            if (!item.heading) {
                if (item.favicon != null) {
                    holder.icon.setImageTintList(null);
                    holder.icon.setImageBitmap(item.favicon);
                } else {
                    holder.icon.setImageResource(item.icon);
                    holder.icon.setImageTintList(
                            ColorStateList.valueOf(
                                    color(
                                            com.google.android.material.R.attr
                                                    .colorOnSurfaceVariant)));
                }
                holder.line.setContentDescription(
                        activity.getString(R.string.browser_open_suggestion, item.title));
                holder.line.setOnClickListener(v -> open.accept(item.value));
                holder.refine.setContentDescription(
                        activity.getString(R.string.browser_refine_suggestion, item.title));
                holder.refine.setOnClickListener(v -> refine.accept(item.value));
                android.util.TypedValue ripple = new android.util.TypedValue();
                activity.getTheme()
                        .resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
                holder.line.setBackgroundResource(ripple.resourceId);
            } else {
                holder.line.setOnClickListener(null);
                holder.line.setClickable(false);
                holder.line.setBackground(null);
                holder.line.setContentDescription(null);
            }
        }

        public int getItemCount() {
            return items.size();
        }
    }

    private static final class Holder extends RecyclerView.ViewHolder {
        final LinearLayout line;
        final MaterialTextView title, subtitle;
        final ImageView icon;
        final MaterialButton refine;

        Holder(
                LinearLayout line,
                MaterialTextView title,
                MaterialTextView subtitle,
                ImageView icon,
                MaterialButton refine) {
            super(line);
            this.line = line;
            this.title = title;
            this.subtitle = subtitle;
            this.icon = icon;
            this.refine = refine;
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private int color(int attr) {
        return com.google.android.material.color.MaterialColors.getColor(activity, attr, 0);
    }
}

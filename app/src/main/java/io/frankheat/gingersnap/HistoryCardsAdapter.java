package io.frankheat.gingersnap;

import android.view.*;
import android.widget.*;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.*;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.textview.MaterialTextView;
import java.text.SimpleDateFormat;
import java.util.*;
import static io.frankheat.gingersnap.ProxyEngine.Exchange;

/** History card rendering only; all mutations and navigation are screen actions. */
final class HistoryCardsAdapter
        extends androidx.recyclerview.widget.ListAdapter<Exchange, HistoryCardsAdapter.Holder> {
    private final android.content.Context context;
    private final AppSettings preferences;
    private final ScreenWidgets widgets;
    private final Actions actions;
    private Set<HistoryCardLayout.Field> fields;

    interface Actions {
        void click(Exchange exchange);

        void select(Exchange exchange);

        void send(Exchange exchange);

        boolean selecting();

        boolean selected(String id);
    }

    private String getString(int id, Object... args) {
        return context.getString(id, args);
    }

    private final SimpleDateFormat date = new SimpleDateFormat("MMM d, HH:mm:ss", Locale.ENGLISH);

    HistoryCardsAdapter(android.content.Context context, AppSettings preferences, Actions actions) {
        super(
                new DiffUtil.ItemCallback<Exchange>() {
                    @Override
                    public boolean areItemsTheSame(@NonNull Exchange a, @NonNull Exchange b) {
                        return a.id().equals(b.id());
                    }

                    @Override
                    public boolean areContentsTheSame(@NonNull Exchange a, @NonNull Exchange b) {
                        return sameHistoryRow(a, b);
                    }
                });
        this.context = context;
        this.preferences = preferences;
        this.actions = actions;
        widgets = new ScreenWidgets(context);
        fields = preferences.historyFields();
    }

    void layout(Set<HistoryCardLayout.Field> selected) {
        if (!fields.equals(selected)) {
            fields = Set.copyOf(selected);
            notifyItemRangeChanged(0, getItemCount());
        }
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        MaterialCardView card = widgets.card();
        card.setStrokeWidth(0);
        card.setRadius(widgets.dp(20));
        card.setClickable(true);
        card.setFocusable(true);
        LinearLayout body = widgets.column(14);
        MaterialTextView id = widgets.text("", 12, false),
                timestamp = widgets.text("", 12, false),
                method = widgets.text("", 13, true),
                host = widgets.text("", 14, true),
                status = widgets.text("", 12, true),
                path = widgets.text("", 14, false),
                meta = widgets.text("", 12, false);
        path.setMaxLines(2);
        path.setEllipsize(android.text.TextUtils.TruncateAt.END);
        host.setSingleLine(true);
        host.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        method.setSingleLine(true);
        status.setMaxLines(2);
        status.setMaxWidth(widgets.dp(100));
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        status.setGravity(Gravity.END);
        method.setId(R.id.history_card_method);
        host.setId(R.id.history_card_host);
        status.setId(R.id.history_card_status);
        LinearLayout first = widgets.row();
        first.setId(R.id.history_card_first_line);
        id.setId(R.id.history_card_id);
        id.setSingleLine(true);
        timestamp.setId(R.id.history_card_date);
        timestamp.setSingleLine(true);
        timestamp.setEllipsize(android.text.TextUtils.TruncateAt.END);
        first.addView(id, new LinearLayout.LayoutParams(-2, -2));
        first.addView(timestamp, new LinearLayout.LayoutParams(0, -2, 1));
        var firstParams = new LinearLayout.LayoutParams(-1, -2);
        firstParams.bottomMargin = widgets.dp(8);
        body.addView(first, firstParams);
        LinearLayout summary = widgets.row();
        summary.addView(method, new LinearLayout.LayoutParams(-2, -2));
        var hostParams = new LinearLayout.LayoutParams(0, -2, 1);
        hostParams.setMargins(widgets.dp(8), 0, widgets.dp(8), 0);
        summary.addView(host, hostParams);
        summary.addView(status, new LinearLayout.LayoutParams(-2, -2));
        var summaryParams = new LinearLayout.LayoutParams(-1, -2);
        summaryParams.bottomMargin = widgets.dp(4);
        body.addView(summary, summaryParams);
        var pathParams = new LinearLayout.LayoutParams(-1, -2);
        pathParams.bottomMargin = widgets.dp(8);
        body.addView(path, pathParams);
        body.addView(meta);
        card.addView(body);
        HistorySwipeCard swipe = new HistorySwipeCard(context, card);
        var params = new RecyclerView.LayoutParams(-1, -2);
        params.bottomMargin = widgets.dp(8);
        swipe.setLayoutParams(params);
        return new Holder(
                swipe, card, first, id, timestamp, summary, method, host, status, path, meta);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder holder, int position) {
        Exchange x = getItem(position);
        ((HistorySwipeCard) holder.itemView).bind(() -> actions.send(x));
        boolean showId = fields.contains(HistoryCardLayout.Field.ID) && x.sequenceNumber() > 0;
        holder.id.setText(
                showId
                        ? getString(R.string.history_id_value, Long.toString(x.sequenceNumber()))
                        : "");
        holder.id.setVisibility(showId ? View.VISIBLE : View.GONE);
        boolean showDate = fields.contains(HistoryCardLayout.Field.DATE);
        holder.date.setText(showDate ? date.format(new Date(x.time())) : "");
        holder.date.setVisibility(showDate ? View.VISIBLE : View.GONE);
        holder.date.setPadding(showId && showDate ? widgets.dp(12) : 0, 0, 0, 0);
        holder.first.setVisibility(showId || showDate ? View.VISIBLE : View.GONE);
        boolean showMethod = fields.contains(HistoryCardLayout.Field.METHOD),
                showHost = fields.contains(HistoryCardLayout.Field.HOST),
                showStatus = fields.contains(HistoryCardLayout.Field.STATUS);
        holder.method.setText(x.request().method());
        holder.method.setVisibility(showMethod ? View.VISIBLE : View.GONE);
        holder.host.setText(x.request().uri().getHost());
        holder.host.setVisibility(showHost ? View.VISIBLE : View.INVISIBLE);
        holder.status.setText(
                x.response() == null ? x.state() : Integer.toString(x.response().status()));
        holder.status.setVisibility(showStatus ? View.VISIBLE : View.GONE);
        holder.summary.setVisibility(
                showMethod || showHost || showStatus ? View.VISIBLE : View.GONE);
        var hostParams = (LinearLayout.LayoutParams) holder.host.getLayoutParams();
        hostParams.setMarginStart(showMethod ? widgets.dp(8) : 0);
        hostParams.setMarginEnd(showStatus ? widgets.dp(8) : 0);
        holder.host.setLayoutParams(hostParams);
        boolean syntax = preferences.messageTheme() != AppSettings.MessageTheme.PLAIN;
        holder.method.setTextColor(
                widgets.color(
                        syntax
                                ? androidx.appcompat.R.attr.colorPrimary
                                : com.google.android.material.R.attr.colorOnSurface));
        holder.status.setTextColor(
                widgets.color(
                        syntax
                                        && (x.response() != null && x.response().status() >= 400
                                                || x.state().equals("Error"))
                                ? androidx.appcompat.R.attr.colorError
                                : com.google.android.material.R.attr.colorOnSurface));
        String path = HistoryCardLayout.path(x.request().uri(), fields);
        holder.path.setText(path);
        holder.path.setVisibility(path.isEmpty() ? View.GONE : View.VISIBLE);
        List<String> details = new ArrayList<>();
        if (fields.contains(HistoryCardLayout.Field.SOURCE) && !x.source().isBlank())
            details.add(x.source());
        if (fields.contains(HistoryCardLayout.Field.RESPONSE_TIME))
            details.add(x.durationMs() + " ms");
        if (!x.error().isEmpty()) details.add(x.state());
        String extension = HistoryCardLayout.extension(x.request().uri());
        if (fields.contains(HistoryCardLayout.Field.EXTENSION) && !extension.isEmpty())
            details.add(getString(R.string.history_extension_value, extension));
        if (fields.contains(HistoryCardLayout.Field.RESPONSE_LENGTH) && x.response() != null)
            details.add(
                    x.responseBytes() < 0
                            ? getString(R.string.history_length_unavailable)
                            : widgets.size(x.responseBytes()));
        holder.meta.setText(String.join("  ·  ", details));
        holder.meta.setVisibility(details.isEmpty() ? View.GONE : View.VISIBLE);
        holder.itemView.setOnClickListener(
                v -> {
                    actions.click(x);
                });
        holder.itemView.setOnLongClickListener(
                v -> {
                    actions.select(x);
                    return true;
                });
        bindSelection(holder, x);
        androidx.core.view.ViewCompat.replaceAccessibilityAction(
                holder.card,
                androidx.core.view.accessibility.AccessibilityNodeInfoCompat
                        .AccessibilityActionCompat.ACTION_LONG_CLICK,
                getString(R.string.history_select_request),
                (v, args) -> {
                    actions.select(x);
                    return true;
                });
    }

    private void bindSelection(Holder holder, Exchange exchange) {
        boolean selected = actions.selected(exchange.id());
        holder.card.setSelected(selected);
        holder.card.setStrokeWidth(selected ? widgets.dp(2) : 0);
        holder.card.setStrokeColor(widgets.color(androidx.appcompat.R.attr.colorPrimary));
        holder.card.setCardBackgroundColor(
                widgets.color(
                        selected
                                ? com.google.android.material.R.attr.colorPrimaryContainer
                                : com.google.android.material.R.attr.colorSurfaceContainerLow));
        ((HistorySwipeCard) holder.itemView).selectionMode(actions.selecting());
    }

    @Override
    public void onBindViewHolder(
            @NonNull Holder holder, int position, @NonNull List<Object> payloads) {
        if (!payloads.isEmpty() && payloads.stream().allMatch("selection"::equals))
            bindSelection(holder, getItem(position));
        else onBindViewHolder(holder, position);
    }

    private static boolean sameHistoryRow(Exchange a, Exchange b) {
        return a.time() == b.time()
                && a.sequenceNumber() == b.sequenceNumber()
                && a.durationMs() == b.durationMs()
                && a.responseBytes() == b.responseBytes()
                && a.source().equals(b.source())
                && a.state().equals(b.state())
                && a.error().equals(b.error())
                && a.request().method().equals(b.request().method())
                && a.request().uri().equals(b.request().uri())
                && (a.response() == null
                        ? b.response() == null
                        : b.response() != null && a.response().status() == b.response().status());
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final MaterialCardView card;
        final View first, summary;
        final MaterialTextView id, date, method, host, status, path, meta;

        Holder(
                View item,
                MaterialCardView card,
                View first,
                MaterialTextView id,
                MaterialTextView date,
                View summary,
                MaterialTextView method,
                MaterialTextView host,
                MaterialTextView status,
                MaterialTextView path,
                MaterialTextView meta) {
            super(item);
            this.card = card;
            this.first = first;
            this.id = id;
            this.date = date;
            this.summary = summary;
            this.method = method;
            this.host = host;
            this.status = status;
            this.path = path;
            this.meta = meta;
        }
    }
}

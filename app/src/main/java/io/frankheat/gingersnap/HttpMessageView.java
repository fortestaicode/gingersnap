package io.frankheat.gingersnap;

import android.content.Context;
import android.view.*;
import android.widget.*;
import androidx.recyclerview.widget.*;
import com.google.android.material.button.MaterialButton;
import java.util.concurrent.*;
import static io.frankheat.gingersnap.HttpCodec.*;

/** Inline message view with shared find controls and virtualized scrolling through the complete body. */
@android.annotation.SuppressLint({"ViewConstructor", "WrongConstant"})
final class HttpMessageView extends LinearLayout {
    private static final ThreadPoolExecutor FORMAT =
            (ThreadPoolExecutor)
                    Executors.newFixedThreadPool(
                            2,
                            r -> {
                                Thread t = new Thread(r, "gingersnap-message-view");
                                t.setDaemon(true);
                                return t;
                            });
    private HttpMessageDocument.Mode mode = HttpMessageDocument.Mode.PRETTY;

    record Scroll(int position, int offset) {}

    private Scroll nextScroll;
    private Runnable modeChanged = () -> {};
    private boolean inlineFind = true;
    private boolean bodyOnly;
    private Request request;
    private Response response;
    private String fallback = "";
    private View inlineHeader;
    private java.util.function.IntSupplier headerLine;
    private int headerLines;
    private final MessageFindBar find;
    private final MaterialButton findButton;
    private MessageMatches found;
    private int foundAt = -1, findBase;
    private HttpMessageDocument document = HttpMessageDocument.text("");
    private final TextView captureNotice;
    private final RecyclerView list;
    private final MaterialButton options;
    private final Adapter adapter = new Adapter();
    private final int rawId;
    private long revision, scrollGeneration;
    private Future<?> work;

    HttpMessageView(Context context, int rawId) {
        super(context);
        this.rawId = rawId;
        setOrientation(VERTICAL);
        captureNotice = new com.google.android.material.textview.MaterialTextView(context);
        captureNotice.setTextSize(13);
        captureNotice.setTextColor(
                com.google.android.material.color.MaterialColors.getColor(
                        this, com.google.android.material.R.attr.colorOnSurfaceVariant));
        captureNotice.setPadding(dp(12), dp(8), dp(12), dp(8));
        captureNotice.setVisibility(GONE);
        addView(captureNotice);
        LinearLayout bar = new LinearLayout(context);
        bar.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(12), dp(2), dp(12), dp(2));
        options =
                new MaterialButton(
                        new androidx.appcompat.view.ContextThemeWrapper(
                                context, R.style.ThemeOverlay_Gingersnap_TextButton));
        options.setId(
                rawId == R.id.exchange_raw
                        ? R.id.exchange_display_options
                        : rawId == R.id.exchange_response
                                ? R.id.exchange_response_display_options
                                : rawId == R.id.repeater_response
                                        ? R.id.repeater_display_options
                                        : rawId == R.id.repeater_request
                                                ? R.id.repeater_request_display_options
                                                : rawId == R.id.intercept_request
                                                        ? R.id.intercept_display_options
                                                        : View.generateViewId());
        options.setText(mode.label);
        options.setAllCaps(false);
        options.setIconResource(R.drawable.ic_down);
        options.setIconGravity(MaterialButton.ICON_GRAVITY_END);
        updateModeDescription();
        bar.addView(options);
        addView(bar);
        options.setOnClickListener(
                v -> {
                    androidx.appcompat.widget.PopupMenu menu = EditorMenu.popup(options);
                    for (var value : HttpMessageDocument.Mode.values())
                        menu.getMenu()
                                .add(0, value.ordinal(), value.ordinal(), value.label)
                                .setCheckable(true)
                                .setChecked(mode == value);
                    if (!inlineFind) {
                        androidx.core.view.MenuCompat.setGroupDividerEnabled(menu.getMenu(), true);
                        menu.getMenu().add(1, R.id.message_find_button, 10, R.string.message_find);
                    }
                    menu.setOnMenuItemClickListener(
                            item -> {
                                if (item.getItemId() == R.id.message_find_button) {
                                    findBar().toggle();
                                    return true;
                                }
                                mode = HttpMessageDocument.Mode.values()[item.getItemId()];
                                options.setText(mode.label);
                                updateModeDescription();
                                modeChanged.run();
                                render();
                                return true;
                            });
                    menu.show();
                });
        list = new RecyclerView(context);
        list.setId(
                rawId == R.id.exchange_raw
                        ? R.id.exchange_message_list
                        : rawId == R.id.exchange_response
                                ? R.id.exchange_response_message_list
                                : rawId == R.id.repeater_response
                                        ? R.id.repeater_message_list
                                        : View.generateViewId());
        list.setLayoutManager(new LinearLayoutManager(context));
        list.setAdapter(adapter);
        list.setItemAnimator(null);
        list.addOnScrollListener(
                new RecyclerView.OnScrollListener() {
                    public void onScrolled(RecyclerView recycler, int dx, int dy) {
                        if (found != null) findHighlight(found, foundAt, findBase);
                    }
                });
        list.addItemDecoration(
                new RecyclerView.ItemDecoration() {
                    @Override
                    public void onDraw(
                            android.graphics.Canvas canvas,
                            RecyclerView parent,
                            RecyclerView.State state) {
                        if (parent.getChildCount() > 0
                                && parent.getChildAt(0) instanceof NumberedMessageTextView text)
                            text.drawGutterBackground(canvas, parent.getHeight());
                    }
                });
        {
            boolean dark =
                    (getResources().getConfiguration().uiMode
                                    & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                            == android.content.res.Configuration.UI_MODE_NIGHT_YES;
            int background =
                    new AppSettings(context).messageTheme() == AppSettings.MessageTheme.PLAIN
                            ? com.google.android.material.color.MaterialColors.getColor(
                                    context,
                                    com.google.android.material.R.attr.colorSurface,
                                    "Material theme required")
                            : new HttpTheme(dark).background;
            list.setBackgroundColor(background);
            list.setPadding(0, dp(8), 0, dp(8));
            list.setClipToPadding(false);
            int foreground =
                    com.google.android.material.color.MaterialColors.getColor(
                            context,
                            com.google.android.material.R.attr.colorOnSurface,
                            "Material theme required");
            options.setTextColor(controlColors(foreground));
            options.setIconTint(controlColors(foreground));
        }
        addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        find =
                new MessageFindBar(
                        context,
                        new MessageFindBar.Target() {
                            public CharSequence snapshot() {
                                return searchText();
                            }

                            public void highlight(MessageMatches matches, int current) {
                                findHighlight(matches, current, 0);
                            }

                            public void reveal(int start, int length) {
                                revealMatch(start);
                            }
                        });
        addView(find, new LayoutParams(-1, -2));
        findButton =
                new MaterialButton(
                        new androidx.appcompat.view.ContextThemeWrapper(
                                context, R.style.ThemeOverlay_Gingersnap_TextButton));
        findButton.setId(R.id.message_find_button);
        findButton.setText("");
        findButton.setIconResource(R.drawable.ic_search);
        findButton.setContentDescription(context.getString(R.string.message_find));
        findButton.setTooltipText(context.getString(R.string.message_find));
        findButton.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
        findButton.setIconPadding(0);
        findButton.setIconSize(dp(20));
        findButton.setPadding(dp(12), 0, dp(12), 0);
        findButton.setMinWidth(0);
        findButton.setMinimumWidth(0);
        findButton.setInsetTop(0);
        findButton.setInsetBottom(0);
        findButton.setOnClickListener(view -> find.toggle());
        bar.addView(findButton, new LayoutParams(dp(48), dp(48)));
    }

    void inlineFind(boolean value) {
        inlineFind = value;
        findButton.setVisibility(value ? VISIBLE : GONE);
    }

    void chooseMode(HttpMessageDocument.Mode value) {
        if (mode == value) return;
        mode = value;
        options.setText(mode.label);
        updateModeDescription();
        modeChanged.run();
        render();
    }

    void editorBottomInset(int extra) {
        int bottom = dp(8) + extra;
        if (list.getPaddingBottom() != bottom)
            list.setPadding(
                    list.getPaddingLeft(), list.getPaddingTop(), list.getPaddingRight(), bottom);
    }

    void onInteraction(Runnable action) {
        list.addOnItemTouchListener(
                new androidx.recyclerview.widget.RecyclerView.SimpleOnItemTouchListener() {
                    public boolean onInterceptTouchEvent(
                            androidx.recyclerview.widget.RecyclerView view,
                            android.view.MotionEvent event) {
                        if (event.getActionMasked() == android.view.MotionEvent.ACTION_DOWN)
                            action.run();
                        return false;
                    }
                });
    }

    MessageFindBar findBar() {
        return find;
    }

    View takeFindBar() {
        removeView(find);
        return find;
    }

    CharSequence searchText() {
        return document.searchText();
    }

    void findHighlight(MessageMatches matches, int current, int base) {
        if (matches == null) scrollGeneration++;
        found = matches;
        foundAt = current;
        findBase = base;
        for (int i = 0; i < list.getChildCount(); i++) {
            var holder = (Holder) list.getChildViewHolder(list.getChildAt(i));
            int position = holder.getBindingAdapterPosition();
            if (holder.text != null && position != RecyclerView.NO_POSITION)
                paintFind(holder.text, position - (inlineHeader == null ? 0 : 1));
        }
    }

    private void paintFind(TextView text, int part) {
        if (part >= 0 && part < document.count())
            MessageFindBar.highlight(text, findBase + document.chunkOffset(part), found, foundAt);
    }

    void revealMatch(int offset) {
        long ticket = ++scrollGeneration;
        int part = document.chunkAt(offset);
        MessageFindBar.scroll(
                list,
                part + (inlineHeader == null ? 0 : 1),
                Math.max(0, offset - document.chunkOffset(part)),
                () -> ticket == scrollGeneration);
    }

    void revealHeader(TextView text, int offset) {
        long ticket = ++scrollGeneration;
        var layout = (LinearLayoutManager) list.getLayoutManager();
        layout.scrollToPositionWithOffset(0, 0);
        list.postOnAnimation(
                new Runnable() {
                    int tries;

                    public void run() {
                        if (ticket != scrollGeneration) return;
                        if (text.isAttachedToWindow() && text.getLayout() != null) {
                            int line =
                                    text.getLayout()
                                            .getLineForOffset(Math.min(offset, text.length()));
                            layout.scrollToPositionWithOffset(
                                    0,
                                    Math.min(
                                            0,
                                            list.getHeight() / 3
                                                    - text.getLayout().getLineTop(line)));
                        } else if (++tries < 6) list.postOnAnimation(this);
                    }
                });
    }

    void editableHeader(View value, java.util.function.IntSupplier firstBodyLine) {
        if (inlineHeader == value) return;
        if (inlineHeader != null && inlineHeader.getParent() instanceof ViewGroup parent)
            parent.removeView(inlineHeader);
        inlineHeader = value;
        headerLine = firstBodyLine;
        headerLines = firstBodyLine == null ? 0 : firstBodyLine.getAsInt();
        if (value != null && value.getParent() instanceof ViewGroup parent)
            parent.removeView(value);
        adapter.notifyDataSetChanged();
    }

    void headerChanged() {
        if (inlineHeader == null || headerLine == null) return;
        int next = headerLine.getAsInt();
        if (next == headerLines) return;
        headerLines = next;
        post(
                () -> {
                    if (inlineHeader != null) adapter.notifyItemRangeChanged(1, document.count());
                });
    }

    private void updateModeDescription() {
        int description =
                switch (mode) {
                    case PRETTY -> R.string.message_pretty_description;
                    case RAW -> R.string.message_raw_description;
                    case HEX -> R.string.message_hex_description;
                };
        String text = getContext().getString(description);
        options.setContentDescription(text);
        androidx.appcompat.widget.TooltipCompat.setTooltipText(options, text);
    }

    View takeDisplayOptions() {
        var bar = (ViewGroup) options.getParent();
        removeView(bar);
        bar.setPadding(0, 0, 0, 0);
        options.setMinWidth(0);
        options.setMinimumWidth(0);
        options.setMinHeight(dp(48));
        options.setInsetTop(0);
        options.setInsetBottom(0);
        options.setPadding(dp(8), 0, dp(8), 0);
        options.setIconSize(dp(16));
        options.setIconPadding(dp(4));
        options.setTextSize(13);
        int foreground =
                com.google.android.material.color.MaterialColors.getColor(
                        getContext(),
                        com.google.android.material.R.attr.colorOnSurface,
                        "Material theme required");
        options.setTextColor(controlColors(foreground));
        options.setIconTint(controlColors(foreground));
        return bar;
    }

    Scroll scrollState() {
        var layout = (LinearLayoutManager) list.getLayoutManager();
        int position = layout.findFirstVisibleItemPosition();
        View first = layout.findViewByPosition(position);
        return new Scroll(
                Math.max(0, position), first == null ? 0 : first.getTop() - list.getPaddingTop());
    }

    void scrollToTop() {
        scrollGeneration++;
        nextScroll = null;
        list.stopScroll();
        ((LinearLayoutManager) list.getLayoutManager()).scrollToPositionWithOffset(0, 0);
    }

    void restoreScroll(Scroll state) {
        nextScroll = state;
    }

    HttpMessageDocument.Mode mode() {
        return mode;
    }

    void restoreMode(HttpMessageDocument.Mode value, Scroll scroll) {
        mode = value;
        nextScroll = scroll;
        options.setText(mode.label);
        updateModeDescription();
        render();
    }

    void onModeChanged(Runnable listener) {
        modeChanged = listener;
    }

    void requestBody(Request value) {
        bodyOnly = true;
        request = value;
        response = null;
        render();
    }

    void request(Request value) {
        bodyOnly = false;
        request = value;
        response = null;
        render();
    }

    void loading() {
        long current = ++revision;
        cancelWork();
        options.setEnabled(false);
        postDelayed(
                () -> {
                    if (current == revision)
                        setDocument(HttpMessageDocument.text("Loading message…"));
                },
                150);
    }

    void response(Response value, HttpMessageDocument.Mode selected, Scroll scroll) {
        mode = selected;
        nextScroll = scroll;
        options.setText(mode.label);
        updateModeDescription();
        response(value);
    }

    void response(Response value) {
        bodyOnly = false;
        response = value;
        request = null;
        render();
    }

    void responseBody(Response value) {
        bodyOnly = true;
        response = value;
        request = null;
        render();
    }

    void text(String value) {
        fallback = value;
        response = null;
        request = null;
        render();
    }

    private void render() {
        long current = ++revision;
        cancelWork();
        Request req = request;
        Response res = response;
        boolean body = bodyOnly;
        var selected = mode;
        Scroll restore = nextScroll;
        long scrollTicket = scrollGeneration;
        nextScroll = null;
        String notice =
                res != null
                        ? res.content().omission()
                        : req != null ? req.content().omission() : "";
        captureNotice.setText(notice);
        captureNotice.setVisibility(!notice.isEmpty() ? VISIBLE : GONE);
        options.setEnabled(req != null || res != null);
        if (req == null && res == null) {
            setDocument(HttpMessageDocument.text(fallback));
            return;
        }
        postDelayed(
                () -> {
                    if (current == revision && work != null && !work.isDone())
                        setDocument(HttpMessageDocument.text("Loading message…"));
                },
                150);
        work =
                FORMAT.submit(
                        () -> {
                            if (Thread.currentThread().isInterrupted()) return;
                            HttpMessageDocument ready =
                                    res != null
                                            ? (body
                                                    ? HttpMessageDocument.responseBody(
                                                            res, selected)
                                                    : HttpMessageDocument.response(res, selected))
                                            : body
                                                    ? HttpMessageDocument.requestBody(req, selected)
                                                    : HttpMessageDocument.request(req, selected);
                            if (Thread.currentThread().isInterrupted()) return;
                            post(
                                    () -> {
                                        if (current == revision) {
                                            setDocument(ready);
                                            if (restore != null && scrollTicket == scrollGeneration)
                                                ((LinearLayoutManager) list.getLayoutManager())
                                                        .scrollToPositionWithOffset(
                                                                restore.position(),
                                                                restore.offset());
                                        }
                                    });
                        });
    }

    private void setDocument(HttpMessageDocument value) {
        document = value;
        adapter.notifyDataSetChanged();
        list.scrollToPosition(0);
        find.changed();
    }

    private void cancelWork() {
        if (work != null) {
            work.cancel(true);
            FORMAT.remove((Runnable) work);
            work = null;
        }
    }

    void dispose() {
        revision++;
        cancelWork();
        find.dispose();
    }

    private class Adapter extends RecyclerView.Adapter<Holder> {
        public int getItemCount() {
            return document.count() + (inlineHeader == null ? 0 : 1);
        }

        @Override
        public int getItemViewType(int position) {
            return inlineHeader != null && position == 0 ? 0 : 1;
        }

        public Holder onCreateViewHolder(ViewGroup parent, int type) {
            if (type == 0) {
                FrameLayout frame = new FrameLayout(getContext());
                frame.setLayoutParams(new RecyclerView.LayoutParams(-1, -2));
                Holder holder = new Holder(frame);
                holder.setIsRecyclable(false);
                return holder;
            }
            NumberedMessageTextView value = new NumberedMessageTextView(getContext());
            FontSizing.applyEditor(value);
            value.setLineSpacing(dp(2), 1);
            value.setTextIsSelectable(true);
            ScreenWidgets.messageLineBreaks(value);
            value.setLayoutParams(new RecyclerView.LayoutParams(-1, -2));
            TrafficHighlighter.attach(value);
            value.setPadding(dp(12), 0, dp(12), 0);
            return new Holder(value);
        }

        @Override
        public void onViewAttachedToWindow(Holder holder) {
            if (holder.text != null) {
                int position = holder.getBindingAdapterPosition();
                if (position != RecyclerView.NO_POSITION)
                    paintFind(holder.text, position - (inlineHeader == null ? 0 : 1));
            }
        }

        public void onBindViewHolder(Holder holder, int position) {
            if (getItemViewType(position) == 0) {
                FrameLayout frame = (FrameLayout) holder.itemView;
                if (inlineHeader.getParent() != frame) {
                    if (inlineHeader.getParent() instanceof ViewGroup parent)
                        parent.removeView(inlineHeader);
                    frame.removeAllViews();
                    frame.addView(inlineHeader, new FrameLayout.LayoutParams(-1, -2));
                }
                return;
            }
            int part = position - (inlineHeader == null ? 0 : 1),
                    offset = inlineHeader == null ? 0 : headerLines - document.firstLine(0);
            holder.text.setId(part == 0 ? rawId : View.NO_ID);
            holder.text.setText(document.chunk(part));
            holder.text.numbering(
                    mode != HttpMessageDocument.Mode.HEX && (request != null || response != null),
                    document.firstLine(part) + offset,
                    mode == HttpMessageDocument.Mode.HEX || document.startsLine(part),
                    document.lineCount() + offset,
                    part < document.count() - 1);
            paintFind(holder.text, part);
        }
    }

    private static class Holder extends RecyclerView.ViewHolder {
        final NumberedMessageTextView text;

        Holder(View view) {
            super(view);
            text = view instanceof NumberedMessageTextView numbered ? numbered : null;
        }
    }

    private static android.content.res.ColorStateList controlColors(int foreground) {
        return new android.content.res.ColorStateList(
                new int[][] {new int[] {-android.R.attr.state_enabled}, new int[] {}},
                new int[] {
                    androidx.core.graphics.ColorUtils.setAlphaComponent(foreground, 97), foreground
                });
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}

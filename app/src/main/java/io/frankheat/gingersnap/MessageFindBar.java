package io.frankheat.gingersnap;

import android.content.Context;
import android.text.*;
import android.text.style.CharacterStyle;
import android.text.style.UpdateAppearance;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import androidx.recyclerview.widget.*;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textview.MaterialTextView;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

/** Shared find controls for captured messages and native, editable drafts. Never changes message text or selection. */
@android.annotation.SuppressLint("ViewConstructor")
final class MessageFindBar extends LinearLayout {
    interface Target {
        CharSequence snapshot();

        void highlight(MessageMatches matches, int current);

        void reveal(int start, int length);
    }

    private static final ThreadPoolExecutor SEARCH =
            (ThreadPoolExecutor)
                    Executors.newFixedThreadPool(
                            2,
                            r -> {
                                Thread thread = new Thread(r, "gingersnap-message-find");
                                thread.setDaemon(true);
                                return thread;
                            });
    private final TextInputEditText query;
    private final MaterialTextView count;
    private final MaterialButton previous, next;
    private Target target;
    private Runnable activeChanged = () -> {};

    void onActiveChanged(Runnable listener) {
        activeChanged = listener;
    }

    private MessageMatches matches;
    private int current = -1;
    private long generation;
    private Future<?> job;
    private final Runnable search = this::search;

    MessageFindBar(Context context, Target target) {
        super(context);
        this.target = target;
        setId(R.id.message_find_bar);
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setPadding(dp(4), dp(4), dp(4), dp(4));
        setBackgroundColor(color(com.google.android.material.R.attr.colorSurfaceContainer));
        setVisibility(GONE);
        query = new TextInputEditText(context);
        query.setId(R.id.message_find_query);
        query.setSingleLine(true);
        query.setTextSize(16);
        query.setBackground(null);
        query.setPadding(dp(8), 0, dp(4), 0);
        query.setHint(R.string.message_find);
        query.setContentDescription(context.getString(R.string.message_find));
        query.setTextColor(color(com.google.android.material.R.attr.colorOnSurface));
        query.setHintTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant));
        query.setInputType(
                android.text.InputType.TYPE_CLASS_TEXT
                        | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        query.setFilters(new InputFilter[] {new InputFilter.LengthFilter(8192)});
        query.setImeOptions(EditorInfo.IME_ACTION_DONE);
        query.setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_NO);
        addView(query, new LayoutParams(0, dp(48), 1));
        count = new MaterialTextView(context);
        count.setId(R.id.message_find_count);
        count.setTextSize(12);
        count.setGravity(Gravity.CENTER);
        count.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        LayoutParams countLayout = new LayoutParams(-2, dp(48));
        countLayout.setMarginEnd(dp(12));
        addView(count, countLayout);
        previous =
                button(
                        R.id.message_find_previous,
                        R.string.browser_find_previous,
                        R.drawable.ic_up,
                        () -> step(-1));
        next =
                button(
                        R.id.message_find_next,
                        R.string.browser_find_next,
                        R.drawable.ic_down,
                        () -> step(1));
        button(
                R.id.message_find_close,
                R.string.message_find_close,
                R.drawable.ic_close,
                this::close);
        query.addTextChangedListener(
                new TextWatcher() {
                    public void beforeTextChanged(
                            CharSequence s, int start, int before, int after) {}

                    public void onTextChanged(CharSequence s, int start, int before, int count) {
                        changed();
                    }

                    public void afterTextChanged(Editable value) {}
                });
        query.setOnEditorActionListener(
                (view, action, event) -> {
                    if (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER) {
                        if (event.getAction() == KeyEvent.ACTION_DOWN
                                && event.getRepeatCount() == 0) step(1);
                        return true;
                    }
                    if (event == null && action == EditorInfo.IME_ACTION_DONE) {
                        keyboard(false);
                        return true;
                    }
                    return false;
                });
        update(false);
    }

    void target(Target value) {
        close();
        target = value;
    }

    void toggle() {
        if (active()) close();
        else open();
    }

    boolean active() {
        return getVisibility() == VISIBLE;
    }

    @Override
    protected void onVisibilityChanged(View changed, int visibility) {
        super.onVisibilityChanged(changed, visibility);
        if (query != null && visibility != VISIBLE && active()) close();
    }

    void open() {
        setVisibility(VISIBLE);
        query.requestFocus();
        query.post(
                () -> {
                    if (active() && query.hasFocus()) keyboard(true);
                });
        changed();
        activeChanged.run();
    }

    void close() {
        boolean focused = query.hasFocus();
        setVisibility(GONE);
        query.clearFocus();
        if (focused) keyboard(false);
        cancel();
        matches = null;
        current = -1;
        target.highlight(null, -1);
        query.setText("");
        update(false);
        activeChanged.run();
    }

    void changed() {
        cancel();
        matches = null;
        current = -1;
        target.highlight(null, -1);
        boolean pending = active() && query.length() > 0;
        update(pending);
        if (pending) postDelayed(search, 120);
    }

    private void search() {
        if (!active() || query.length() == 0) return;
        long ticket = generation;
        String needle = query.getText().toString();
        CharSequence source = target.snapshot();
        job =
                SEARCH.submit(
                        () -> {
                            try {
                                MessageMatches result = MessageMatches.find(source, needle);
                                if (Thread.currentThread().isInterrupted()) return;
                                post(
                                        () -> {
                                            if (ticket != generation || !active()) return;
                                            job = null;
                                            matches = result;
                                            current = result.count == 0 ? -1 : 0;
                                            update(false);
                                            paint();
                                            reveal();
                                        });
                            } catch (CancellationException ignored) {
                            }
                        });
    }

    private void step(int direction) {
        if (matches == null || matches.count == 0) return;
        current = Math.floorMod(current + direction, matches.count);
        update(false);
        paint();
        reveal();
    }

    private void paint() {
        target.highlight(matches, current < 0 ? -1 : matches.offset(current));
    }

    void revealCurrent() {
        if (active()) reveal();
    }

    private void reveal() {
        if (matches != null && current >= 0)
            target.reveal(matches.offset(current), matches.query.length());
    }

    private void update(boolean pending) {
        int total = matches == null ? 0 : matches.count;
        count.setText(
                pending
                        ? "…"
                        : getContext()
                                .getString(
                                        R.string.browser_find_position,
                                        current < 0 ? 0 : current + 1,
                                        total));
        count.setContentDescription(
                pending
                        ? getContext().getString(R.string.browser_find_searching)
                        : count.getText());
        previous.setEnabled(!pending && total > 0);
        next.setEnabled(!pending && total > 0);
    }

    private void cancel() {
        generation++;
        removeCallbacks(search);
        if (job != null) {
            job.cancel(true);
            SEARCH.remove((Runnable) job);
            job = null;
        }
    }

    void dispose() {
        cancel();
        matches = null;
        target.highlight(null, -1);
    }

    private void keyboard(boolean show) {
        var input =
                (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (show) input.showSoftInput(query, InputMethodManager.SHOW_IMPLICIT);
        else input.hideSoftInputFromWindow(query.getWindowToken(), 0);
    }

    private MaterialButton button(int id, int description, int icon, Runnable action) {
        var button =
                new MaterialButton(
                        new androidx.appcompat.view.ContextThemeWrapper(
                                getContext(), R.style.ThemeOverlay_Gingersnap_TextButton));
        button.setId(id);
        button.setText("");
        button.setContentDescription(getContext().getString(description));
        button.setTooltipText(getContext().getString(description));
        button.setIconResource(icon);
        button.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
        button.setIconPadding(0);
        button.setPadding(dp(12), 0, dp(12), 0);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setInsetTop(0);
        button.setInsetBottom(0);
        button.setOnClickListener(view -> action.run());
        addView(button, new LayoutParams(dp(48), dp(48)));
        return button;
    }

    private int color(int attr) {
        return MaterialColors.getColor(this, attr);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private static final class Match extends CharacterStyle
            implements UpdateAppearance, NoCopySpan {
        final int color;
        final boolean selected;

        Match(int color, boolean selected) {
            this.color = color;
            this.selected = selected;
        }

        public void updateDrawState(TextPaint paint) {
            paint.bgColor = color;
            if (selected) paint.setUnderlineText(true);
        }
    }

    static void highlight(TextView view, int base, MessageMatches result, int selected) {
        if (!(view.getText() instanceof Spannable spans)) return;
        for (Match old : spans.getSpans(0, spans.length(), Match.class)) spans.removeSpan(old);
        if (result == null || result.count == 0 || spans.length() == 0) return;
        int
                surface =
                        MaterialColors.getColor(
                                view, com.google.android.material.R.attr.colorSurface),
                primary = MaterialColors.getColor(view, androidx.appcompat.R.attr.colorPrimary);
        int ordinary = MaterialColors.layer(surface, primary, .18f),
                active = MaterialColors.layer(surface, primary, .42f);
        int[] painted = {0};
        int from = 0, to = spans.length();
        var layout = view.getLayout();
        android.graphics.Rect visible = new android.graphics.Rect();
        if (layout != null && view.getGlobalVisibleRect(visible)) {
            int[] location = new int[2];
            view.getLocationOnScreen(location);
            int first =
                    layout.getLineForVertical(
                            Math.max(
                                    0,
                                    visible.top
                                            - location[1]
                                            + view.getScrollY()
                                            - view.getPaddingTop()));
            int last =
                    layout.getLineForVertical(
                            Math.max(
                                    0,
                                    visible.bottom
                                            - location[1]
                                            + view.getScrollY()
                                            - view.getPaddingTop()));
            from = Math.min(spans.length(), layout.getLineStart(Math.max(0, first - 1)));
            to =
                    Math.min(
                            spans.length(),
                            layout.getLineEnd(Math.min(layout.getLineCount() - 1, last + 1)));
        }
        final Match[] previous = {null};
        result.between(
                base + from,
                base + to,
                at -> {
                    if (painted[0]++ < 4096 || at == selected) {
                        int start = Math.max(0, at - base),
                                end = Math.min(spans.length(), at + result.query.length() - base);
                        if (start < end) {
                            boolean chosen = at == selected;
                            Match old = previous[0];
                            if (old != null
                                    && old.selected == chosen
                                    && spans.getSpanEnd(old) == start)
                                spans.setSpan(
                                        old,
                                        spans.getSpanStart(old),
                                        end,
                                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                            else {
                                previous[0] = new Match(chosen ? active : ordinary, chosen);
                                spans.setSpan(
                                        previous[0], start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                            }
                        }
                    }
                });
    }

    static void scroll(TextView view, int offset) {
        view.post(
                () -> {
                    var layout = view.getLayout();
                    if (layout != null) {
                        int line =
                                layout.getLineForOffset(
                                        Math.max(0, Math.min(offset, view.length())));
                        int viewport =
                                Math.max(
                                        0,
                                        view.getHeight()
                                                - view.getTotalPaddingTop()
                                                - view.getTotalPaddingBottom());
                        int maximum = Math.max(0, layout.getHeight() - viewport);
                        view.scrollTo(
                                0,
                                Math.min(
                                        maximum,
                                        Math.max(0, layout.getLineTop(line) - viewport / 3)));
                    }
                });
    }

    static void scroll(RecyclerView list, int part, int offset, BooleanSupplier valid) {
        var layout = (LinearLayoutManager) list.getLayoutManager();
        list.stopScroll();
        layout.scrollToPositionWithOffset(part, 0);
        list.postOnAnimation(
                new Runnable() {
                    int attempts;

                    public void run() {
                        if (!valid.getAsBoolean()) return;
                        var holder = list.findViewHolderForAdapterPosition(part);
                        if (holder != null
                                && holder.itemView instanceof TextView text
                                && text.getLayout() != null) {
                            int line =
                                    text.getLayout()
                                            .getLineForOffset(Math.min(offset, text.length()));
                            layout.scrollToPositionWithOffset(
                                    part,
                                    Math.min(
                                            0,
                                            list.getHeight() / 3
                                                    - text.getPaddingTop()
                                                    - text.getLayout().getLineTop(line)));
                        } else if (++attempts < 6) list.postOnAnimation(this);
                    }
                });
    }
}

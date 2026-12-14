package io.frankheat.gingersnap;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.*;
import android.view.*;
import android.view.inputmethod.*;
import android.webkit.WebView;
import android.widget.LinearLayout;
import androidx.core.content.ContextCompat;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textview.MaterialTextView;

/** Native document search: WebView owns highlighting, scrolling and match selection. */
@android.annotation.SuppressLint(
        "ViewConstructor") // Constructed with a host callback, never inflated from XML.
final class BrowserFindBar extends LinearLayout {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final TextInputEditText query;
    private final MaterialTextView count;
    private final MaterialButton previous, next;
    private final Runnable visibilityChanged;
    private Runnable pending;
    private ViewTreeObserver.OnWindowFocusChangeListener focusListener;
    private WebView source;
    private String tabId = "";
    private long navigation, generation;
    private int matches;
    private boolean searching;

    BrowserFindBar(Context context, Runnable visibilityChanged) {
        super(context);
        this.visibilityChanged = visibilityChanged;
        setId(R.id.browser_find_bar);
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setPadding(dp(8), dp(4), dp(4), dp(4));
        setBackgroundColor(color(com.google.android.material.R.attr.colorSurface));
        setVisibility(GONE);
        query = new TextInputEditText(context);
        query.setId(R.id.browser_find_query);
        query.setSingleLine(true);
        query.setTextSize(16);
        query.setBackground(null);
        query.setPadding(dp(8), 0, dp(4), 0);
        query.setHint(R.string.browser_find_in_page);
        query.setContentDescription(context.getString(R.string.browser_find_in_page));
        query.setTextColor(color(com.google.android.material.R.attr.colorOnSurface));
        query.setHintTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant));
        query.setInputType(
                android.text.InputType.TYPE_CLASS_TEXT
                        | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        query.setImeOptions(EditorInfo.IME_ACTION_DONE);
        query.setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_NO);
        addView(query, new LayoutParams(0, dp(48), 1));
        count = new MaterialTextView(context);
        count.setId(R.id.browser_find_count);
        count.setTextSize(12);
        count.setGravity(Gravity.CENTER);
        count.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        addView(count, new LayoutParams(-2, dp(48)));
        previous =
                button(
                        R.id.browser_find_previous,
                        R.string.browser_find_previous,
                        R.drawable.ic_up,
                        () -> step(false));
        next =
                button(
                        R.id.browser_find_next,
                        R.string.browser_find_next,
                        R.drawable.ic_down,
                        () -> step(true));
        button(
                R.id.browser_find_close,
                R.string.browser_find_close,
                R.drawable.ic_close,
                this::close);
        query.addTextChangedListener(
                new TextWatcher() {
                    public void beforeTextChanged(
                            CharSequence s, int start, int removed, int added) {}

                    public void onTextChanged(CharSequence s, int start, int before, int added) {
                        search();
                    }

                    public void afterTextChanged(Editable e) {}
                });
        query.setOnEditorActionListener(
                (v, action, event) -> {
                    if (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER) {
                        if (event.getAction() == KeyEvent.ACTION_DOWN
                                && event.getRepeatCount() == 0) step(true);
                        return true;
                    }
                    if (event == null && action == EditorInfo.IME_ACTION_DONE) {
                        ((InputMethodManager)
                                        getContext().getSystemService(Context.INPUT_METHOD_SERVICE))
                                .hideSoftInputFromWindow(query.getWindowToken(), 0);
                        return true;
                    }
                    if (event == null
                            && (action == EditorInfo.IME_ACTION_NEXT
                                    || action == EditorInfo.IME_ACTION_SEARCH)) {
                        step(true);
                        return true;
                    }
                    return false;
                });
        update(0, 0);
    }

    boolean active() {
        return source != null;
    }

    void open(BrowserTabs.Tab tab) {
        if (tab == null || tab.view == null || !tab.hasPage) return;
        close();
        source = tab.view;
        tabId = tab.id;
        navigation = tab.navigationAt;
        setVisibility(VISIBLE);
        query.setText("");
        visibilityChanged.run();
        query.requestFocus();
        focusListener =
                focused -> {
                    if (focused) showKeyboard();
                };
        getViewTreeObserver().addOnWindowFocusChangeListener(focusListener);
        if (hasWindowFocus()) showKeyboard();
    }

    private void showKeyboard() {
        query.post(
                () -> {
                    if (active() && hasWindowFocus()) {
                        query.requestFocus();
                        ((InputMethodManager)
                                        getContext().getSystemService(Context.INPUT_METHOD_SERVICE))
                                .showSoftInput(query, InputMethodManager.SHOW_IMPLICIT);
                        if (focusListener != null && getViewTreeObserver().isAlive())
                            getViewTreeObserver().removeOnWindowFocusChangeListener(focusListener);
                        focusListener = null;
                    }
                });
    }

    void sync(BrowserTabs.Tab tab) {
        if (active()
                && (tab == null
                        || tab.view != source
                        || !tab.id.equals(tabId)
                        || tab.navigationAt != navigation)) close();
    }

    void close() {
        generation++;
        if (focusListener != null && getViewTreeObserver().isAlive())
            getViewTreeObserver().removeOnWindowFocusChangeListener(focusListener);
        focusListener = null;
        if (pending != null) {
            handler.removeCallbacks(pending);
            pending = null;
        }
        if (source != null) {
            source.setFindListener(null);
            source.clearMatches();
            source = null;
        }
        boolean visible = getVisibility() == VISIBLE;
        query.clearFocus();
        setVisibility(GONE);
        matches = 0;
        searching = false;
        if (visible) {
            ((InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE))
                    .hideSoftInputFromWindow(getWindowToken(), 0);
            visibilityChanged.run();
        }
    }

    private void search() {
        long token = ++generation;
        if (pending != null) handler.removeCallbacks(pending);
        pending = null;
        if (source == null) return;
        WebView view = source;
        String text = query.getText().toString();
        view.setFindListener(null);
        view.clearMatches();
        matches = 0;
        searching = !text.isEmpty();
        update(0, 0);
        if (text.isEmpty()) return;
        pending =
                () -> {
                    pending = null;
                    if (source != view || token != generation) return;
                    view.setFindListener(
                            (index, total, done) -> {
                                if (source != view || token != generation || !done) return;
                                searching = false;
                                matches = total;
                                update(index, total);
                            });
                    view.findAllAsync(text);
                };
        handler.postDelayed(pending, 100);
    }

    private void step(boolean forward) {
        if (source == null || searching || matches == 0) return;
        // Keep the input focus/IME geometry stable while WebView scrolls to the match.
        source.findNext(forward);
    }

    private void update(int index, int total) {
        boolean empty = query.length() == 0;
        count.setText(
                empty
                        ? ""
                        : searching
                                ? "…"
                                : getContext()
                                        .getString(
                                                R.string.browser_find_position,
                                                total == 0 ? 0 : index + 1,
                                                total));
        count.setContentDescription(
                empty
                        ? ""
                        : searching
                                ? getContext().getString(R.string.browser_find_searching)
                                : getContext()
                                        .getString(
                                                R.string.browser_find_result_description,
                                                total == 0 ? 0 : index + 1,
                                                total));
        count.setTextColor(
                color(
                        !empty && !searching && total == 0
                                ? androidx.appcompat.R.attr.colorError
                                : com.google.android.material.R.attr.colorOnSurfaceVariant));
        previous.setEnabled(!searching && total > 0);
        next.setEnabled(!searching && total > 0);
    }

    private MaterialButton button(int id, int label, int icon, Runnable action) {
        MaterialButton b =
                new MaterialButton(
                        new androidx.appcompat.view.ContextThemeWrapper(
                                getContext(), R.style.ThemeOverlay_Gingersnap_TextButton));
        b.setId(id);
        b.setContentDescription(getContext().getString(label));
        b.setIconResource(icon);
        int foreground = color(com.google.android.material.R.attr.colorOnSurface);
        b.setIconTint(
                new android.content.res.ColorStateList(
                        new int[][] {new int[] {-android.R.attr.state_enabled}, new int[] {}},
                        new int[] {
                            androidx.core.graphics.ColorUtils.setAlphaComponent(foreground, 97),
                            foreground
                        }));
        b.setIconSize(dp(24));
        b.setIconPadding(0);
        b.setPadding(dp(12), 0, dp(12), 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setInsetTop(0);
        b.setInsetBottom(0);
        addView(b, new LayoutParams(dp(48), dp(48)));
        b.setOnClickListener(v -> action.run());
        return b;
    }

    private int color(int attr) {
        android.util.TypedValue value = new android.util.TypedValue();
        getContext().getTheme().resolveAttribute(attr, value, true);
        return value.resourceId == 0
                ? value.data
                : ContextCompat.getColor(getContext(), value.resourceId);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}

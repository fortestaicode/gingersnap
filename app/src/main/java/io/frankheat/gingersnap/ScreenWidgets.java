package io.frankheat.gingersnap;

import android.content.Context;
import android.graphics.Typeface;
import android.text.*;
import android.view.*;
import android.widget.*;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.google.android.material.textview.MaterialTextView;
import java.util.Locale;
import java.util.List;
import androidx.recyclerview.widget.RecyclerView;

/** Shared existing widget defaults; screen extraction must not change styling. */
final class ScreenWidgets {
    private final Context context;

    ScreenWidgets(Context context) {
        this.context = context;
    }

    LinearLayout column(int padding) {
        LinearLayout view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setPadding(dp(padding), dp(padding), dp(padding), dp(padding));
        view.setLayoutParams(new LinearLayout.LayoutParams(-1, -1));
        return view;
    }

    LinearLayout row() {
        LinearLayout view = new LinearLayout(context);
        view.setOrientation(LinearLayout.HORIZONTAL);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    MaterialTextView text(String value, int size, boolean bold) {
        MaterialTextView view = new MaterialTextView(context);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(
                color(
                        bold
                                ? com.google.android.material.R.attr.colorOnSurface
                                : com.google.android.material.R.attr.colorOnSurfaceVariant));
        view.setLineSpacing(dp(3), 1);
        if (bold) view.setTypeface(view.getTypeface(), Typeface.BOLD);
        return view;
    }

    MaterialButton button(String label, boolean text, Runnable action) {
        MaterialButton view =
                new MaterialButton(
                        text
                                ? new androidx.appcompat.view.ContextThemeWrapper(
                                        context, R.style.ThemeOverlay_Gingersnap_TextButton)
                                : context);
        view.setText(label);
        view.setAllCaps(false);
        view.setMinHeight(dp(48));
        view.setOnClickListener(v -> action.run());
        return view;
    }

    MaterialButton iconButton(String label, int icon, Runnable action) {
        MaterialButton view = button("", true, action);
        view.setContentDescription(label);
        view.setTooltipText(label);
        view.setIconResource(icon);
        view.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
        view.setIconPadding(0);
        view.setPadding(dp(12), 0, dp(12), 0);
        view.setMinWidth(0);
        view.setMinimumWidth(0);
        view.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
        return view;
    }

    MaterialCardView card() {
        MaterialCardView card = new MaterialCardView(context);
        card.setRadius(dp(16));
        card.setCardElevation(0);
        card.setStrokeWidth(dp(1));
        card.setStrokeColor(color(com.google.android.material.R.attr.colorOutlineVariant));
        card.setCardBackgroundColor(
                color(com.google.android.material.R.attr.colorSurfaceContainerLow));
        return card;
    }

    LinearLayout settingsSection(LinearLayout parent, int title) {
        MaterialCardView card = card();
        card.setRadius(dp(28));
        card.setStrokeWidth(0);
        LinearLayout body = column(16);
        MaterialTextView label = text(context.getString(title), 18, true);
        label.setTextAppearance(R.style.TextAppearance_Gingersnap_TitleMedium_Emphasized);
        body.addView(label);
        gap(body, 16);
        card.addView(body, new FrameLayout.LayoutParams(-1, -2));
        parent.addView(card, new LinearLayout.LayoutParams(-1, -2));
        return body;
    }

    void settingRow(LinearLayout parent, int id, int title, String value, Runnable action) {
        LinearLayout row = row();
        row.setId(id);
        row.setMinimumHeight(dp(64));
        row.setPadding(0, dp(8), 0, dp(8));
        row.setBackground(ExpressiveUi.rowRipple(row));
        MaterialTextView label = text(context.getString(title), 16, false);
        row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        MaterialTextView summary = text(value, 14, true);
        summary.setPadding(dp(12), 0, 0, 0);
        row.addView(summary);
        row.setClickable(true);
        row.setFocusable(true);
        androidx.core.view.ViewCompat.setScreenReaderFocusable(row, true);
        row.setOnClickListener(v -> action.run());
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    ScrollView scroll(View child) {
        ScrollView view = new ScrollView(context);
        view.setFillViewport(false);
        view.addView(child, new ScrollView.LayoutParams(-1, -2));
        return view;
    }

    void gap(LinearLayout parent, int size) {
        parent.addView(new View(context), new LinearLayout.LayoutParams(1, dp(size)));
    }

    void watch(TextInputEditText view, Runnable changed) {
        view.addTextChangedListener(
                new TextWatcher() {
                    public void beforeTextChanged(CharSequence s, int a, int c, int f) {}

                    public void onTextChanged(CharSequence s, int a, int b, int c) {}

                    public void afterTextChanged(Editable e) {
                        changed.run();
                    }
                });
    }

    int color(int attr) {
        return MaterialColors.getColor(context, attr, "Material theme required");
    }

    int dp(int size) {
        return Math.round(size * context.getResources().getDisplayMetrics().density);
    }

    // Synchronous filtered lists retain their unchanged prefix and suffix, without a diff queue.
    static <T> void updateRows(RecyclerView.Adapter<?> adapter, List<T> oldRows, List<T> newRows) {
        int start = 0, oldEnd = oldRows.size(), newEnd = newRows.size();
        while (start < oldEnd && start < newEnd && oldRows.get(start).equals(newRows.get(start)))
            start++;
        while (oldEnd > start
                && newEnd > start
                && oldRows.get(oldEnd - 1).equals(newRows.get(newEnd - 1))) {
            oldEnd--;
            newEnd--;
        }
        int common = Math.min(oldEnd, newEnd) - start;
        if (common > 0) adapter.notifyItemRangeChanged(start, common);
        if (oldEnd > newEnd) adapter.notifyItemRangeRemoved(newEnd, oldEnd - newEnd);
        if (newEnd > oldEnd) adapter.notifyItemRangeInserted(oldEnd, newEnd - oldEnd);
    }

    static String size(long bytes) {
        return bytes < 1024
                ? bytes + " B"
                : String.format(Locale.ENGLISH, "%.1f KiB", bytes / 1024.0);
    }

    // LineBreaker names the same inlined value as Layout.BREAK_STRATEGY_SIMPLE (API 23).
    @android.annotation.SuppressLint("InlinedApi")
    static void messageLineBreaks(TextView view) {
        view.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE);
        view.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);
    }

    TextInputEditText messageEditor(int id, AppSettings preferences) {
        TextInputEditText field = new NumberedMessageEditText(context);
        field.setId(id);
        field.setSaveEnabled(false);
        field.setSaveFromParentEnabled(false);
        field.setSelectAllOnFocus(false);
        field.setGravity(Gravity.TOP | Gravity.START);
        field.setTypeface(AppFonts.editor(context));
        field.setInputType(
                android.text.InputType.TYPE_CLASS_TEXT
                        | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                        | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        TrafficHighlighter.attach(field);
        field.setHorizontallyScrolling(!new EditorPreferences(context).wrap());
        ScreenWidgets.messageLineBreaks(field);
        field.setMinLines(1);
        field.setMaxLines(Integer.MAX_VALUE);
        FontSizing.applyEditor(field);
        field.setFilters(new InputFilter[] {new InputFilter.LengthFilter(4 * 1024 * 1024)});
        field.setContentDescription(context.getString(R.string.ui_http_request));
        field.setPadding(dp(12), dp(8), dp(12), dp(8));
        boolean dark =
                (context.getResources().getConfiguration().uiMode
                                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                        == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        field.setBackgroundColor(
                preferences.messageTheme() == AppSettings.MessageTheme.PLAIN
                        ? color(com.google.android.material.R.attr.colorSurface)
                        : new HttpTheme(dark).background);
        return field;
    }

    TextInputLayout input(String hint) {
        TextInputLayout box =
                new TextInputLayout(
                        context, null, com.google.android.material.R.attr.textInputOutlinedStyle);
        box.setHint(hint);
        TextInputEditText field = new TextInputEditText(box.getContext());
        field.setTextSize(14);
        field.setSelectAllOnFocus(false);
        field.setFilters(new InputFilter[] {new InputFilter.LengthFilter(8192)});
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        box.addView(field, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(8);
        box.setLayoutParams(params);
        return box;
    }

    MaterialButton browserIconButton(String label, int icon, Runnable action) {
        MaterialButton view = iconButton(label, icon, action);
        view.setIconSize(dp(22));
        view.setPadding(dp(8), 0, dp(8), 0);
        view.setInsetTop(dp(6));
        view.setInsetBottom(dp(6));
        view.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(48)));
        return view;
    }
}

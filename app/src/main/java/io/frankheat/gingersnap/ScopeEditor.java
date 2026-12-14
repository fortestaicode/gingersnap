package io.frankheat.gingersnap;

import android.content.Context;
import android.view.*;
import android.widget.*;
import androidx.appcompat.app.AppCompatDialog;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.*;
import com.google.android.material.textview.MaterialTextView;
import java.util.*;

/** Atomic project-scope editor, available from every consumer of scope rules. */
final class ScopeEditor {
    private final Context context;
    private final Session session;
    private final String owner;
    private final List<String> included, excluded;
    private final AppCompatDialog dialog;
    private final android.os.Bundle restored;
    private androidx.appcompat.app.AlertDialog prompt;
    private List<String> editing;
    private int editingIndex;
    private TextInputEditText editingInput;
    private LinearLayout inList, outList;
    private MaterialButton save;
    private TextView error;
    private boolean saving;

    ScopeEditor(Context context, Session session, android.os.Bundle restored) {
        this.context = context;
        this.session = session;
        this.restored = restored;
        owner = session.projectId();
        included =
                new ArrayList<>(
                        restored == null
                                ? session.scopeRules().included
                                : restored.getStringArrayList("scope_in"));
        excluded =
                new ArrayList<>(
                        restored == null
                                ? session.scopeRules().excluded
                                : restored.getStringArrayList("scope_out"));
        dialog = new AppCompatDialog(context, R.style.Theme_Gingersnap_Fullscreen);
    }

    boolean showing() {
        return dialog.isShowing();
    }

    void dismiss() {
        if (prompt != null) prompt.dismiss();
        dialog.dismiss();
    }

    void saveUi(android.os.Bundle state) {
        if (!showing() || saving) return;
        state.putBoolean("scope_open", true);
        state.putString("scope_owner", owner);
        state.putStringArrayList("scope_in", new ArrayList<>(included));
        state.putStringArrayList("scope_out", new ArrayList<>(excluded));
        if (prompt != null) {
            state.putBoolean("scope_prompt", true);
            state.putBoolean("scope_edit_out", editing == excluded);
            state.putInt("scope_edit_index", editingIndex);
            state.putString("scope_edit_text", editingInput.getText().toString());
        }
    }

    private int dp(int n) {
        return Math.round(n * context.getResources().getDisplayMetrics().density);
    }

    private int color(int attr) {
        return MaterialColors.getColor(context, attr, "Scope");
    }

    private LinearLayout column() {
        LinearLayout view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private MaterialTextView text(int resource, int size) {
        var view = new MaterialTextView(context);
        view.setText(resource);
        view.setTextSize(size);
        view.setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant));
        return view;
    }

    void show() {
        LinearLayout root = column();
        root.setId(R.id.scope_screen);
        root.setBackgroundColor(color(com.google.android.material.R.attr.colorSurface));
        var toolbar = new MaterialToolbar(context);
        toolbar.setTitle(R.string.scope_title);
        toolbar.setNavigationIcon(R.drawable.ic_back);
        toolbar.setNavigationIconTint(color(com.google.android.material.R.attr.colorOnSurface));
        toolbar.setNavigationContentDescription(R.string.ui_back);
        toolbar.setNavigationOnClickListener(
                v -> {
                    if (!saving) dialog.dismiss();
                });
        root.addView(toolbar, new LinearLayout.LayoutParams(-1, dp(56)));
        AdaptiveLayout.readable(root, toolbar);
        ScrollView scroll = new ScrollView(context);
        LinearLayout content = column();
        content.setPadding(dp(20), dp(12), dp(20), dp(24));
        content.addView(text(R.string.scope_help, 14));
        inList = section(content, R.string.scope_in, included);
        outList = section(content, R.string.scope_out, excluded);
        content.addView(text(R.string.scope_wildcards, 14));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        AdaptiveLayout.readable(root, scroll);
        render();
        error = text(R.string.scope_title, 14);
        error.setTextColor(color(androidx.appcompat.R.attr.colorError));
        error.setVisibility(View.GONE);
        error.setPadding(dp(20), dp(8), dp(20), 0);
        root.addView(error);
        LinearLayout footer = column();
        footer.setPadding(dp(20), dp(8), dp(20), dp(12));
        save = new MaterialButton(context);
        save.setId(R.id.scope_save);
        save.setText(R.string.history_apply);
        save.setOnClickListener(v -> save());
        footer.addView(save);
        root.addView(footer);
        AdaptiveLayout.readable(root, footer);
        dialog.setContentView(root);
        root.setLayoutParams(new android.widget.FrameLayout.LayoutParams(-1, -1));
        WindowInsetsLayout.install(dialog.getWindow(), root);
        dialog.setCanceledOnTouchOutside(false);
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setLayout(-1, -1);
            window.setStatusBarColor(color(com.google.android.material.R.attr.colorSurface));
            window.setNavigationBarColor(color(com.google.android.material.R.attr.colorSurface));
            window.setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(
                            color(com.google.android.material.R.attr.colorSurface)));
            boolean dark =
                    (context.getResources().getConfiguration().uiMode
                                    & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                            == android.content.res.Configuration.UI_MODE_NIGHT_YES;
            var bars =
                    androidx.core.view.WindowCompat.getInsetsController(
                            window, window.getDecorView());
            bars.setAppearanceLightStatusBars(!dark);
            bars.setAppearanceLightNavigationBars(!dark);
        }
        if (restored != null && restored.getBoolean("scope_prompt")) {
            edit(
                    restored.getBoolean("scope_edit_out") ? excluded : included,
                    restored.getInt("scope_edit_index", -1));
            editingInput.setText(restored.getString("scope_edit_text", ""));
        }
    }

    private LinearLayout section(LinearLayout parent, int title, List<String> values) {
        LinearLayout heading = new LinearLayout(context);
        heading.setGravity(Gravity.CENTER_VERTICAL);
        heading.setPadding(0, dp(20), 0, dp(4));
        var label = text(title, 20);
        label.setTextColor(color(com.google.android.material.R.attr.colorOnSurface));
        heading.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        var add =
                new MaterialButton(
                        new androidx.appcompat.view.ContextThemeWrapper(
                                context, R.style.ThemeOverlay_Gingersnap_TextButton));
        add.setText(R.string.scope_add);
        add.setIconResource(R.drawable.ic_add);
        add.setTag(values == included ? "scope:add:in" : "scope:add:out");
        add.setOnClickListener(
                v -> {
                    if (!saving) edit(values, -1);
                });
        heading.addView(add);
        parent.addView(heading);
        LinearLayout list = column();
        parent.addView(list);
        return list;
    }

    private void render() {
        render(inList, included);
        render(outList, excluded);
    }

    private void render(LinearLayout list, List<String> values) {
        if (values.equals(list.getTag())) return;
        list.setTag(List.copyOf(values));
        list.removeAllViews();
        if (values.isEmpty()) {
            list.addView(text(R.string.scope_empty, 14));
            return;
        }
        for (int i = 0; i < values.size(); i++) {
            final int index = i;
            LinearLayout row = new LinearLayout(context);
            row.setGravity(Gravity.CENTER_VERTICAL);
            MaterialTextView value = text(R.string.scope_title, 16);
            value.setText(values.get(i));
            value.setMaxLines(2);
            value.setEllipsize(android.text.TextUtils.TruncateAt.END);
            value.setPadding(0, dp(12), dp(8), dp(12));
            value.setOnClickListener(
                    v -> {
                        if (!saving) edit(values, index);
                    });
            row.addView(value, new LinearLayout.LayoutParams(0, -2, 1));
            var remove =
                    new MaterialButton(
                            new androidx.appcompat.view.ContextThemeWrapper(
                                    context, R.style.ThemeOverlay_Gingersnap_TextButton));
            remove.setIconResource(R.drawable.ic_close);
            remove.setIconPadding(0);
            remove.setContentDescription(context.getString(R.string.scope_remove, values.get(i)));
            remove.setMinWidth(0);
            remove.setMinimumWidth(0);
            remove.setPadding(0, 0, 0, 0);
            remove.setOnClickListener(
                    v -> {
                        if (!saving) {
                            values.remove(index);
                            render();
                        }
                    });
            row.addView(remove, new LinearLayout.LayoutParams(dp(48), dp(48)));
            list.addView(row);
        }
    }

    private void edit(List<String> values, int index) {
        TextInputLayout box =
                new TextInputLayout(
                        context, null, com.google.android.material.R.attr.textInputOutlinedStyle);
        box.setHint(R.string.scope_target);
        TextInputEditText input = new TextInputEditText(box.getContext());
        input.setId(R.id.scope_target);
        input.setSingleLine(true);
        input.setInputType(
                android.text.InputType.TYPE_CLASS_TEXT
                        | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        input.setFilters(
                new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(2048)});
        if (index >= 0) input.setText(values.get(index));
        box.addView(input);
        LinearLayout body = column();
        body.setPadding(dp(24), dp(8), dp(24), 0);
        body.addView(box);
        editing = values;
        editingIndex = index;
        editingInput = input;
        prompt =
                new MaterialAlertDialogBuilder(context)
                        .setTitle(index < 0 ? R.string.scope_add : R.string.scope_edit)
                        .setView(body)
                        .setNegativeButton(R.string.ui_cancel, null)
                        .setPositiveButton(R.string.browser_save, null)
                        .create();
        prompt.setOnShowListener(
                d ->
                        prompt.getButton(-1)
                                .setOnClickListener(
                                        v -> {
                                            try {
                                                String normalized =
                                                        new ScopeRules(
                                                                        List.of(
                                                                                input.getText()
                                                                                        .toString()),
                                                                        List.of())
                                                                .included.get(0);
                                                if (values.contains(normalized)
                                                        && !(index >= 0
                                                                && values.get(index)
                                                                        .equals(normalized)))
                                                    throw new IllegalArgumentException(
                                                            context.getString(
                                                                    R.string.scope_duplicate));
                                                if (index < 0) {
                                                    if (values.size() >= 100)
                                                        throw new IllegalArgumentException(
                                                                "Use at most 100 targets per list");
                                                    values.add(normalized);
                                                } else values.set(index, normalized);
                                                render();
                                                prompt.dismiss();
                                            } catch (IllegalArgumentException e) {
                                                box.setError(e.getMessage());
                                            }
                                        }));
        prompt.setOnDismissListener(
                d -> {
                    prompt = null;
                    editing = null;
                    editingInput = null;
                });
        InputDialogs.show(prompt, input);
    }

    private void save() {
        saving = true;
        save.setEnabled(false);
        save.setText(R.string.scope_saving);
        error.setVisibility(View.GONE);
        dialog.setCancelable(false);
        session.saveScope(owner, new ScopeRules(included, excluded), null)
                .whenComplete(
                        (unused, failure) ->
                                save.post(
                                        () -> {
                                            saving = false;
                                            dialog.setCancelable(true);
                                            if (failure == null) dialog.dismiss();
                                            else {
                                                save.setEnabled(true);
                                                save.setText(R.string.history_apply);
                                                Throwable cause = failure;
                                                while (cause.getCause() != null)
                                                    cause = cause.getCause();
                                                error.setText(cause.getMessage());
                                                error.setVisibility(View.VISIBLE);
                                            }
                                        }));
    }
}

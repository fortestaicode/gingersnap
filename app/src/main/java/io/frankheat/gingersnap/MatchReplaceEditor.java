package io.frankheat.gingersnap;

import android.content.Context;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import androidx.appcompat.app.AppCompatDialog;
import androidx.recyclerview.widget.*;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.chip.*;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.*;
import com.google.android.material.textview.MaterialTextView;
import java.util.*;

/** Project-owned, atomic rule editing. In-flight requests retain their immutable rule snapshot. */
final class MatchReplaceEditor {
    private final Context context;
    private final Session session;
    private final String owner;
    private final AppCompatDialog dialog;
    private final List<MatchReplace.Rule> rules = new ArrayList<>();
    private final Bundle restored;
    private LinearLayout root;
    private RecyclerView list;
    private Adapter adapter;
    private ItemTouchHelper drag;
    private MaterialToolbar toolbar;
    private boolean saving, editing, dragChanged;
    private int editIndex = -1;
    private MatchReplace.Rule base;
    private TextInputEditText name, header, match, replacement;
    private MaterialSwitch enabled, sensitive, scoped, highlight;
    private ChipGroup tools, direction, location, field, operation;
    private TextView error, emptyHint;

    MatchReplaceEditor(Context context, Session session, Bundle state) {
        this.context = context;
        this.session = session;
        this.owner = session.projectId();
        restored = state;
        rules.addAll(session.matchReplace().rules);
        dialog = new AppCompatDialog(context, R.style.Theme_Gingersnap_Fullscreen);
    }

    boolean showing() {
        return dialog.isShowing();
    }

    void dismiss() {
        dialog.dismiss();
    }

    private int dp(int n) {
        return Math.round(n * context.getResources().getDisplayMetrics().density);
    }

    private int color(int attr) {
        return MaterialColors.getColor(context, attr, "MatchReplace");
    }

    private LinearLayout column() {
        var layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private MaterialTextView text(String value, int size) {
        var view = new MaterialTextView(context);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant));
        view.setPadding(0, dp(8), 0, dp(8));
        return view;
    }

    void show() {
        root = column();
        root.setBackgroundColor(color(com.google.android.material.R.attr.colorSurface));
        dialog.setContentView(root);
        WindowInsetsLayout.install(dialog.getWindow(), root);
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnKeyListener(
                (d, key, event) -> {
                    if (key == android.view.KeyEvent.KEYCODE_BACK
                            && event.getAction() == android.view.KeyEvent.ACTION_UP) {
                        back();
                        return true;
                    }
                    return false;
                });
        showList();
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setLayout(-1, -1);
            window.setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(
                            color(com.google.android.material.R.attr.colorSurface)));
            window.setStatusBarColor(color(com.google.android.material.R.attr.colorSurface));
            window.setNavigationBarColor(color(com.google.android.material.R.attr.colorSurface));
            boolean light = (context.getResources().getConfiguration().uiMode & 48) != 32;
            var bars =
                    androidx.core.view.WindowCompat.getInsetsController(
                            window, window.getDecorView());
            bars.setAppearanceLightStatusBars(light);
            bars.setAppearanceLightNavigationBars(light);
        }
        if (restored != null && restored.getBoolean("mr_saving")) {
            saving = true;
            interactive(root, false);
            session.flush()
                    .whenComplete(
                            (v, failure) ->
                                    new android.os.Handler(android.os.Looper.getMainLooper())
                                            .post(
                                                    () -> {
                                                        if (!showing()) return;
                                                        saving = false;
                                                        if (!owner.equals(session.projectId())) {
                                                            dialog.dismiss();
                                                            return;
                                                        }
                                                        rules.clear();
                                                        rules.addAll(session.matchReplace().rules);
                                                        showList();
                                                        boolean matches = false;
                                                        try {
                                                            matches =
                                                                    MatchReplaceCodec.decode(
                                                                                    new org.json
                                                                                            .JSONArray(
                                                                                            new String(
                                                                                                    restored
                                                                                                            .getByteArray(
                                                                                                                    "mr_expected"),
                                                                                                    java
                                                                                                            .nio
                                                                                                            .charset
                                                                                                            .StandardCharsets
                                                                                                            .UTF_8)))
                                                                            .equals(rules);
                                                        } catch (Exception ignored) {
                                                        }
                                                        if (failure != null || !matches)
                                                            showError(
                                                                    "Changes could not be saved. Please try again.");
                                                    }));
        }
        if (restored != null
                && !restored.getBoolean("mr_saving")
                && restored.getBoolean("mr_edit")) {
            int index = restored.getInt("mr_index", -1);
            edit(index);
            restoreForm(restored.getBundle("mr_form"));
        }
    }

    private void page(String title) {
        root.removeAllViews();
        toolbar = new MaterialToolbar(context);
        toolbar.setTitle(title);
        toolbar.setNavigationIcon(R.drawable.ic_back);
        toolbar.setNavigationIconTint(color(com.google.android.material.R.attr.colorOnSurface));
        toolbar.setNavigationContentDescription(R.string.ui_back);
        toolbar.setNavigationOnClickListener(v -> back());
        root.addView(toolbar, new LinearLayout.LayoutParams(-1, dp(56)));
        AdaptiveLayout.readable(root, toolbar);
    }

    private void back() {
        if (saving) return;
        if (editing) {
            new MaterialAlertDialogBuilder(context)
                    .setMessage("Discard changes to this rule?")
                    .setNegativeButton(R.string.ui_cancel, null)
                    .setPositiveButton("Discard", (d, w) -> showList())
                    .show();
        } else dialog.dismiss();
    }

    private void showList() {
        editing = false;
        page("Match & Replace");
        LinearLayout help = column();
        help.setPadding(dp(20), 0, dp(20), 0);
        help.addView(
                text(
                        "Rules run from top to bottom before Intercept. Changes affect future sends. Intruder runs keep the rules active when started.",
                        14));
        root.addView(help);
        AdaptiveLayout.readable(root, help);
        list = new RecyclerView(context);
        list.setLayoutManager(new LinearLayoutManager(context));
        adapter = new Adapter();
        list.setAdapter(adapter);
        list.setPadding(dp(16), dp(4), dp(16), dp(8));
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        AdaptiveLayout.readable(root, list);
        drag =
                new ItemTouchHelper(
                        new ItemTouchHelper.SimpleCallback(
                                ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0) {
                            public boolean isLongPressDragEnabled() {
                                return false;
                            }

                            public boolean onMove(
                                    RecyclerView rv,
                                    RecyclerView.ViewHolder a,
                                    RecyclerView.ViewHolder b) {
                                int from = a.getBindingAdapterPosition(),
                                        to = b.getBindingAdapterPosition();
                                if (saving || from < 0 || to < 0) return false;
                                rules.add(to, rules.remove(from));
                                dragChanged = true;
                                adapter.notifyItemMoved(from, to);
                                return true;
                            }

                            public void clearView(RecyclerView rv, RecyclerView.ViewHolder holder) {
                                super.clearView(rv, holder);
                                if (dragChanged) {
                                    dragChanged = false;
                                    save();
                                }
                            }

                            public void onSwiped(RecyclerView.ViewHolder h, int d) {}
                        });
        drag.attachToRecyclerView(list);
        emptyHint =
                text(
                        "No rules yet. Add a rule to modify headers or text bodies automatically.",
                        16);
        help.addView(emptyHint);
        emptyHint.setVisibility(rules.isEmpty() ? View.VISIBLE : View.GONE);
        LinearLayout footer = column();
        footer.setPadding(dp(20), dp(8), dp(20), dp(12));
        var add =
                button(
                        "Add rule",
                        () -> {
                            if (saving) return;
                            if (rules.size() < 100) edit(-1);
                            else
                                Toast.makeText(context, "Use at most 100 rules", Toast.LENGTH_SHORT)
                                        .show();
                        });
        add.setIconResource(R.drawable.ic_add);
        add.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
        add.setTag("mr_add");
        footer.addView(add);
        error = text("", 14);
        error.setTextColor(color(androidx.appcompat.R.attr.colorError));
        error.setVisibility(View.GONE);
        footer.addView(error);
        root.addView(footer);
        AdaptiveLayout.readable(root, footer);
    }

    private MaterialButton button(String title, Runnable click) {
        var b = new MaterialButton(context);
        b.setText(title);
        b.setOnClickListener(v -> click.run());
        return b;
    }

    private TextInputEditText input(
            LinearLayout parent, String hint, String value, boolean multiline) {
        var box =
                new TextInputLayout(
                        context, null, com.google.android.material.R.attr.textInputOutlinedStyle);
        box.setHint(hint);
        var input = new TextInputEditText(box.getContext());
        input.setSingleLine(!multiline);
        input.setInputType(
                android.text.InputType.TYPE_CLASS_TEXT
                        | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                        | (multiline ? android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
        input.setText(value);
        input.setFilters(
                new android.text.InputFilter[] {
                    new android.text.InputFilter.LengthFilter(hint.equals("Name") ? 100 : 8192)
                });
        input.setTag("mr_" + hint);
        box.addView(input);
        var lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(12);
        parent.addView(box, lp);
        return input;
    }

    private MaterialSwitch toggle(LinearLayout parent, String label, boolean checked) {
        var v = new MaterialSwitch(context);
        v.setText(label);
        v.setChecked(checked);
        v.setMinHeight(dp(48));
        parent.addView(v, new LinearLayout.LayoutParams(-1, -2));
        return v;
    }

    private ChipGroup choices(
            LinearLayout parent,
            String label,
            String[] values,
            Set<String> selected,
            boolean single) {
        LinearLayout section = column();
        section.addView(text(label, 14));
        var group = new ChipGroup(context);
        group.setSingleSelection(single);
        group.setSelectionRequired(single);
        for (String value : values) {
            var chip =
                    new Chip(
                            new androidx.appcompat.view.ContextThemeWrapper(
                                    context, R.style.ThemeOverlay_Gingersnap_FilterChip));
            chip.setText(Character.toUpperCase(value.charAt(0)) + value.substring(1));
            chip.setTag(value);
            chip.setCheckable(true);
            chip.setEnsureMinTouchTargetSize(true);
            chip.setCheckedIconVisible(true);
            chip.setChecked(selected.contains(value));
            group.addView(chip);
        }
        section.addView(group);
        parent.addView(section);
        return group;
    }

    private String selected(ChipGroup group) {
        for (int i = 0; i < group.getChildCount(); i++)
            if (((Chip) group.getChildAt(i)).isChecked())
                return group.getChildAt(i).getTag().toString();
        return "";
    }

    private Set<String> selections(ChipGroup group) {
        Set<String> result = new HashSet<>();
        for (int i = 0; i < group.getChildCount(); i++)
            if (((Chip) group.getChildAt(i)).isChecked())
                result.add(group.getChildAt(i).getTag().toString());
        return result;
    }

    private String label(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    private <T extends Enum<T>> T choice(Class<T> type, ChipGroup group) {
        return Enum.valueOf(type, selected(group).toUpperCase(Locale.ROOT).replace(' ', '_'));
    }

    private void edit(int index) {
        if (saving) return;
        editing = true;
        editIndex = index;
        base = index < 0 ? MatchReplace.Rule.create() : rules.get(index);
        page(index < 0 ? "Add rule" : "Edit rule");
        ScrollView scroll = new ScrollView(context);
        LinearLayout body = column();
        body.setPadding(dp(20), dp(8), dp(20), dp(24));
        scroll.addView(body);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        AdaptiveLayout.readable(root, scroll);
        name = input(body, "Name", base.name(), false);
        enabled = toggle(body, "Enabled", base.enabled());
        tools =
                choices(
                        body,
                        "Tools",
                        new String[] {"proxy", "repeater", "intruder"},
                        base.tools().stream()
                                .map(this::label)
                                .collect(java.util.stream.Collectors.toSet()),
                        false);
        direction =
                choices(
                        body,
                        "Messages",
                        new String[] {"request", "response", "both"},
                        Set.of(label(base.direction())),
                        true);
        operation =
                choices(
                        body,
                        "Operation",
                        new String[] {
                            "replace", "set header", "remove header", "remove header if value"
                        },
                        Set.of(label(base.operation())),
                        true);
        location =
                choices(
                        body,
                        "Location",
                        new String[] {"headers", "body", "both"},
                        Set.of(label(base.location())),
                        true);
        field =
                choices(
                        body,
                        "Header fields",
                        new String[] {"name", "value", "both"},
                        Set.of(label(base.field())),
                        true);
        header = input(body, "Header name (optional)", base.headerName(), false);
        match = input(body, "Match", base.match(), true);
        replacement = input(body, "Replacement", base.replacement(), true);
        sensitive = toggle(body, "Case sensitive", base.caseSensitive());
        scoped = toggle(body, "In scope only", base.inScope());
        highlight = toggle(body, "Highlight changes", base.highlightChanges());
        highlight.setTag("mr_highlight");
        body.addView(
                text(
                        "When off, changes from this rule do not highlight the message as modified. The original remains available in the editor menu. Manual changes are always highlighted.",
                        14));
        body.addView(
                text(
                        "Remove header if value matches the entire value (ignoring surrounding whitespace). Literal text only. Header names used to select a header are case insensitive. Text bodies are limited to 1 MiB before and after decoding. Streaming bodies must complete within one second; otherwise body rules are skipped and reported in History. HTTP framing is managed automatically.",
                        14));
        operation.setOnCheckedStateChangeListener((g, ids) -> visibility());
        location.setOnCheckedStateChangeListener((g, ids) -> visibility());
        error = text("", 14);
        visibility();
        error.setTextColor(color(androidx.appcompat.R.attr.colorError));
        body.addView(error);
        var save =
                button(
                        "Save rule",
                        () -> {
                            try {
                                var rule = form();
                                List<MatchReplace.Rule> candidate = new ArrayList<>(rules);
                                if (editIndex < 0) candidate.add(rule);
                                else candidate.set(editIndex, rule);
                                new MatchReplace(candidate, session.scopeRules());
                                rules.clear();
                                rules.addAll(candidate);
                                save();
                            } catch (IllegalArgumentException e) {
                                error.setText(e.getMessage());
                            }
                        });
        save.setTag("mr_save_rule");
        body.addView(save);
        var test = button("Test text match", this::test);
        body.addView(test);
        test.setTag("mr_test");
    }

    private TextInputLayout box(TextInputEditText input) {
        return (TextInputLayout) input.getParent().getParent();
    }

    private String activeText(TextInputEditText input) {
        return box(input).getVisibility() == View.VISIBLE ? input.getText().toString() : "";
    }

    private void visibility() {
        error.setText("");
        boolean replace = selected(operation).equals("replace"),
                conditional = selected(operation).equals("remove header if value");
        if (!replace) select(location, Set.of("headers"));
        ((View) location.getParent()).setVisibility(replace ? View.VISIBLE : View.GONE);
        boolean headers = !selected(location).equals("body");
        box(header).setHint(replace ? "Header name (optional)" : "Header name");
        ((View) field.getParent()).setVisibility(replace && headers ? View.VISIBLE : View.GONE);
        box(header).setVisibility(headers ? View.VISIBLE : View.GONE);
        box(match).setVisibility(replace || conditional ? View.VISIBLE : View.GONE);
        box(replacement)
                .setVisibility(
                        !selected(operation).startsWith("remove header")
                                ? View.VISIBLE
                                : View.GONE);
        sensitive.setVisibility(replace || conditional ? View.VISIBLE : View.GONE);
    }

    private MatchReplace.Rule form() {
        Set<MatchReplace.Tool> ts = EnumSet.noneOf(MatchReplace.Tool.class);
        for (String t : selections(tools))
            ts.add(MatchReplace.Tool.valueOf(t.toUpperCase(Locale.ROOT)));
        return new MatchReplace.Rule(
                base.id(),
                name.getText().toString(),
                enabled.isChecked(),
                ts,
                choice(MatchReplace.Direction.class, direction),
                choice(MatchReplace.Location.class, location),
                choice(MatchReplace.Field.class, field),
                choice(MatchReplace.Operation.class, operation),
                activeText(header),
                activeText(match),
                activeText(replacement),
                sensitive.isChecked(),
                scoped.isChecked(),
                highlight.isChecked());
    }

    private void test() {
        try {
            var rule = form();
            if (rule.operation() != MatchReplace.Operation.REPLACE) {
                Toast.makeText(context, "Text testing is available for Replace", Toast.LENGTH_SHORT)
                        .show();
                return;
            }
            LinearLayout body = column();
            body.setPadding(dp(24), 0, dp(24), 0);
            var sample = input(body, "Sample text", "", true);
            var result = text("", 14);
            result.setTextIsSelectable(true);
            body.addView(result);
            var popup =
                    new MaterialAlertDialogBuilder(context)
                            .setTitle("Test text match")
                            .setView(body)
                            .setNegativeButton(R.string.ui_close, null)
                            .setPositiveButton("Test", null)
                            .create();
            popup.setOnShowListener(
                    d ->
                            popup.getButton(-1)
                                    .setOnClickListener(
                                            v -> {
                                                try {
                                                    result.setText(
                                                            MatchReplace.replace(
                                                                    sample.getText().toString(),
                                                                    rule));
                                                } catch (IllegalArgumentException e) {
                                                    result.setText(e.getMessage());
                                                }
                                            }));
            popup.show();
        } catch (IllegalArgumentException e) {
            error.setText(e.getMessage());
        }
    }

    private void interactive(View view, boolean value) {
        view.setEnabled(value);
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) interactive(group.getChildAt(i), value);
    }

    private void showError(String message) {
        error.setText(message);
        error.setVisibility(View.VISIBLE);
    }

    private void save() {
        if (saving) return;
        boolean fromList = !editing;
        saving = true;
        // Keep list rows and their enabled colors intact while persisting. Event handlers
        // guard concurrent mutations; rebuilding the page interrupts switch animations.
        if (!fromList) interactive(root, false);
        dialog.setCancelable(false);
        session.saveMatchReplace(owner, List.copyOf(rules))
                .whenComplete(
                        (v, failure) ->
                                new android.os.Handler(android.os.Looper.getMainLooper())
                                        .post(
                                                () -> {
                                                    saving = false;
                                                    if (!showing()) return;
                                                    if (!owner.equals(session.projectId())) {
                                                        dialog.dismiss();
                                                        return;
                                                    }
                                                    dialog.setCancelable(true);
                                                    if (!fromList) interactive(root, true);
                                                    if (failure == null) {
                                                        if (fromList) {
                                                            emptyHint.setVisibility(
                                                                    rules.isEmpty()
                                                                            ? View.VISIBLE
                                                                            : View.GONE);
                                                            error.setText("");
                                                            error.setVisibility(View.GONE);
                                                        } else showList();
                                                    } else {
                                                        rules.clear();
                                                        rules.addAll(session.matchReplace().rules);
                                                        if (fromList) {
                                                            adapter.notifyDataSetChanged();
                                                            emptyHint.setVisibility(
                                                                    rules.isEmpty()
                                                                            ? View.VISIBLE
                                                                            : View.GONE);
                                                        }
                                                        Throwable cause = failure;
                                                        while (cause.getCause() != null)
                                                            cause = cause.getCause();
                                                        showError(cause.getMessage());
                                                    }
                                                }));
    }

    private void select(ChipGroup group, Set<String> values) {
        for (int i = 0; i < group.getChildCount(); i++) {
            Chip chip = (Chip) group.getChildAt(i);
            chip.setChecked(values.contains(chip.getTag().toString()));
        }
    }

    private Bundle formState() {
        Bundle b = new Bundle();
        b.putString("name", name.getText().toString());
        b.putString("header", header.getText().toString());
        b.putString("match", match.getText().toString());
        b.putString("replacement", replacement.getText().toString());
        b.putBoolean("enabled", enabled.isChecked());
        b.putBoolean("case", sensitive.isChecked());
        b.putBoolean("scope", scoped.isChecked());
        b.putBoolean("highlight", highlight.isChecked());
        ChipGroup[] groups = {tools, direction, location, field, operation};
        for (int i = 0; i < groups.length; i++)
            b.putStringArrayList("g" + i, new ArrayList<>(selections(groups[i])));
        return b;
    }

    private void restoreForm(Bundle b) {
        if (b == null) return;
        name.setText(b.getString("name"));
        header.setText(b.getString("header"));
        match.setText(b.getString("match"));
        replacement.setText(b.getString("replacement"));
        enabled.setChecked(b.getBoolean("enabled"));
        sensitive.setChecked(b.getBoolean("case"));
        scoped.setChecked(b.getBoolean("scope"));
        highlight.setChecked(b.getBoolean("highlight", base.highlightChanges()));
        ChipGroup[] groups = {tools, direction, location, field, operation};
        for (int i = 0; i < groups.length; i++)
            select(groups[i], new HashSet<>(b.getStringArrayList("g" + i)));
        visibility();
    }

    void saveUi(Bundle state) {
        if (!showing()) return;
        if (dragChanged) {
            dragChanged = false;
            save();
        }
        state.putBoolean("mr_open", true);
        state.putString("mr_owner", owner);
        state.putBoolean("mr_saving", saving);
        if (saving)
            try {
                state.putByteArray(
                        "mr_expected",
                        MatchReplaceCodec.encode(rules)
                                .toString()
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            } catch (Exception ignored) {
            }
        state.putBoolean("mr_edit", editing && !saving);
        state.putInt("mr_index", editIndex);
        if (editing && !saving) state.putBundle("mr_form", formState());
    }

    private final class Holder extends RecyclerView.ViewHolder {
        final MaterialTextView title;
        final MaterialSwitch toggle;
        final MaterialButton menu, handle;

        Holder(
                LinearLayout row,
                MaterialTextView title,
                MaterialSwitch toggle,
                MaterialButton menu,
                MaterialButton handle) {
            super(row);
            this.title = title;
            this.toggle = toggle;
            this.menu = menu;
            this.handle = handle;
        }
    }

    private MaterialButton icon(int drawable, String description) {
        var b =
                new MaterialButton(
                        new androidx.appcompat.view.ContextThemeWrapper(
                                context, R.style.ThemeOverlay_Gingersnap_TextButton));
        b.setIconResource(drawable);
        b.setIconPadding(0);
        b.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(12), 0, dp(12), 0);
        b.setContentDescription(description);
        return b;
    }

    private final class Adapter extends RecyclerView.Adapter<Holder> {
        public int getItemCount() {
            return rules.size();
        }

        public Holder onCreateViewHolder(ViewGroup parent, int type) {
            LinearLayout row = new LinearLayout(context);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(4), dp(8), dp(4), dp(8));
            row.setLayoutParams(new RecyclerView.LayoutParams(-1, -2));
            var toggle = new MaterialSwitch(context);
            toggle.setContentDescription("Enable rule");
            row.addView(toggle);
            var title = text("", 16);
            title.setPadding(dp(12), dp(8), dp(4), dp(8));
            title.setMaxLines(3);
            row.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
            var menu = icon(R.drawable.ic_more, "Rule options");
            row.addView(menu, new LinearLayout.LayoutParams(dp(48), dp(48)));
            var handle = icon(R.drawable.ic_drag_handle, "Reorder rule");
            row.addView(handle, new LinearLayout.LayoutParams(dp(48), dp(48)));
            return new Holder(row, title, toggle, menu, handle);
        }

        public void onBindViewHolder(Holder h, int position) {
            var r = rules.get(position);
            h.title.setText(
                    context.getString(
                            R.string.rule_summary,
                            r.name(),
                            label(r.direction()),
                            label(r.location()),
                            r.tools().stream()
                                    .map(MatchReplaceEditor.this::label)
                                    .sorted()
                                    .collect(java.util.stream.Collectors.joining(", "))));
            h.title.setOnClickListener(
                    v -> {
                        int p = h.getBindingAdapterPosition();
                        if (!saving && p >= 0) edit(p);
                    });
            h.toggle.setOnCheckedChangeListener(null);
            h.toggle.setChecked(r.enabled());
            h.toggle.setTag("mr_enabled:" + r.id());
            h.menu.setTag("mr_options:" + r.id());
            h.toggle.setOnCheckedChangeListener(
                    (v, on) -> {
                        int p = h.getBindingAdapterPosition();
                        if (p >= 0) {
                            if (saving) {
                                boolean current = rules.get(p).enabled();
                                if (on != current) v.setChecked(current);
                                return;
                            }
                            rules.set(p, rules.get(p).enabled(on));
                            save();
                        }
                    });
            h.menu.setOnClickListener(
                    v -> {
                        int p = h.getBindingAdapterPosition();
                        if (saving || p < 0) return;
                        var popup = new androidx.appcompat.widget.PopupMenu(context, h.menu);
                        androidx.core.view.MenuCompat.setGroupDividerEnabled(popup.getMenu(), true);
                        popup.getMenu()
                                .add("Edit")
                                .setOnMenuItemClickListener(
                                        item -> {
                                            edit(p);
                                            return true;
                                        });
                        popup.getMenu()
                                .add("Move up")
                                .setEnabled(p > 0)
                                .setOnMenuItemClickListener(
                                        item -> {
                                            rules.add(p - 1, rules.remove(p));
                                            notifyItemMoved(p, p - 1);
                                            save();
                                            return true;
                                        });
                        popup.getMenu()
                                .add("Move down")
                                .setEnabled(p < rules.size() - 1)
                                .setOnMenuItemClickListener(
                                        item -> {
                                            rules.add(p + 1, rules.remove(p));
                                            notifyItemMoved(p, p + 1);
                                            save();
                                            return true;
                                        });
                        popup.getMenu()
                                .add(1, 4, 4, "Delete")
                                .setOnMenuItemClickListener(
                                        item -> {
                                            new MaterialAlertDialogBuilder(context)
                                                    .setMessage("Delete this rule?")
                                                    .setNegativeButton(R.string.ui_cancel, null)
                                                    .setPositiveButton(
                                                            "Delete",
                                                            (d, w) -> {
                                                                if (!saving) {
                                                                    rules.remove(p);
                                                                    notifyItemRemoved(p);
                                                                    save();
                                                                }
                                                            })
                                                    .show();
                                            return true;
                                        });
                        popup.show();
                    });
            h.handle.setOnTouchListener(
                    (v, event) -> {
                        if (!saving && event.getActionMasked() == MotionEvent.ACTION_DOWN)
                            drag.startDrag(h);
                        if (event.getActionMasked() == MotionEvent.ACTION_UP) v.performClick();
                        return true;
                    });
        }
    }
}

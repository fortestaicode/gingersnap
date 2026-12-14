package io.frankheat.gingersnap;

import android.content.Context;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.chip.*;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.*;
import com.google.android.material.textview.MaterialTextView;
import java.util.*;

/** Focused full-screen settings pages. Controls stay in place while saving. */
@android.annotation.SuppressLint("ViewConstructor")
final class BehaviorSettingsView extends LinearLayout {
    enum Kind {
        CAPTURE,
        NETWORK,
        EDITOR
    }

    private final AppSettings settings;
    private final Kind kind;
    private final String owner;
    private final Session session;
    private android.os.Bundle restored;
    private MaterialButton save, reset;
    private MaterialTextView error;
    private boolean saving;
    private final List<View> inputs = new ArrayList<>();

    BehaviorSettingsView(
            Context context,
            AppSettings settings,
            Kind kind,
            Runnable back,
            Runnable editorChanged,
            java.util.function.Function<LinearLayout, LinearLayout> appearance) {
        super(context);
        this.settings = settings;
        this.kind = kind;
        session = Session.get(context);
        owner = session.projectId();
        setOrientation(VERTICAL);
        setTag("behavior_settings");
        var toolbar = new MaterialToolbar(context);
        toolbar.setTitleTextAppearance(
                context, R.style.TextAppearance_Gingersnap_TitleLarge_Emphasized);
        toolbar.setTitle(
                kind == Kind.CAPTURE
                        ? R.string.settings_capture_title
                        : kind == Kind.NETWORK
                                ? R.string.settings_network_title
                                : R.string.settings_editor_title);
        toolbar.setNavigationIcon(R.drawable.ic_back);
        toolbar.setNavigationIconTint(color(com.google.android.material.R.attr.colorOnSurface));
        toolbar.setNavigationContentDescription(R.string.ui_back);
        toolbar.setNavigationOnClickListener(
                v -> {
                    if (!saving) back.run();
                });
        addView(toolbar, new LayoutParams(-1, dp(56)));
        error = label("", 14);
        error.setTextColor(color(androidx.appcompat.R.attr.colorError));
        error.setVisibility(GONE);
        if (kind == Kind.CAPTURE) {
            var message = label("Opening capture settings…", 14);
            addView(message);
            session.capturePolicy(owner)
                    .whenComplete(
                            (policy, failure) ->
                                    post(
                                            () -> {
                                                if (!isAttachedToWindow()
                                                        || !owner.equals(session.projectId()))
                                                    return;
                                                removeView(message);
                                                if (failure != null) {
                                                    capture(CapturePolicy.DEFAULT);
                                                    failure(failure);
                                                } else {
                                                    capture(policy);
                                                    restoreInputs();
                                                }
                                            }));
        } else if (kind == Kind.NETWORK) network();
        else editor(editorChanged, appearance);
    }

    android.os.Bundle saveUi() {
        var state = new android.os.Bundle();
        state.putString("kind", kind.name());
        state.putString("owner", owner);
        for (View input : inputs) {
            String tag = Objects.toString(input.getTag(), "");
            if (tag.isEmpty()) continue;
            if (input instanceof EditText text) state.putString(tag, text.getText().toString());
            else if (input instanceof CompoundButton toggle)
                state.putBoolean(tag, toggle.isChecked());
        }
        return state;
    }

    void restoreUi(android.os.Bundle state) {
        if (state == null
                || !kind.name().equals(state.getString("kind"))
                || kind == Kind.CAPTURE && !owner.equals(state.getString("owner"))) return;
        restored = state;
        restoreInputs();
    }

    private void restoreInputs() {
        if (restored == null || save == null) return;
        for (View input : inputs) {
            String tag = Objects.toString(input.getTag(), "");
            if (!restored.containsKey(tag)) continue;
            if (input instanceof EditText text) text.setText(restored.getString(tag));
            else if (input instanceof CompoundButton toggle && restored.getBoolean(tag))
                toggle.setChecked(true);
            else if (input instanceof MaterialSwitch toggle) toggle.setChecked(false);
        }
        restored = null;
    }

    private int dp(int n) {
        return Math.round(n * getResources().getDisplayMetrics().density);
    }

    private int color(int attr) {
        return MaterialColors.getColor(this, attr);
    }

    private MaterialTextView label(String text, int size) {
        var view = new MaterialTextView(getContext());
        view.setText(text);
        view.setTextAppearance(
                size == 16
                        ? R.style.TextAppearance_Gingersnap_SettingsOption
                        : R.style.TextAppearance_Gingersnap_SettingsHelp);
        view.setTextColor(
                color(
                        size == 16
                                ? com.google.android.material.R.attr.colorOnSurface
                                : com.google.android.material.R.attr.colorOnSurfaceVariant));
        view.setPadding(0, dp(10), 0, dp(10));
        return view;
    }

    private void optionText(TextView view) {
        var colors = view.getTextColors();
        view.setTextAppearance(R.style.TextAppearance_Gingersnap_SettingsOption);
        view.setTextColor(colors);
    }

    private ChipGroup choices(String title, String tag, String[] labels, int selected) {
        return choices(this, title, tag, labels, selected);
    }

    private ChipGroup choices(
            LinearLayout parent, String title, String tag, String[] labels, int selected) {
        parent.addView(label(title, 16));
        var group = new ChipGroup(getContext());
        group.setSingleSelection(true);
        group.setSelectionRequired(true);
        for (int i = 0; i < labels.length; i++) {
            var chip =
                    new Chip(
                            new androidx.appcompat.view.ContextThemeWrapper(
                                    getContext(), R.style.ThemeOverlay_Gingersnap_FilterChip));
            optionText(chip);
            int[][] states = {new int[] {android.R.attr.state_checked}, new int[] {}};
            chip.setChipBackgroundColor(
                    new android.content.res.ColorStateList(
                            states,
                            new int[] {
                                color(com.google.android.material.R.attr.colorPrimaryContainer),
                                color(com.google.android.material.R.attr.colorSurfaceContainerLow)
                            }));
            chip.setTextColor(
                    new android.content.res.ColorStateList(
                            states,
                            new int[] {
                                color(com.google.android.material.R.attr.colorOnPrimaryContainer),
                                color(com.google.android.material.R.attr.colorOnSurface)
                            }));
            chip.setCheckedIconTint(
                    new android.content.res.ColorStateList(
                            states,
                            new int[] {
                                color(com.google.android.material.R.attr.colorOnPrimaryContainer),
                                color(com.google.android.material.R.attr.colorOnSurface)
                            }));
            chip.setId(View.generateViewId());
            chip.setText(labels[i]);
            chip.setTag(tag + ":" + i);
            chip.setCheckable(true);
            chip.setChecked(i == selected);
            group.addView(chip);
            inputs.add(chip);
        }
        parent.addView(group, new LayoutParams(-1, -2));
        return group;
    }

    private int selected(ChipGroup group) {
        for (int i = 0; i < group.getChildCount(); i++)
            if (((Chip) group.getChildAt(i)).isChecked()) return i;
        throw new IllegalStateException("Choose an option");
    }

    private void select(ChipGroup group, int index) {
        group.check(group.getChildAt(index).getId());
    }

    private MaterialSwitch toggle(String title, String tag, boolean checked) {
        return toggle(this, title, tag, checked);
    }

    private MaterialSwitch toggle(LinearLayout parent, String title, String tag, boolean checked) {
        var view = new MaterialSwitch(getContext());
        optionText(view);
        view.setText(title);
        view.setTag(tag);
        view.setChecked(checked);
        view.setMinHeight(dp(56));
        parent.addView(view, new LayoutParams(-1, -2));
        inputs.add(view);
        return view;
    }

    private TextInputEditText seconds(String title, String tag, int value) {
        var box =
                new TextInputLayout(
                        getContext(),
                        null,
                        com.google.android.material.R.attr.textInputOutlinedStyle);
        box.setHint(title);
        box.setSuffixText("seconds");
        var input = new TextInputEditText(box.getContext());
        optionText(input);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setFilters(
                new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(3)});
        input.setText(Integer.toString(value));
        input.setTag(tag);
        box.addView(input);
        LayoutParams p = new LayoutParams(-1, -2);
        p.topMargin = dp(10);
        addView(box, p);
        inputs.add(input);
        return input;
    }

    private int number(EditText field) {
        try {
            return Integer.parseInt(field.getText().toString());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Enter a timeout in seconds");
        }
    }

    private void buttons(Runnable saveAction, Runnable resetAction) {
        addView(error);
        save = new MaterialButton(getContext());
        optionText(save);
        save.setId(R.id.behavior_save);
        save.setText(R.string.settings_save);
        save.setOnClickListener(
                v -> {
                    if (saving) return;
                    error.setVisibility(GONE);
                    try {
                        saveAction.run();
                    } catch (RuntimeException e) {
                        failure(e);
                    }
                });
        addView(save, new LayoutParams(-1, dp(56)));
        View divider = new View(getContext());
        divider.setBackgroundColor(color(com.google.android.material.R.attr.colorOutlineVariant));
        LayoutParams line = new LayoutParams(-1, dp(1));
        line.topMargin = dp(20);
        addView(divider, line);
        reset =
                new MaterialButton(
                        new androidx.appcompat.view.ContextThemeWrapper(
                                getContext(), R.style.ThemeOverlay_Gingersnap_TextButton));
        optionText(reset);
        reset.setId(R.id.behavior_reset);
        reset.setText(R.string.settings_reset_defaults);
        reset.setOnClickListener(
                v -> {
                    if (!saving) {
                        resetAction.run();
                        error.setVisibility(GONE);
                    }
                });
        addView(reset, new LayoutParams(-1, dp(56)));
    }

    private void failure(Throwable failure) {
        while (failure.getCause() != null) failure = failure.getCause();
        error.setText(Objects.toString(failure.getMessage(), "Changes could not be saved"));
        error.setVisibility(VISIBLE);
    }

    private void busy(boolean value) {
        saving = value;
        save.setEnabled(!value);
        reset.setEnabled(!value);
        for (View input : inputs) input.setEnabled(!value);
    }

    private void saved() {
        Toast.makeText(getContext(), "Settings saved", Toast.LENGTH_SHORT).show();
    }

    private void capture(CapturePolicy policy) {
        addView(
                label(
                        "These project settings apply to future captures in History and Intruder results. Headers are always saved. Browser delivery, Intercept editing, drafts and downloaded files keep their full data. Existing captures are unchanged.",
                        14));
        var bodies =
                choices(
                        "Save bodies",
                        "capture_bodies",
                        new String[] {
                            "Request and response", "Request only", "Response only", "None"
                        },
                        policy.bodies().ordinal());
        int index = 0;
        for (int i = 0; i < CapturePolicy.LIMITS.length; i++)
            if (CapturePolicy.LIMITS[i] == policy.limit()) index = i;
        var limits =
                choices(
                        "Maximum saved size per body",
                        "capture_limit",
                        new String[] {"Unlimited", "64 KiB", "256 KiB", "1 MiB", "4 MiB", "8 MiB"},
                        index);
        addView(
                label(
                        "Larger bodies retain their first bytes with a partial-capture notice. Searching only covers saved content. Incomplete requests cannot be sent to Repeater or Intruder. A compressed prefix may not be decodable.",
                        14));
        buttons(
                () -> {
                    CapturePolicy next =
                            new CapturePolicy(
                                    CapturePolicy.Bodies.values()[selected(bodies)],
                                    CapturePolicy.LIMITS[selected(limits)]);
                    busy(true);
                    session.saveCapturePolicy(owner, next)
                            .whenComplete(
                                    (v, e) ->
                                            post(
                                                    () -> {
                                                        if (!isAttachedToWindow()) return;
                                                        busy(false);
                                                        if (e != null) failure(e);
                                                        else saved();
                                                    }));
                },
                () -> {
                    select(bodies, 0);
                    select(limits, 0);
                });
    }

    private void network() {
        NetworkTimeouts proxy = settings.networkTimeouts(false),
                tools = settings.networkTimeouts(true);
        addView(
                label(
                        "Connection includes DNS, TCP and TLS negotiation (5–120 seconds). Read is the maximum inactivity while waiting for data (5–300 seconds), not the total download duration. Changes apply to new requests; active transfers retain their settings.",
                        14));
        var connect = seconds("Connection timeout", "network_connect", proxy.connect());
        var read = seconds("Read timeout", "network_read", proxy.read());
        var override =
                toggle(
                        "Use separate timeouts for Repeater and Intruder",
                        "network_override",
                        settings.networkToolsOverride());
        var toolConnect =
                seconds("Tools connection timeout", "network_tools_connect", tools.connect());
        var toolRead = seconds("Tools read timeout", "network_tools_read", tools.read());
        Runnable visibility =
                () -> {
                    ((View) toolConnect.getParent().getParent())
                            .setVisibility(override.isChecked() ? VISIBLE : GONE);
                    ((View) toolRead.getParent().getParent())
                            .setVisibility(override.isChecked() ? VISIBLE : GONE);
                };
        override.setOnCheckedChangeListener((v, on) -> visibility.run());
        visibility.run();
        buttons(
                () -> {
                    var normal = new NetworkTimeouts(number(connect), number(read));
                    var separate =
                            override.isChecked()
                                    ? new NetworkTimeouts(number(toolConnect), number(toolRead))
                                    : normal;
                    settings.saveNetworkTimeouts(normal, override.isChecked(), separate);
                    saved();
                },
                () -> {
                    connect.setText(Integer.toString(NetworkTimeouts.DEFAULT.connect()));
                    read.setText(Integer.toString(NetworkTimeouts.DEFAULT.read()));
                    toolConnect.setText(Integer.toString(NetworkTimeouts.DEFAULT.connect()));
                    toolRead.setText(Integer.toString(NetworkTimeouts.DEFAULT.read()));
                    override.setChecked(false);
                });
    }

    private void editor(
            Runnable changed, java.util.function.Function<LinearLayout, LinearLayout> appearance) {
        LinearLayout display = appearance.apply(this);
        var prefs = new EditorPreferences(getContext());
        var wrap = toggle(display, "Word wrap", "editor_wrap", prefs.wrap());
        var numbers = toggle(display, "Line numbers", "editor_numbers", prefs.numbers());
        var card = new com.google.android.material.card.MaterialCardView(getContext());
        card.setCardElevation(0);
        card.setRadius(dp(28));
        card.setStrokeWidth(0);
        card.setCardBackgroundColor(
                color(com.google.android.material.R.attr.colorSurfaceContainerLow));
        LinearLayout jsonBody = new LinearLayout(getContext());
        jsonBody.setOrientation(VERTICAL);
        jsonBody.setPadding(dp(16), dp(16), dp(16), dp(16));
        var heading = label("JSON assistance", 16);
        heading.setTextAppearance(R.style.TextAppearance_Gingersnap_TitleMedium_Emphasized);
        jsonBody.addView(heading);
        jsonBody.addView(
                label(
                        "Assistance affects typing only. Existing messages are never reformatted automatically.",
                        14));
        card.addView(jsonBody);
        LayoutParams spacing = new LayoutParams(-1, -2);
        spacing.topMargin = dp(16);
        spacing.bottomMargin = dp(16);
        addView(card, spacing);
        var json = toggle(jsonBody, "Enable JSON assistance", "editor_json", prefs.json());
        var indent =
                choices(
                        jsonBody,
                        "Typing indentation",
                        "editor_indent",
                        new String[] {"2 spaces", "4 spaces"},
                        prefs.indent() == 4 ? 1 : 0);
        buttons(
                () -> {
                    prefs.save(
                            wrap.isChecked(),
                            numbers.isChecked(),
                            json.isChecked(),
                            selected(indent) == 1 ? 4 : 2);
                    changed.run();
                },
                () -> {
                    wrap.setChecked(true);
                    numbers.setChecked(true);
                    json.setChecked(true);
                    select(indent, 0);
                });
        save.setText(R.string.settings_save_editor);
        reset.setText(R.string.settings_reset_editor);
    }
}

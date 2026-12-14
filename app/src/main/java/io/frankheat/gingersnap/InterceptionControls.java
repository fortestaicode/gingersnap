package io.frankheat.gingersnap;

import android.content.Context;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import androidx.appcompat.app.AppCompatDialog;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.chip.*;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.tabs.TabLayout;
import com.google.android.material.textfield.*;
import com.google.android.material.textview.MaterialTextView;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/** Independent stage drafts; nothing changes in the engine before Apply. */
final class InterceptionControls {
    private final Context context;
    private final String owner;
    private final InterceptPolicy initial;
    private final Runnable manageScope;
    private final Function<InterceptPolicy, CompletableFuture<Void>> apply;
    private final AppCompatDialog dialog;
    private final Bundle restored;
    private Pane request, response;
    private TabLayout tabs;
    private MaterialButton done, reset;
    private MaterialTextView error;
    private boolean saving;

    InterceptionControls(
            Context context,
            String owner,
            InterceptPolicy initial,
            Bundle restored,
            Runnable manageScope,
            Function<InterceptPolicy, CompletableFuture<Void>> apply) {
        this.context = context;
        this.owner = owner;
        this.initial = initial;
        this.restored = restored;
        this.manageScope = manageScope;
        this.apply = apply;
        dialog = new AppCompatDialog(context, R.style.Theme_Gingersnap_Fullscreen);
    }

    private int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    private int color(int attr) {
        return MaterialColors.getColor(context, attr, "Interception filters");
    }

    private LinearLayout column() {
        LinearLayout view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private MaterialTextView text(int resource, int size) {
        MaterialTextView view = new MaterialTextView(context);
        view.setText(resource);
        view.setTextSize(size);
        view.setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant));
        return view;
    }

    boolean showing() {
        return dialog.isShowing();
    }

    void dismiss() {
        dialog.dismiss();
    }

    void show() {
        LinearLayout root = column();
        root.setId(R.id.intercept_filters_screen);
        root.setBackgroundColor(color(com.google.android.material.R.attr.colorSurface));
        MaterialToolbar toolbar = new MaterialToolbar(context);
        toolbar.setTitle(R.string.intercept_settings);
        toolbar.setNavigationIcon(R.drawable.ic_back);
        toolbar.setNavigationIconTint(color(com.google.android.material.R.attr.colorOnSurface));
        toolbar.setNavigationContentDescription(R.string.ui_back);
        toolbar.setNavigationOnClickListener(
                v -> {
                    if (!saving) dialog.dismiss();
                });
        root.addView(toolbar, new LinearLayout.LayoutParams(-1, dp(56)));
        AdaptiveLayout.readable(root, toolbar);
        tabs =
                new TabLayout(
                        new androidx.appcompat.view.ContextThemeWrapper(
                                context, R.style.ThemeOverlay_Gingersnap_ToolSelector));
        tabs.setId(R.id.intercept_filter_tabs);
        ExpressiveUi.selector(tabs);
        tabs.setTabMode(TabLayout.MODE_FIXED);
        tabs.setTabGravity(TabLayout.GRAVITY_FILL);
        tabs.addTab(tabs.newTab().setText(R.string.ui_request));
        tabs.addTab(tabs.newTab().setText(R.string.ui_response));
        root.addView(tabs, new LinearLayout.LayoutParams(-1, dp(56)));
        AdaptiveLayout.readable(root, tabs);
        FrameLayout pages = new FrameLayout(context);
        request =
                new Pane(
                        false,
                        initial.requests(),
                        initial.requestFilters()
                                .withScope(initial.inScope() || initial.requestFilters().inScope));
        response =
                new Pane(
                        true,
                        initial.responses(),
                        initial.responseFilters()
                                .withScope(initial.inScope() || initial.responseFilters().inScope));
        pages.addView(request.scroll, new FrameLayout.LayoutParams(-1, -1));
        pages.addView(response.scroll, new FrameLayout.LayoutParams(-1, -1));
        root.addView(pages, new LinearLayout.LayoutParams(-1, 0, 1));
        AdaptiveLayout.readable(root, pages);
        error = text(R.string.intercept_filters_help, 13);
        error.setTextColor(color(androidx.appcompat.R.attr.colorError));
        error.setPadding(dp(20), dp(8), dp(20), 0);
        error.setVisibility(View.GONE);
        root.addView(error);
        AdaptiveLayout.readable(root, error);
        LinearLayout footer = new LinearLayout(context);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPadding(dp(12), dp(8), dp(12), dp(12));
        reset =
                new MaterialButton(
                        new androidx.appcompat.view.ContextThemeWrapper(
                                context, R.style.ThemeOverlay_Gingersnap_TextButton));
        reset.setId(R.id.intercept_filter_reset);
        reset.setText(R.string.intercept_filter_reset);
        reset.setOnClickListener(
                v -> {
                    (tabs.getSelectedTabPosition() == 1 ? response : request).reset();
                    error.setVisibility(View.GONE);
                });
        footer.addView(reset, new LinearLayout.LayoutParams(0, -2, 1));
        done = new MaterialButton(context);
        done.setId(R.id.intercept_filter_apply);
        done.setText(R.string.history_apply);
        done.setOnClickListener(v -> save());
        footer.addView(done);
        root.addView(footer);
        AdaptiveLayout.readable(root, footer);
        tabs.addOnTabSelectedListener(
                new TabLayout.OnTabSelectedListener() {
                    public void onTabSelected(TabLayout.Tab tab) {
                        select(tab.getPosition());
                    }

                    public void onTabUnselected(TabLayout.Tab tab) {}

                    public void onTabReselected(TabLayout.Tab tab) {}
                });
        if (restored != null) {
            request.restore(restored.getBundle("intercept_request_draft"));
            response.restore(restored.getBundle("intercept_response_draft"));
            tabs.getTabAt(restored.getInt("intercept_filter_stage", 0) == 1 ? 1 : 0).select();
        }
        select(tabs.getSelectedTabPosition());
        updateApply();
        dialog.setContentView(root);
        root.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        WindowInsetsLayout.install(dialog.getWindow(), root);
        dialog.setCanceledOnTouchOutside(false);
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            int surface = color(com.google.android.material.R.attr.colorSurface);
            window.setLayout(-1, -1);
            window.setStatusBarColor(surface);
            window.setNavigationBarColor(surface);
            window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(surface));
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
    }

    private void select(int stage) {
        request.scroll.setVisibility(stage == 1 ? View.GONE : View.VISIBLE);
        response.scroll.setVisibility(stage == 1 ? View.VISIBLE : View.GONE);
    }

    private void updateApply() {
        if (done != null)
            done.setEnabled(
                    !saving && (request.enabled.isChecked() || response.enabled.isChecked()));
    }

    void saveUi(Bundle state) {
        if (!showing() || saving) return;
        state.putBoolean("intercept_filters_open", true);
        state.putString("intercept_filters_owner", owner);
        state.putInt("intercept_filter_stage", tabs.getSelectedTabPosition());
        state.putBundle("intercept_request_draft", request.state());
        state.putBundle("intercept_response_draft", response.state());
    }

    private void save() {
        InterceptFilters a = request.read();
        if (a == null) {
            tabs.getTabAt(0).select();
            return;
        }
        InterceptFilters b = response.read();
        if (b == null) {
            tabs.getTabAt(1).select();
            return;
        }
        saving = true;
        done.setText(R.string.scope_saving);
        done.setEnabled(false);
        reset.setEnabled(false);
        editing(false);
        dialog.setCancelable(false);
        error.setVisibility(View.GONE);
        apply.apply(
                        new InterceptPolicy(
                                request.enabled.isChecked(),
                                response.enabled.isChecked(),
                                initial.hostContains(),
                                false,
                                initial.scope(),
                                a,
                                b))
                .whenComplete(
                        (unused, failure) ->
                                done.post(
                                        () -> {
                                            saving = false;
                                            dialog.setCancelable(true);
                                            if (failure == null) dialog.dismiss();
                                            else {
                                                done.setText(R.string.history_apply);
                                                reset.setEnabled(true);
                                                editing(true);
                                                updateApply();
                                                Throwable cause = failure;
                                                while (cause.getCause() != null)
                                                    cause = cause.getCause();
                                                error.setText(cause.getMessage());
                                                error.setVisibility(View.VISIBLE);
                                            }
                                        }));
    }

    private void editing(boolean enabled) {
        enable(request.content, enabled);
        enable(response.content, enabled);
        enable(tabs, enabled);
    }

    private void enable(View view, boolean enabled) {
        view.setEnabled(enabled);
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) enable(group.getChildAt(i), enabled);
    }

    private final class Pane {
        final boolean responseStage;
        final ScrollView scroll;
        final LinearLayout content;
        final MaterialSwitch enabled, scope;
        final Map<String, TextInputEditText> inputs = new LinkedHashMap<>();
        final Map<String, ExtensionChips> extensions = new LinkedHashMap<>();
        final Map<String, Chip> methods = new LinkedHashMap<>();

        Pane(boolean responseStage, boolean active, InterceptFilters filters) {
            this.responseStage = responseStage;
            scroll = new ScrollView(context);
            scroll.setId(
                    responseStage
                            ? R.id.intercept_response_filters
                            : R.id.intercept_request_filters);
            scroll.setSaveFromParentEnabled(false);
            content = column();
            content.setPadding(dp(20), dp(12), dp(20), dp(20));
            scroll.addView(content);
            enabled =
                    toggle(
                            responseStage
                                    ? R.string.intercept_filter_enable_responses
                                    : R.string.intercept_filter_enable_requests,
                            "enabled",
                            active);
            enabled.setOnCheckedChangeListener((v, checked) -> updateApply());
            content.addView(text(R.string.intercept_filters_help, 13));
            scope = toggle(R.string.scope_apply_intercept, "scope", filters.inScope);
            MaterialButton manage =
                    new MaterialButton(
                            new androidx.appcompat.view.ContextThemeWrapper(
                                    context, R.style.ThemeOverlay_Gingersnap_TextButton));
            manage.setText(R.string.scope_manage);
            manage.setOnClickListener(
                    v -> {
                        if (!saving) manageScope.run();
                    });
            content.addView(manage);
            heading(R.string.intercept_filter_targets);
            input("hosts", R.string.intercept_filter_hosts, filters.hosts, true);
            input(
                    "excluded_hosts",
                    R.string.intercept_filter_excluded_hosts,
                    filters.excludedHosts,
                    true);
            content.addView(text(R.string.intercept_filter_hosts_help, 13));
            heading(R.string.intercept_filter_paths);
            input("paths", R.string.intercept_filter_show_paths, filters.paths, true);
            input(
                    "excluded_paths",
                    R.string.intercept_filter_hide_paths,
                    filters.excludedPaths,
                    true);
            content.addView(text(R.string.intercept_filter_paths_help, 13));
            heading(R.string.intercept_filter_methods);
            content.addView(text(R.string.intercept_filter_any_help, 13));
            ChipGroup group = new ChipGroup(context);
            group.setChipSpacingHorizontal(dp(6));
            group.setChipSpacingVertical(0);
            content.addView(group);
            Set<String> known =
                    new LinkedHashSet<>(
                            List.of(
                                    "GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS",
                                    "TRACE"));
            known.addAll(filters.methods);
            for (String method : known) {
                Chip chip =
                        new Chip(
                                new androidx.appcompat.view.ContextThemeWrapper(
                                        context, R.style.ThemeOverlay_Gingersnap_FilterChip));
                chip.setId(View.generateViewId());
                chip.setText(method);
                chip.setCheckable(true);
                chip.setEnsureMinTouchTargetSize(true);
                chip.setCheckedIconVisible(true);
                chip.setTag("method:" + method);
                group.addView(chip);
                chip.setChecked(filters.methods.contains(method));
                methods.put(method, chip);
            }
            heading(R.string.history_filter_extensions);
            extension("extensions", R.string.history_filter_show, filters.extensions);
            extension(
                    "excluded_extensions",
                    R.string.history_filter_hide,
                    filters.excludedExtensions);
            if (responseStage) {
                heading(R.string.history_filter_status);
                input("statuses", R.string.intercept_filter_statuses, filters.statuses, false);
                content.addView(text(R.string.intercept_filter_statuses_help, 13));
                heading(R.string.intercept_filter_types);
                input("types", R.string.intercept_filter_show_types, filters.types, false);
                input(
                        "excluded_types",
                        R.string.intercept_filter_hide_types,
                        filters.excludedTypes,
                        false);
                content.addView(text(R.string.intercept_filter_types_help, 13));
            }
        }

        private void heading(int title) {
            MaterialTextView view = text(title, 18);
            view.setTextColor(color(com.google.android.material.R.attr.colorOnSurface));
            view.setTextAppearance(R.style.TextAppearance_Gingersnap_TitleMedium_Emphasized);
            view.setPadding(0, dp(24), 0, dp(4));
            androidx.core.view.ViewCompat.setAccessibilityHeading(view, true);
            content.addView(view);
        }

        private MaterialSwitch toggle(int label, String tag, boolean checked) {
            MaterialSwitch toggle = new MaterialSwitch(context);
            toggle.setText(label);
            toggle.setTag("intercept:" + tag);
            toggle.setMinHeight(dp(56));
            toggle.setSwitchPadding(dp(16));
            toggle.setChecked(checked);
            content.addView(toggle, new LinearLayout.LayoutParams(-1, -2));
            return toggle;
        }

        private void input(String key, int hint, Collection<String> values, boolean lines) {
            TextInputLayout box =
                    new TextInputLayout(
                            context,
                            null,
                            com.google.android.material.R.attr.textInputOutlinedStyle);
            box.setHint(hint);
            TextInputEditText input = new TextInputEditText(box.getContext());
            input.setTag("intercept:" + key);
            input.setInputType(
                    android.text.InputType.TYPE_CLASS_TEXT
                            | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                            | (lines ? android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0));
            input.setSingleLine(!lines);
            if (lines) {
                input.setMinLines(1);
                input.setMaxLines(3);
                input.setGravity(Gravity.TOP);
            }
            input.setFilters(
                    new android.text.InputFilter[] {
                        new android.text.InputFilter.LengthFilter(8192)
                    });
            input.setText(String.join(lines ? "\n" : ", ", values));
            box.addView(input);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
            params.topMargin = dp(12);
            content.addView(box, params);
            inputs.put(key, input);
        }

        private void extension(String key, int hint, Collection<String> values) {
            ExtensionChips view = new ExtensionChips(context, hint, "intercept:" + key, values);
            extensions.put(key, view);
            content.addView(view);
        }

        private List<String> lines(String key) {
            return Arrays.stream(inputs.get(key).getText().toString().split("\\R"))
                    .map(String::trim)
                    .filter(v -> !v.isEmpty())
                    .toList();
        }

        private Set<String> tokens(String key) {
            if (extensions.containsKey(key)) return extensions.get(key).values();
            TextInputEditText input = inputs.get(key);
            if (input == null) return Set.of();
            Set<String> values = new TreeSet<>();
            for (String token : input.getText().toString().split("[,;\\s]+"))
                if (!token.isBlank()) values.add(token);
            return values;
        }

        InterceptFilters read() {
            error.setVisibility(View.GONE);
            Set<String> verbs = new HashSet<>();
            methods.forEach(
                    (method, chip) -> {
                        if (chip.isChecked()) verbs.add(method);
                    });
            try {
                return new InterceptFilters(
                        scope.isChecked(),
                        lines("hosts"),
                        lines("excluded_hosts"),
                        lines("paths"),
                        lines("excluded_paths"),
                        verbs,
                        tokens("extensions"),
                        tokens("excluded_extensions"),
                        tokens("statuses"),
                        tokens("types"),
                        tokens("excluded_types"));
            } catch (IllegalArgumentException failure) {
                error.setText(failure.getMessage());
                error.setVisibility(View.VISIBLE);
                return null;
            }
        }

        Bundle state() {
            Bundle value = new Bundle();
            value.putBoolean("enabled", enabled.isChecked());
            value.putBoolean("scope", scope.isChecked());
            inputs.forEach((key, input) -> value.putString(key, input.getText().toString()));
            extensions.forEach((key, view) -> value.putBundle(key, view.state()));
            value.putStringArrayList(
                    "methods",
                    new ArrayList<>(
                            methods.entrySet().stream()
                                    .filter(e -> e.getValue().isChecked())
                                    .map(Map.Entry::getKey)
                                    .toList()));
            value.putInt("scroll", scroll.getScrollY());
            return value;
        }

        void restore(Bundle state) {
            if (state == null) return;
            enabled.setChecked(state.getBoolean("enabled"));
            scope.setChecked(state.getBoolean("scope"));
            inputs.forEach((key, input) -> input.setText(state.getString(key, "")));
            extensions.forEach(
                    (key, view) ->
                            view.restore(
                                    state.get(key) instanceof Bundle saved ? saved : null,
                                    state.get(key) instanceof String legacy ? legacy : ""));
            List<String> selected = state.getStringArrayList("methods");
            methods.forEach(
                    (key, chip) -> chip.setChecked(selected != null && selected.contains(key)));
            scroll.post(() -> scroll.scrollTo(0, state.getInt("scroll")));
        }

        void reset() {
            scope.setChecked(false);
            inputs.values().forEach(input -> input.setText(""));
            extensions.values().forEach(ExtensionChips::clear);
            methods.values().forEach(chip -> chip.setChecked(false));
        }
    }
}

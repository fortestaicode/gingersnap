package io.frankheat.gingersnap;

import android.content.Context;
import android.view.*;
import android.widget.*;
import androidx.appcompat.app.AppCompatDelegate;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.*;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.*;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.textview.MaterialTextView;

/** App settings navigation, independent of browser settings. */
public final class SettingsView extends ScrollView {
    public interface Actions {
        void themeModeChanged(int mode);

        default void appLockChanged(boolean enabled) {}

        void openHttpsSetup();

        void toolLayoutChanged(ToolLayout layout);

        java.util.concurrent.CompletableFuture<ProjectInfo> projectInfo();

        default void closeProject() {}

        void messageThemeChanged(AppSettings.MessageTheme theme);

        default void uiFontChanged(AppSettings.UiFont font) {}

        default void editorFontChanged(AppSettings.EditorFont font) {}

        default void editorWeightChanged(AppSettings.EditorWeight weight) {}

        default void editorBehaviorChanged() {}

        default void fontSizesChanged(int uiPercent, int editorSize) {}

        java.util.concurrent.CompletableFuture<Void> proxyPortChanged(int port);

        default java.util.concurrent.CompletableFuture<Void> proxyEnabledChanged(boolean enabled) {
            return java.util.concurrent.CompletableFuture.completedFuture(null);
        }

        default String activeProxyListenAddress() {
            return null;
        }

        default java.util.concurrent.CompletableFuture<Void> proxyListenAddressChanged(
                String address) {
            return java.util.concurrent.CompletableFuture.completedFuture(null);
        }
    }

    private final AppSettings settings;
    private final Actions actions;

    private enum Category {
        HOME,
        PROXY,
        SECURITY,
        CAPTURE,
        NETWORK,
        EDITOR
    }

    private Category category = Category.HOME;
    private boolean appearance, projectInfo, toolTabs;
    private String projectOwner = "";
    private androidx.appcompat.app.AlertDialog fontDialog;
    private androidx.appcompat.app.AlertDialog portDialog, listenDialog;
    private MaterialTextView portSummary,
            listenSummary,
            proxySummary,
            homeLockSummary,
            homeProxySummary;
    private com.google.android.material.materialswitch.MaterialSwitch proxySwitch;
    private boolean syncingProxy, proxyChangePending;

    public SettingsView(Context context, AppSettings settings, Actions actions) {
        super(context);
        this.settings = settings;
        this.actions = actions;
        setId(R.id.settings_screen);
        setFillViewport(true);
        showHome();
    }

    void saveBehaviorUi(android.os.Bundle state) {
        View view = findViewWithTag("behavior_settings");
        if (view instanceof BehaviorSettingsView behavior)
            state.putBundle("settings_behavior", behavior.saveUi());
    }

    void restoreBehaviorUi(android.os.Bundle state) {
        View view = findViewWithTag("behavior_settings");
        if (view instanceof BehaviorSettingsView behavior)
            behavior.restoreUi(state.getBundle("settings_behavior"));
    }

    void restoreScroll(int value) {
        View current = getChildAt(0);
        post(
                () -> {
                    if (getChildCount() > 0 && getChildAt(0) == current)
                        scrollTo(0, Math.max(0, value));
                });
    }

    void showProxySettings() {
        showCategory(Category.PROXY);
    }

    private boolean homeOpen() {
        return category == Category.HOME && !appearance && !projectInfo && !toolTabs;
    }

    boolean appearanceOpen() {
        return appearance;
    }

    boolean projectInfoOpen() {
        return projectInfo;
    }

    boolean toolTabsOpen() {
        return toolTabs;
    }

    String categoryName() {
        return category.name();
    }

    void restoreCategory(String name) {
        try {
            showCategory(Category.valueOf(name));
        } catch (IllegalArgumentException e) {
            showHome();
        }
    }

    void projectChanged(String owner) {
        if (!owner.equals(projectOwner)) {
            projectOwner = owner;
            if (projectInfo || homeOpen() || category == Category.CAPTURE) showHome();
        }
    }

    private String proxyOverview() {
        return (settings.proxyEnabled() ? "On" : "Off")
                + " · "
                + settings.proxyListenAddress()
                + ":"
                + settings.proxyPort();
    }

    private String listenDescription() {
        String chosen = settings.proxyListenAddress(), active = actions.activeProxyListenAddress();
        return chosen.equals(ProxyListenAddress.LOCAL)
                ? getContext().getString(R.string.proxy_listen_local)
                : chosen
                        + (active != null && !chosen.equals(active)
                                ? " · " + getContext().getString(R.string.proxy_listen_unavailable)
                                : "");
    }

    private void summary(MaterialTextView view, String value) {
        if (view != null && !value.contentEquals(view.getText())) view.setText(value);
    }

    void refreshProxyPort() {
        refreshProxySwitch();
        summary(homeProxySummary, proxyOverview());
        summary(listenSummary, listenDescription());
        summary(
                portSummary,
                getContext().getString(R.string.proxy_port_summary, settings.proxyPort()));
    }

    boolean goBack() {
        if (appearance || projectInfo || toolTabs || category != Category.HOME) {
            showHome();
            return true;
        }
        return false;
    }

    private LinearLayout page(boolean appearance) {
        this.appearance = appearance;
        this.projectInfo = false;
        this.toolTabs = false;
        portSummary = null;
        listenSummary = null;
        proxySummary = null;
        homeLockSummary = null;
        homeProxySummary = null;
        proxySwitch = null;
        // ScrollView ignores scrollTo when it has no child. Reset before removing the
        // previous page, and replace any in-flight fling with zero momentum at the top.
        scrollTo(0, 0);
        fling(0);
        removeAllViews();
        LinearLayout content = column(20);
        addView(content, new ScrollView.LayoutParams(-1, -2));
        return content;
    }

    void showHome() {
        boolean returning = !homeOpen();
        LinearLayout content = page(false);
        category = Category.HOME;
        if (returning) ExpressiveUi.enter(this, false);
        var title = text(R.string.settings_title, 36, true);
        title.setTextAppearance(R.style.TextAppearance_Gingersnap_HeadlineLarge_Emphasized);
        content.addView(title);
        gap(content, 4);
        LinearLayout project = homeGroup(content, R.string.settings_group_project);

        entry(
                project,
                R.id.settings_project_info,
                R.string.project_info_title,
                R.string.project_info_summary,
                R.drawable.ic_folder,
                this::showProjectInfo);
        gap(project, 4);
        entry(
                project,
                R.id.settings_capture,
                R.string.settings_capture_title,
                R.string.settings_capture_summary,
                R.drawable.ic_folder,
                () -> showCategory(Category.CAPTURE));
        finishCategory(project);
        LinearLayout connections = homeGroup(content, R.string.settings_group_connections);
        homeProxySummary =
                entry(
                        connections,
                        R.id.settings_category_proxy,
                        R.string.settings_proxy_title,
                        proxyOverview(),
                        R.drawable.ic_tools,
                        () -> showCategory(Category.PROXY));
        gap(connections, 4);
        entry(
                connections,
                R.id.settings_https_setup,
                R.string.settings_https_certificates,
                R.string.settings_https_short_description,
                R.drawable.ic_certificate,
                actions::openHttpsSetup);
        gap(connections, 4);
        entry(
                connections,
                R.id.settings_network,
                R.string.settings_network_title,
                getContext()
                        .getString(
                                R.string.settings_network_values,
                                settings.networkTimeouts(false).connect(),
                                settings.networkTimeouts(false).read()),
                R.drawable.ic_tools,
                () -> showCategory(Category.NETWORK));
        finishCategory(connections);
        LinearLayout app = homeGroup(content, R.string.settings_group_application);
        entry(
                app,
                R.id.settings_appearance_entry,
                R.string.settings_appearance,
                R.string.settings_appearance_summary,
                R.drawable.ic_theme,
                this::showAppearance);
        gap(app, 4);
        entry(
                app,
                R.id.settings_editor,
                R.string.settings_editor_title,
                R.string.settings_editor_summary,
                R.drawable.ic_tools,
                this::showEditor);
        gap(app, 4);
        entry(
                app,
                R.id.settings_tool_tabs,
                R.string.settings_tool_tabs,
                R.string.tool_tabs_summary,
                R.drawable.ic_tools,
                this::showToolTabs);
        finishCategory(app);
        LinearLayout security = homeGroup(content, R.string.settings_group_security);
        homeLockSummary =
                entry(
                        security,
                        R.id.settings_app_lock_entry,
                        R.string.app_lock_title,
                        getContext()
                                .getString(
                                        AppLock.get(getContext()).enabled()
                                                ? R.string.app_lock_on
                                                : R.string.app_lock_off),
                        R.drawable.ic_lock,
                        this::showSecurity);
        finishCategory(security);
        View space = new View(getContext());
        content.addView(space, new LinearLayout.LayoutParams(1, 0, 1));
        gap(content, 32);
        View divider = new View(getContext());
        divider.setBackgroundColor(color(com.google.android.material.R.attr.colorOutlineVariant));
        content.addView(divider, new LinearLayout.LayoutParams(-1, dp(1)));
        gap(content, 16);
        MaterialButton close =
                new MaterialButton(
                        new androidx.appcompat.view.ContextThemeWrapper(
                                getContext(), R.style.ThemeOverlay_Gingersnap_OutlinedButton));
        close.setId(R.id.project_close);
        close.setText(R.string.projects_close);
        close.setAllCaps(false);
        close.setMinHeight(dp(48));
        close.setIconResource(R.drawable.ic_close);
        close.setGravity(Gravity.CENTER);
        close.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
        close.setOnClickListener(v -> actions.closeProject());
        content.addView(close, new LinearLayout.LayoutParams(-1, -2));
    }

    private void showCategory(Category selected) {
        if (selected == Category.CAPTURE
                || selected == Category.NETWORK
                || selected == Category.EDITOR) {
            showBehavior(selected);
            return;
        }
        if (selected == Category.HOME) {
            showHome();
            return;
        }
        if (selected == Category.SECURITY) {
            showSecurity();
            return;
        }
        boolean returning = appearance || projectInfo || toolTabs;
        LinearLayout content = page(false);
        category = selected;
        ExpressiveUi.enter(this, !returning);
        MaterialToolbar toolbar = new MaterialToolbar(getContext());
        toolbar.setTitle(R.string.settings_proxy_title);
        toolbar.setTitleTextAppearance(
                getContext(), R.style.TextAppearance_Gingersnap_TitleLarge_Emphasized);
        toolbar.setNavigationIcon(R.drawable.ic_back);
        toolbar.setNavigationIconTint(color(com.google.android.material.R.attr.colorOnSurface));
        toolbar.setNavigationContentDescription(R.string.ui_back);
        toolbar.setNavigationOnClickListener(v -> showHome());
        content.addView(toolbar, new LinearLayout.LayoutParams(-1, dp(56)));
        gap(content, 16);
        LinearLayout group = column(0);
        content.addView(group, new LinearLayout.LayoutParams(-1, -2));
        proxyToggle(group);
        gap(group, 4);
        proxyAutoStartToggle(group);
        gap(group, 4);
        listenSummary =
                entry(
                        group,
                        R.id.settings_proxy_address,
                        R.string.proxy_listen_title,
                        listenDescription(),
                        R.drawable.ic_tools,
                        this::showProxyAddress);
        gap(group, 4);
        portSummary =
                entry(
                        group,
                        R.id.settings_proxy_port,
                        R.string.proxy_port_title,
                        getContext().getString(R.string.proxy_port_summary, settings.proxyPort()),
                        R.drawable.ic_tools,
                        this::showProxyPort);
        finishCategory(group);
    }

    private void showBehavior(Category selected) {
        LinearLayout content = page(false);
        category = selected;
        BehaviorSettingsView.Kind kind = BehaviorSettingsView.Kind.valueOf(selected.name());
        content.addView(
                new BehaviorSettingsView(
                        getContext(),
                        settings,
                        kind,
                        () -> goBack(),
                        actions::editorBehaviorChanged,
                        this::editorTextSettings),
                new LinearLayout.LayoutParams(-1, -2));
    }

    void refreshAppLock() {
        if (category == Category.SECURITY) showSecurity();
        else
            summary(
                    homeLockSummary,
                    getContext()
                            .getString(
                                    AppLock.get(getContext()).enabled()
                                            ? R.string.app_lock_on
                                            : R.string.app_lock_off));
    }

    private void showSecurity() {
        LinearLayout content = page(false);
        category = Category.SECURITY;
        var toolbar = new MaterialToolbar(getContext());
        toolbar.setTitle(R.string.settings_group_security);
        toolbar.setTitleTextAppearance(
                getContext(), R.style.TextAppearance_Gingersnap_TitleLarge_Emphasized);
        toolbar.setNavigationIcon(R.drawable.ic_back);
        toolbar.setNavigationIconTint(color(com.google.android.material.R.attr.colorOnSurface));
        toolbar.setNavigationContentDescription(R.string.ui_back);
        toolbar.setNavigationOnClickListener(v -> showHome());
        content.addView(toolbar, new LinearLayout.LayoutParams(-1, dp(56)));
        gap(content, 16);
        AppLock lock = AppLock.get(getContext());
        var summary =
                entry(
                        content,
                        R.id.settings_app_lock_entry,
                        R.string.app_lock_title,
                        getContext()
                                .getString(
                                        lock.enabled()
                                                ? R.string.app_lock_on
                                                : R.string.app_lock_off),
                        R.drawable.ic_lock,
                        () -> actions.appLockChanged(!lock.enabled()));
        LinearLayout row = (LinearLayout) summary.getParent().getParent();
        row.removeViewAt(row.getChildCount() - 1);
        var toggle = new com.google.android.material.materialswitch.MaterialSwitch(getContext());
        toggle.setId(R.id.settings_app_lock_enabled);
        toggle.setContentDescription(getContext().getString(R.string.app_lock_title));
        toggle.setChecked(lock.enabled());
        row.addView(toggle, new LinearLayout.LayoutParams(-2, dp(48)));
        toggle.setOnCheckedChangeListener(
                (button, checked) -> {
                    button.setChecked(lock.enabled());
                    if (checked != lock.enabled()) actions.appLockChanged(checked);
                });
        gap(content, 4);
        String[] labels = getResources().getStringArray(R.array.app_lock_timeouts);
        int selected = 0;
        for (int i = 0; i < AppLock.TIMEOUTS.length; i++)
            if (lock.timeout() == AppLock.TIMEOUTS[i]) selected = i;
        final int current = selected;
        var timeoutSummary =
                entry(
                        content,
                        R.id.settings_app_lock_timeout,
                        R.string.app_lock_timeout,
                        labels[selected],
                        R.drawable.ic_history,
                        () ->
                                new com.google.android.material.dialog.MaterialAlertDialogBuilder(
                                                getContext())
                                        .setTitle(R.string.app_lock_timeout)
                                        .setSingleChoiceItems(
                                                labels,
                                                current,
                                                (dialog, index) -> {
                                                    try {
                                                        lock.setTimeout(AppLock.TIMEOUTS[index]);
                                                        dialog.dismiss();
                                                        showSecurity();
                                                    } catch (IllegalStateException e) {
                                                        android.widget.Toast.makeText(
                                                                        getContext(),
                                                                        e.getMessage(),
                                                                        android.widget.Toast
                                                                                .LENGTH_LONG)
                                                                .show();
                                                    }
                                                })
                                        .setNegativeButton(R.string.ui_cancel, null)
                                        .show());
        View timeoutRow = (View) timeoutSummary.getParent().getParent().getParent();
        timeoutRow.setEnabled(lock.enabled());
        timeoutRow.setAlpha(lock.enabled() ? 1f : .38f);
        finishCategory(content);
        gap(content, 20);
        content.addView(text(R.string.app_lock_scope, 14, false));
        gap(content, 12);
        content.addView(text(R.string.app_lock_device_support, 13, false));
    }

    private void backToCategory() {
        showHome();
    }

    private void finishCategory(LinearLayout group) {
        java.util.List<MaterialCardView> entries = new java.util.ArrayList<>();
        for (int i = 0; i < group.getChildCount(); i++)
            if (group.getChildAt(i) instanceof MaterialCardView card) entries.add(card);
        for (int i = 0; i < entries.size(); i++) {
            MaterialCardView card = entries.get(i);
            float top = dp(i == 0 ? 28 : 4), bottom = dp(i == entries.size() - 1 ? 28 : 4);
            card.setShapeAppearanceModel(
                    card.getShapeAppearanceModel().toBuilder()
                            .setTopLeftCornerSize(top)
                            .setTopRightCornerSize(top)
                            .setBottomLeftCornerSize(bottom)
                            .setBottomRightCornerSize(bottom)
                            .build());
        }
    }

    private void proxyToggle(LinearLayout content) {
        proxySummary =
                entry(
                        content,
                        R.id.settings_proxy_entry,
                        R.string.settings_proxy_title,
                        getContext()
                                .getString(
                                        settings.proxyEnabled()
                                                ? R.string.settings_proxy_on
                                                : R.string.settings_proxy_off),
                        R.drawable.ic_tools,
                        () -> {
                            if (!proxyChangePending) proxySwitch.toggle();
                        });
        LinearLayout row = (LinearLayout) proxySummary.getParent().getParent();
        row.removeViewAt(row.getChildCount() - 1);
        proxySwitch = new com.google.android.material.materialswitch.MaterialSwitch(getContext());
        proxySwitch.setId(R.id.settings_proxy_enabled);
        proxySwitch.setContentDescription(getContext().getString(R.string.settings_proxy_title));
        proxySwitch.setChecked(settings.proxyEnabled());
        proxySwitch.setEnabled(!proxyChangePending);
        row.addView(proxySwitch, new LinearLayout.LayoutParams(-2, dp(48)));
        proxySwitch.setOnCheckedChangeListener(
                (button, checked) -> {
                    if (syncingProxy) return;
                    proxyChangePending = true;
                    proxySwitch.setEnabled(false);
                    actions.proxyEnabledChanged(checked)
                            .whenComplete(
                                    (unused, error) ->
                                            post(
                                                    () -> {
                                                        proxyChangePending = false;
                                                        refreshProxySwitch();
                                                    }));
                });
    }

    private void proxyAutoStartToggle(LinearLayout content) {
        var toggle = new com.google.android.material.materialswitch.MaterialSwitch(getContext());
        toggle.setId(R.id.settings_proxy_auto_start);
        toggle.setContentDescription(getContext().getString(R.string.settings_proxy_auto_start));
        toggle.setChecked(settings.proxyAutoStart());
        MaterialTextView summary =
                entry(
                        content,
                        R.id.settings_proxy_auto_start_entry,
                        R.string.settings_proxy_auto_start,
                        getContext().getString(R.string.settings_proxy_auto_start_summary),
                        R.drawable.ic_tools,
                        toggle::toggle);
        LinearLayout row = (LinearLayout) summary.getParent().getParent();
        row.removeViewAt(row.getChildCount() - 1);
        row.addView(toggle, new LinearLayout.LayoutParams(-2, dp(48)));
        toggle.setOnCheckedChangeListener((button, checked) -> settings.setProxyAutoStart(checked));
    }

    private void refreshProxySwitch() {
        if (proxySwitch == null) return;
        syncingProxy = true;
        proxySwitch.setChecked(settings.proxyEnabled());
        syncingProxy = false;
        proxySwitch.setEnabled(!proxyChangePending);
        summary(
                proxySummary,
                getContext()
                        .getString(
                                settings.proxyEnabled()
                                        ? R.string.settings_proxy_on
                                        : R.string.settings_proxy_off));
    }

    void showProjectInfo() {
        category = Category.HOME;
        LinearLayout content = page(false);
        projectInfo = true;
        ExpressiveUi.enter(this, true);
        content.addView(
                new ProjectInfoView(getContext(), actions::projectInfo, this::backToCategory),
                new LinearLayout.LayoutParams(-1, -2));
    }

    void showToolTabs() {
        category = Category.HOME;
        LinearLayout content = page(false);
        toolTabs = true;
        ExpressiveUi.enter(this, true);
        content.addView(
                new ToolTabsSettingsView(
                        getContext(),
                        settings.toolLayout(),
                        actions::toolLayoutChanged,
                        this::backToCategory),
                new LinearLayout.LayoutParams(-1, -2));
    }

    void showAppearance() {
        category = Category.HOME;
        LinearLayout content = page(true);
        ExpressiveUi.enter(this, true);
        MaterialToolbar heading = new MaterialToolbar(getContext());
        heading.setTitle(R.string.settings_appearance);
        heading.setTitleTextAppearance(
                getContext(), R.style.TextAppearance_Gingersnap_TitleLarge_Emphasized);
        heading.setNavigationIcon(R.drawable.ic_back);
        heading.setNavigationIconTint(color(com.google.android.material.R.attr.colorOnSurface));
        heading.setNavigationContentDescription(R.string.ui_back);
        heading.setNavigationOnClickListener(v -> backToCategory());
        content.addView(heading, new LinearLayout.LayoutParams(-1, dp(56)));
        gap(content, 16);
        LinearLayout theme = section(content, R.string.settings_theme_mode);
        MaterialButtonToggleGroup modes = new MaterialButtonToggleGroup(getContext());
        modes.setId(R.id.settings_theme_mode);
        modes.setSingleSelection(true);
        modes.setSelectionRequired(true);
        modes.setSaveFromParentEnabled(false);
        int[] ids = {R.id.theme_mode_system, R.id.theme_mode_light, R.id.theme_mode_dark};
        int[] labels = {
            R.string.settings_mode_system, R.string.settings_mode_light, R.string.settings_mode_dark
        };
        for (int i = 0; i < ids.length; i++) {
            MaterialButton button =
                    new MaterialButton(
                            new androidx.appcompat.view.ContextThemeWrapper(
                                    getContext(), R.style.ThemeOverlay_Gingersnap_OutlinedButton));
            button.setId(ids[i]);
            button.setText(labels[i]);
            button.setAllCaps(false);
            button.setMinWidth(0);
            button.setMinimumWidth(0);
            button.setPadding(dp(8), dp(4), dp(8), dp(4));
            button.setMinHeight(dp(56));
            modes.addView(button, new LinearLayout.LayoutParams(0, -2, 1));
        }
        theme.addView(modes, new LinearLayout.LayoutParams(-1, -2));
        modes.check(
                settings.themeMode() == AppCompatDelegate.MODE_NIGHT_YES
                        ? R.id.theme_mode_dark
                        : settings.themeMode() == AppCompatDelegate.MODE_NIGHT_NO
                                ? R.id.theme_mode_light
                                : R.id.theme_mode_system);
        modes.addOnButtonCheckedListener(
                (group, id, checked) -> {
                    if (!checked) return;
                    int value =
                            id == R.id.theme_mode_dark
                                    ? AppCompatDelegate.MODE_NIGHT_YES
                                    : id == R.id.theme_mode_light
                                            ? AppCompatDelegate.MODE_NIGHT_NO
                                            : AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
                    if (value != settings.themeMode()) actions.themeModeChanged(value);
                });
        gap(content, 16);
        LinearLayout families = section(content, R.string.settings_fonts);
        fontRow(
                families,
                R.id.settings_ui_font,
                R.string.settings_ui_font,
                settings.uiFont().label,
                () -> showFontFamily(true));
        fontRow(
                families,
                R.id.settings_ui_font_size,
                R.string.settings_ui_font_size,
                getContext().getString(R.string.settings_font_percent, settings.uiFontPercent()),
                true);
    }

    void showEditor() {
        showCategory(Category.EDITOR);
    }

    private LinearLayout editorTextSettings(LinearLayout content) {
        LinearLayout fonts = section(content, R.string.settings_editor_text);
        fontRow(
                fonts,
                R.id.settings_editor_font,
                R.string.settings_editor_font,
                settings.editorFont().label,
                () -> showFontFamily(false));
        fontRow(
                fonts,
                R.id.settings_editor_font_size,
                R.string.settings_editor_font_size,
                Integer.toString(settings.editorFontSize()),
                false);
        fontRow(
                fonts,
                R.id.settings_editor_weight,
                R.string.settings_editor_weight,
                getContext().getString(settings.editorWeight().label),
                this::showEditorWeight);
        gap(content, 16);
        LinearLayout syntax = section(content, R.string.settings_editor_display);
        syntax.addView(text(R.string.settings_syntax_theme, 16, false));
        ChipGroup themes = new ChipGroup(getContext());
        themes.setSingleSelection(true);
        themes.setSelectionRequired(true);
        themes.setSaveFromParentEnabled(false);
        int[] syntaxIds = {R.id.syntax_github, R.id.syntax_plain};
        for (var value : AppSettings.MessageTheme.values()) {
            Chip chip =
                    new Chip(
                            new androidx.appcompat.view.ContextThemeWrapper(
                                    getContext(), R.style.ThemeOverlay_Gingersnap_FilterChip));
            chip.setTextAppearance(R.style.TextAppearance_Gingersnap_SettingsOption);
            int[][] states = {new int[] {android.R.attr.state_checked}, new int[] {}};
            chip.setChipBackgroundColor(
                    new android.content.res.ColorStateList(
                            states,
                            new int[] {
                                color(com.google.android.material.R.attr.colorPrimaryContainer),
                                color(com.google.android.material.R.attr.colorSurfaceContainerLow)
                            }));
            var foreground =
                    new android.content.res.ColorStateList(
                            states,
                            new int[] {
                                color(com.google.android.material.R.attr.colorOnPrimaryContainer),
                                color(com.google.android.material.R.attr.colorOnSurface)
                            });
            chip.setTextColor(foreground);
            chip.setCheckedIconTint(foreground);
            chip.setId(syntaxIds[value.ordinal()]);
            chip.setText(value.label);
            chip.setCheckable(true);
            chip.setEnsureMinTouchTargetSize(true);
            themes.addView(chip);
            if (settings.messageTheme() == value) chip.setChecked(true);
        }
        themes.setOnCheckedStateChangeListener(
                (group, selected) -> {
                    if (selected.isEmpty()) return;
                    for (var value : AppSettings.MessageTheme.values())
                        if (syntaxIds[value.ordinal()] == selected.get(0)
                                && settings.messageTheme() != value)
                            actions.messageThemeChanged(value);
                });
        syntax.addView(themes);
        gap(syntax, 8);
        syntax.addView(text(R.string.settings_editor_syntax_help, 14, false));
        gap(syntax, 16);
        MaterialTextView preview =
                text(
                        "POST /api/items HTTP/2\nContent-Type: application/json\n\n{\"name\":\"Gingersnap\",\"active\":true}",
                        12,
                        false);
        preview.setId(R.id.syntax_preview);
        FontSizing.applyEditor(preview);
        preview.setTextIsSelectable(true);
        TrafficHighlighter.attach(preview);
        syntax.addView(preview);
        return syntax;
    }

    private void fontRow(LinearLayout parent, int id, int title, String value, boolean ui) {
        fontRow(parent, id, title, value, () -> showFontSize(ui));
    }

    private void fontRow(LinearLayout parent, int id, int title, String value, Runnable action) {
        LinearLayout row = new LinearLayout(getContext());
        row.setId(id);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(64));
        row.setPadding(0, dp(8), 0, dp(8));
        android.util.TypedValue background = new android.util.TypedValue();
        getContext()
                .getTheme()
                .resolveAttribute(android.R.attr.selectableItemBackground, background, true);
        row.setBackgroundResource(background.resourceId);
        MaterialTextView label = text(title, 16, false);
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

    private void showFontFamily(boolean ui) {
        if (fontDialog != null) return;
        LinearLayout body = column(20);
        body.addView(
                text(
                        ui
                                ? R.string.settings_ui_font_choice_help
                                : R.string.settings_editor_font_choice_help,
                        14,
                        false));
        gap(body, 12);
        RadioGroup choices = new RadioGroup(getContext());
        choices.setId(R.id.settings_font_choices);
        choices.setOrientation(LinearLayout.VERTICAL);
        body.addView(choices, new LinearLayout.LayoutParams(-1, -2));
        String[] names =
                ui
                        ? java.util.Arrays.stream(AppSettings.UiFont.values())
                                .map(f -> f.label)
                                .toArray(String[]::new)
                        : java.util.Arrays.stream(AppSettings.EditorFont.values())
                                .map(f -> f.label)
                                .toArray(String[]::new);
        int[] resources =
                ui
                        ? java.util.Arrays.stream(AppSettings.UiFont.values())
                                .mapToInt(f -> f.resource)
                                .toArray()
                        : java.util.Arrays.stream(AppSettings.EditorFont.values())
                                .mapToInt(f -> f.resource)
                                .toArray();
        int[] selected = {ui ? settings.uiFont().ordinal() : settings.editorFont().ordinal()},
                ids = new int[names.length];
        for (int i = 0; i < names.length; i++) {
            var radio =
                    new com.google.android.material.radiobutton.MaterialRadioButton(getContext());
            ids[i] = View.generateViewId();
            radio.setId(ids[i]);
            radio.setText(names[i]);
            radio.setTypeface(AppFonts.load(getContext(), resources[i]));
            radio.setTextSize(16);
            radio.setMinHeight(dp(56));
            radio.setPadding(dp(4), dp(8), dp(8), dp(8));
            choices.addView(radio, new RadioGroup.LayoutParams(-1, -2));
        }
        choices.check(ids[selected[0]]);
        gap(body, 16);
        MaterialTextView preview;
        if (ui) {
            preview = text(R.string.settings_ui_font_preview, 16, false);
            preview.setPadding(dp(12), dp(12), dp(12), dp(12));
        } else {
            var editor = new NumberedMessageTextView(getContext());
            editor.setText(
                    "GET /api/items HTTP/2\nHost: example.com\nContent-Type: application/json\n\n{\n  \"name\": \"Gingersnap\"\n}");
            TrafficHighlighter.attach(editor);
            editor.numbering(true, 1, true, 7, false);
            preview = editor;
        }
        preview.setId(R.id.settings_font_family_preview);
        preview.setTypeface(
                ui
                        ? AppFonts.load(getContext(), resources[selected[0]])
                        : AppFonts.editor(
                                getContext(),
                                AppSettings.EditorFont.values()[selected[0]],
                                settings.editorWeight()));
        body.addView(preview, new LinearLayout.LayoutParams(-1, -2));
        choices.setOnCheckedChangeListener(
                (group, id) -> {
                    for (int i = 0; i < ids.length; i++)
                        if (ids[i] == id) {
                            selected[0] = i;
                            preview.setTypeface(
                                    ui
                                            ? AppFonts.load(getContext(), resources[i])
                                            : AppFonts.editor(
                                                    getContext(),
                                                    AppSettings.EditorFont.values()[i],
                                                    settings.editorWeight()));
                            break;
                        }
                });
        ScrollView scroll = new ScrollView(getContext());
        scroll.addView(body);
        fontDialog =
                new com.google.android.material.dialog.MaterialAlertDialogBuilder(getContext())
                        .setTitle(ui ? R.string.settings_ui_font : R.string.settings_editor_font)
                        .setView(scroll)
                        .setNegativeButton(R.string.ui_cancel, null)
                        .setNeutralButton(R.string.settings_font_reset, null)
                        .setPositiveButton(
                                R.string.settings_font_apply,
                                (dialog, which) -> {
                                    if (ui) {
                                        var font = AppSettings.UiFont.values()[selected[0]];
                                        if (font != settings.uiFont()) actions.uiFontChanged(font);
                                    } else {
                                        var font = AppSettings.EditorFont.values()[selected[0]];
                                        if (font != settings.editorFont())
                                            actions.editorFontChanged(font);
                                    }
                                })
                        .create();
        fontDialog.setOnDismissListener(d -> fontDialog = null);
        fontDialog.show();
        fontDialog
                .getButton(android.content.DialogInterface.BUTTON_NEUTRAL)
                .setOnClickListener(v -> choices.check(ids[0]));
    }

    private void showEditorWeight() {
        if (fontDialog != null) return;
        LinearLayout body = column(20);
        body.addView(text(R.string.settings_editor_weight_help, 14, false));
        gap(body, 12);
        RadioGroup choices = new RadioGroup(getContext());
        choices.setOrientation(LinearLayout.VERTICAL);
        choices.setId(R.id.settings_weight_choices);
        body.addView(choices, new LinearLayout.LayoutParams(-1, -2));
        var values = AppSettings.EditorWeight.values();
        int[] ids = new int[values.length], selected = {settings.editorWeight().ordinal()};
        for (int i = 0; i < values.length; i++) {
            var choice =
                    new com.google.android.material.radiobutton.MaterialRadioButton(getContext());
            ids[i] = View.generateViewId();
            choice.setId(ids[i]);
            choice.setText(values[i].label);
            choice.setTextSize(16);
            choice.setMinHeight(dp(56));
            choices.addView(choice, new RadioGroup.LayoutParams(-1, -2));
        }
        choices.check(ids[selected[0]]);
        gap(body, 16);
        var preview = new NumberedMessageTextView(getContext());
        preview.setId(R.id.settings_weight_preview);
        preview.setText(
                "POST /api/items HTTP/2\nHost: example.com\nContent-Type: application/json\n\n{\n  \"name\": \"Gingersnap\",\n  \"enabled\": true\n}");
        preview.numbering(true, 1, true, 8, false);
        preview.setPadding(dp(12), dp(12), dp(12), dp(12));
        TrafficHighlighter.attach(preview);
        body.addView(preview, new LinearLayout.LayoutParams(-1, -2));
        choices.setOnCheckedChangeListener(
                (group, id) -> {
                    for (int i = 0; i < ids.length; i++)
                        if (ids[i] == id) {
                            selected[0] = i;
                            preview.setTypeface(
                                    AppFonts.editor(
                                            getContext(), settings.editorFont(), values[i]));
                            break;
                        }
                });
        ScrollView scroll = new ScrollView(getContext());
        scroll.addView(body);
        fontDialog =
                new com.google.android.material.dialog.MaterialAlertDialogBuilder(getContext())
                        .setTitle(R.string.settings_editor_weight)
                        .setView(scroll)
                        .setNegativeButton(R.string.ui_cancel, null)
                        .setNeutralButton(R.string.settings_font_reset, null)
                        .setPositiveButton(
                                R.string.settings_font_apply,
                                (dialog, which) -> {
                                    var weight = values[selected[0]];
                                    if (weight != settings.editorWeight())
                                        actions.editorWeightChanged(weight);
                                })
                        .create();
        fontDialog.setOnDismissListener(d -> fontDialog = null);
        fontDialog.show();
        fontDialog
                .getButton(android.content.DialogInterface.BUTTON_NEUTRAL)
                .setOnClickListener(v -> choices.check(ids[0]));
    }

    private void showFontSize(boolean ui) {
        int current = ui ? settings.uiFontPercent() : settings.editorFontSize();
        LinearLayout body = column(20);
        body.addView(
                text(
                        ui ? R.string.settings_ui_font_help : R.string.settings_editor_font_help,
                        14,
                        false));
        gap(body, 12);
        MaterialTextView value = text("", 22, true);
        value.setGravity(Gravity.CENTER);
        body.addView(value);
        var slider = new com.google.android.material.slider.Slider(getContext());
        slider.setId(R.id.settings_font_slider);
        slider.setValueFrom(
                ui ? AppSettings.MIN_UI_FONT_PERCENT : AppSettings.MIN_EDITOR_FONT_SIZE);
        slider.setValueTo(ui ? AppSettings.MAX_UI_FONT_PERCENT : AppSettings.MAX_EDITOR_FONT_SIZE);
        slider.setStepSize(ui ? 5 : 1);
        slider.setValue(current);
        slider.setContentDescription(
                getContext()
                        .getString(
                                ui
                                        ? R.string.settings_ui_font_size
                                        : R.string.settings_editor_font_size));
        slider.setLabelFormatter(
                n ->
                        ui
                                ? getContext()
                                        .getString(R.string.settings_font_percent, Math.round(n))
                                : Integer.toString(Math.round(n)));
        body.addView(slider, new LinearLayout.LayoutParams(-1, -2));
        gap(body, 12);
        slider.setTrackInactiveTintList(
                android.content.res.ColorStateList.valueOf(
                        color(com.google.android.material.R.attr.colorPrimaryContainer)));
        slider.setTickInactiveTintList(
                android.content.res.ColorStateList.valueOf(
                        color(com.google.android.material.R.attr.colorOnPrimaryContainer)));
        MaterialTextView preview;
        if (ui) {
            preview = text(R.string.settings_ui_font_preview, 16, false);
            preview.setPadding(dp(12), dp(12), dp(12), dp(12));
        } else {
            var editor = new NumberedMessageTextView(getContext());
            editor.setText(
                    "GET /api/items HTTP/2\nHost: example.com\nContent-Type: application/json\n\n{\n  \"name\": \"Gingersnap\"\n}");
            TrafficHighlighter.attach(editor);
            editor.numbering(true, 1, true, 7, false);
            preview = editor;
        }
        preview.setId(R.id.settings_font_preview);
        ScrollView sample = new ScrollView(getContext());
        sample.addView(preview, new ScrollView.LayoutParams(-1, -2));
        body.addView(sample, new LinearLayout.LayoutParams(-1, dp(ui ? 120 : 160)));
        java.util.function.IntConsumer update =
                size -> {
                    value.setText(
                            ui
                                    ? getContext().getString(R.string.settings_font_percent, size)
                                    : Integer.toString(size));
                    preview.setTextSize(
                            android.util.TypedValue.COMPLEX_UNIT_PX,
                            ui
                                    ? FontSizing.uiPreviewPixels(getContext(), size)
                                    : FontSizing.editorPixels(getContext(), size));
                };
        update.accept(current);
        slider.addOnChangeListener((s, n, fromUser) -> update.accept(Math.round(n)));
        ScrollView scroll = new ScrollView(getContext());
        scroll.addView(body);
        fontDialog =
                new com.google.android.material.dialog.MaterialAlertDialogBuilder(getContext())
                        .setTitle(
                                ui
                                        ? R.string.settings_ui_font_size
                                        : R.string.settings_editor_font_size)
                        .setView(scroll)
                        .setNegativeButton(R.string.ui_cancel, null)
                        .setNeutralButton(R.string.settings_font_reset, null)
                        .setPositiveButton(
                                R.string.settings_font_apply,
                                (dialog, which) -> {
                                    int selected = Math.round(slider.getValue());
                                    int percent = ui ? selected : settings.uiFontPercent(),
                                            editor = ui ? settings.editorFontSize() : selected;
                                    if (percent != settings.uiFontPercent()
                                            || editor != settings.editorFontSize())
                                        actions.fontSizesChanged(percent, editor);
                                })
                        .create();
        fontDialog.setOnDismissListener(d -> fontDialog = null);
        fontDialog.show();
        fontDialog
                .getButton(android.content.DialogInterface.BUTTON_NEUTRAL)
                .setOnClickListener(
                        v ->
                                slider.setValue(
                                        ui
                                                ? AppSettings.DEFAULT_UI_FONT_PERCENT
                                                : AppSettings.DEFAULT_EDITOR_FONT_SIZE));
    }

    private void showProxyPort() {
        if (portDialog != null) return;
        LinearLayout body = column(24);
        body.addView(text(R.string.proxy_port_help, 14, false));
        gap(body, 16);
        var box =
                new com.google.android.material.textfield.TextInputLayout(
                        getContext(),
                        null,
                        com.google.android.material.R.attr.textInputOutlinedStyle);
        box.setHint(getContext().getString(R.string.proxy_port_field));
        var field = new com.google.android.material.textfield.TextInputEditText(box.getContext());
        field.setId(R.id.proxy_port_value);
        field.setSingleLine(true);
        field.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        field.setFilters(
                new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(5)});
        field.setText(Integer.toString(settings.proxyPort()));
        box.addView(field);
        body.addView(box);
        ScrollView form = new ScrollView(getContext());
        form.addView(body, new ScrollView.LayoutParams(-1, -2));
        var dialog =
                new com.google.android.material.dialog.MaterialAlertDialogBuilder(getContext())
                        .setTitle(R.string.proxy_port_title)
                        .setView(form)
                        .setNegativeButton(R.string.ui_cancel, null)
                        .setNeutralButton(R.string.settings_font_reset, null)
                        .setPositiveButton(R.string.settings_font_apply, null)
                        .create();
        portDialog = dialog;
        dialog.setOnDismissListener(
                d -> {
                    if (portDialog == dialog) portDialog = null;
                });
        dialog.setOnShowListener(
                d -> {
                    dialog.getButton(-3)
                            .setOnClickListener(
                                    v -> {
                                        field.setText(
                                                Integer.toString(AppSettings.DEFAULT_PROXY_PORT));
                                        field.selectAll();
                                        box.setError(null);
                                    });
                    dialog.getButton(-1)
                            .setOnClickListener(
                                    v -> {
                                        int value;
                                        try {
                                            String raw = field.getText().toString().trim();
                                            if (!raw.matches("[0-9]{1,5}"))
                                                throw new NumberFormatException();
                                            value = Integer.parseInt(raw);
                                            if (value < 1 || value > 65535)
                                                throw new NumberFormatException();
                                        } catch (NumberFormatException error) {
                                            box.setError(
                                                    getContext()
                                                            .getString(
                                                                    R.string.proxy_port_invalid));
                                            return;
                                        }
                                        if (value == settings.proxyPort()) {
                                            dialog.dismiss();
                                            return;
                                        }
                                        box.setError(null);
                                        field.setEnabled(false);
                                        dialog.setCancelable(false);
                                        for (int id : new int[] {-1, -2, -3})
                                            dialog.getButton(id).setEnabled(false);
                                        actions.proxyPortChanged(value)
                                                .whenComplete(
                                                        (unused, error) ->
                                                                post(
                                                                        () -> {
                                                                            if (portDialog
                                                                                    != dialog)
                                                                                return;
                                                                            if (error == null) {
                                                                                refreshProxyPort();
                                                                                dialog.dismiss();
                                                                            } else {
                                                                                Throwable cause =
                                                                                        error;
                                                                                while (cause
                                                                                                .getCause()
                                                                                        != null)
                                                                                    cause =
                                                                                            cause
                                                                                                    .getCause();
                                                                                field.setEnabled(
                                                                                        true);
                                                                                dialog
                                                                                        .setCancelable(
                                                                                                true);
                                                                                for (int id :
                                                                                        new int[] {
                                                                                            -1, -2,
                                                                                            -3
                                                                                        })
                                                                                    dialog.getButton(
                                                                                                    id)
                                                                                            .setEnabled(
                                                                                                    true);
                                                                                box.setError(
                                                                                        getContext()
                                                                                                .getString(
                                                                                                        R
                                                                                                                .string
                                                                                                                .proxy_port_unavailable,
                                                                                                        value,
                                                                                                        cause
                                                                                                                                .getMessage()
                                                                                                                        == null
                                                                                                                ? cause.getClass()
                                                                                                                        .getSimpleName()
                                                                                                                : cause
                                                                                                                        .getMessage()));
                                                                                field
                                                                                        .requestFocus();
                                                                            }
                                                                        }));
                                    });
                });
        InputDialogs.show(dialog, field);
    }

    private void showProxyAddress() {
        if (listenDialog != null) return;
        LinearLayout body = column(24);
        body.addView(text(R.string.proxy_listen_help, 14, false));
        gap(body, 12);
        RadioGroup choices = new RadioGroup(getContext());
        choices.setOrientation(LinearLayout.VERTICAL);
        choices.setId(R.id.proxy_address_choices);
        body.addView(choices, new LinearLayout.LayoutParams(-1, -2));
        java.util.List<ProxyListenAddress.Option> values = new java.util.ArrayList<>();
        values.add(new ProxyListenAddress.Option(ProxyListenAddress.LOCAL, ""));
        values.add(
                new ProxyListenAddress.Option(
                        ProxyListenAddress.ALL, getContext().getString(R.string.proxy_listen_all)));
        values.addAll(ProxyListenAddress.available());
        String current = settings.proxyListenAddress();
        boolean missing = values.stream().noneMatch(v -> v.address().equals(current));
        if (missing)
            values.add(
                    new ProxyListenAddress.Option(
                            current, getContext().getString(R.string.proxy_listen_unavailable)));
        String[] selected = {current};
        int[] localId = {0};
        for (var option : values) {
            var radio =
                    new com.google.android.material.radiobutton.MaterialRadioButton(getContext());
            radio.setId(View.generateViewId());
            if (option.address().equals(ProxyListenAddress.LOCAL)) localId[0] = radio.getId();
            radio.setText(
                    option.address().equals(ProxyListenAddress.LOCAL)
                            ? getContext().getString(R.string.proxy_listen_local)
                            : option.address() + " · " + option.network());
            radio.setTextSize(16);
            radio.setMinHeight(dp(56));
            radio.setTag(option.address());
            radio.setEnabled(!missing || !option.address().equals(current));
            choices.addView(radio, new RadioGroup.LayoutParams(-1, -2));
            if (option.address().equals(current)) choices.check(radio.getId());
        }
        if (values.size() == 2) body.addView(text(R.string.proxy_listen_no_network, 14, false));
        MaterialTextView error = text("", 14, false);
        error.setId(R.id.proxy_address_error);
        error.setTextColor(color(androidx.appcompat.R.attr.colorError));
        error.setVisibility(View.GONE);
        body.addView(error);
        choices.setOnCheckedChangeListener(
                (group, id) -> {
                    var choice = group.findViewById(id);
                    if (choice == null) return;
                    selected[0] = (String) choice.getTag();
                    error.setVisibility(View.GONE);
                });
        ScrollView scroll = new ScrollView(getContext());
        scroll.addView(body);
        var dialog =
                new com.google.android.material.dialog.MaterialAlertDialogBuilder(getContext())
                        .setTitle(R.string.proxy_listen_title)
                        .setView(scroll)
                        .setNegativeButton(R.string.ui_cancel, null)
                        .setNeutralButton(R.string.settings_font_reset, null)
                        .setPositiveButton(R.string.settings_font_apply, null)
                        .create();
        listenDialog = dialog;
        dialog.setOnDismissListener(
                d -> {
                    if (listenDialog == dialog) listenDialog = null;
                });
        dialog.show();
        dialog.getButton(-3).setOnClickListener(v -> choices.check(localId[0]));
        dialog.getButton(-1)
                .setOnClickListener(
                        v -> {
                            if (selected[0].equals(settings.proxyListenAddress())
                                    && (actions.activeProxyListenAddress() == null
                                            || selected[0].equals(
                                                    actions.activeProxyListenAddress()))) {
                                dialog.dismiss();
                                return;
                            }
                            error.setVisibility(View.GONE);
                            dialog.setCancelable(false);
                            for (int button : new int[] {-1, -2, -3})
                                dialog.getButton(button).setEnabled(false);
                            for (int i = 0; i < choices.getChildCount(); i++)
                                choices.getChildAt(i).setEnabled(false);
                            actions.proxyListenAddressChanged(selected[0])
                                    .whenComplete(
                                            (unused, failure) ->
                                                    post(
                                                            () -> {
                                                                if (listenDialog != dialog) return;
                                                                if (failure == null) {
                                                                    refreshProxyPort();
                                                                    dialog.dismiss();
                                                                } else {
                                                                    Throwable cause = failure;
                                                                    while (cause.getCause() != null)
                                                                        cause = cause.getCause();
                                                                    error.setText(
                                                                            cause.getMessage()
                                                                                            == null
                                                                                    ? getContext()
                                                                                            .getString(
                                                                                                    R
                                                                                                            .string
                                                                                                            .proxy_listen_unavailable)
                                                                                    : cause
                                                                                            .getMessage());
                                                                    error.setVisibility(
                                                                            View.VISIBLE);
                                                                    dialog.setCancelable(true);
                                                                    for (int button :
                                                                            new int[] {-1, -2, -3})
                                                                        dialog.getButton(button)
                                                                                .setEnabled(true);
                                                                    for (int i = 0;
                                                                            i
                                                                                    < choices
                                                                                            .getChildCount();
                                                                            i++) {
                                                                        View child =
                                                                                choices.getChildAt(
                                                                                        i);
                                                                        child.setEnabled(
                                                                                !missing
                                                                                        || !current
                                                                                                .equals(
                                                                                                        child
                                                                                                                .getTag()));
                                                                    }
                                                                }
                                                            }));
                        });
    }

    @Override
    protected void onDetachedFromWindow() {
        if (fontDialog != null) fontDialog.dismiss();
        if (portDialog != null) portDialog.dismiss();
        if (listenDialog != null) listenDialog.dismiss();
        super.onDetachedFromWindow();
    }

    private LinearLayout homeGroup(LinearLayout parent, int title) {
        gap(parent, 20);
        MaterialTextView heading = text(title, 14, true);
        heading.setTextAppearance(R.style.TextAppearance_Gingersnap_TitleMedium_Emphasized);
        heading.setPadding(dp(16), 0, dp(16), dp(12));
        heading.setTag("settings_group:" + getContext().getString(title));
        androidx.core.view.ViewCompat.setAccessibilityHeading(heading, true);
        parent.addView(heading);
        LinearLayout group = column(0);
        parent.addView(group, new LinearLayout.LayoutParams(-1, -2));
        return group;
    }

    private void entry(
            LinearLayout parent, int id, int title, int summary, int icon, Runnable action) {
        entry(parent, id, title, getContext().getString(summary), icon, action);
    }

    private MaterialTextView entry(
            LinearLayout parent, int id, int title, String summary, int icon, Runnable action) {
        MaterialCardView card = card();
        card.setCardBackgroundColor(
                color(com.google.android.material.R.attr.colorSurfaceContainerHigh));
        card.setRadius(dp(4));
        card.setId(id);
        card.setClickable(true);
        card.setFocusable(true);
        androidx.core.view.ViewCompat.setScreenReaderFocusable(card, true);
        card.setOnClickListener(v -> action.run());
        LinearLayout row = new LinearLayout(getContext());
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(12), dp(16), dp(12));
        row.setMinimumHeight(dp(72));
        ImageView leading = new ImageView(getContext());
        leading.setImageResource(icon);
        leading.setImageTintList(
                android.content.res.ColorStateList.valueOf(
                        color(androidx.appcompat.R.attr.colorPrimary)));
        leading.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(leading, new LinearLayout.LayoutParams(dp(24), dp(24)));
        LinearLayout labels = column(0);
        MaterialTextView label = text(title, 17, true);
        label.setTextAppearance(R.style.TextAppearance_Gingersnap_TitleMedium_Emphasized);
        labels.addView(label);
        gap(labels, 4);
        MaterialTextView caption = text(summary, 13, false);
        labels.addView(caption);
        var params = new LinearLayout.LayoutParams(0, -2, 1);
        params.setMarginStart(dp(16));
        params.setMarginEnd(dp(12));
        row.addView(labels, params);
        ImageView next = new ImageView(getContext());
        next.setImageResource(R.drawable.ic_forward);
        next.setImageTintList(
                android.content.res.ColorStateList.valueOf(
                        color(com.google.android.material.R.attr.colorOnSurfaceVariant)));
        next.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(next, new LinearLayout.LayoutParams(dp(20), dp(20)));
        card.addView(row);
        parent.addView(card, new LinearLayout.LayoutParams(-1, -2));
        return caption;
    }

    private MaterialCardView card() {
        MaterialCardView card = new MaterialCardView(getContext());
        card.setCardElevation(0);
        card.setRadius(dp(28));
        card.setStrokeWidth(0);
        card.setStrokeColor(color(com.google.android.material.R.attr.colorOutlineVariant));
        card.setCardBackgroundColor(
                color(com.google.android.material.R.attr.colorSurfaceContainerLow));
        return card;
    }

    private LinearLayout section(LinearLayout parent, int title) {
        MaterialCardView card = card();
        LinearLayout body = column(16);
        MaterialTextView label = text(title, 18, true);
        label.setTextAppearance(R.style.TextAppearance_Gingersnap_TitleMedium_Emphasized);
        body.addView(label);
        gap(body, 16);
        card.addView(body);
        parent.addView(card, new LinearLayout.LayoutParams(-1, -2));
        return body;
    }

    private LinearLayout column(int padding) {
        LinearLayout view = new LinearLayout(getContext());
        view.setOrientation(LinearLayout.VERTICAL);
        view.setPadding(dp(padding), dp(padding), dp(padding), dp(padding));
        return view;
    }

    private MaterialTextView text(int value, int size, boolean bold) {
        return text(getContext().getString(value), size, bold);
    }

    private MaterialTextView text(String value, int size, boolean bold) {
        MaterialTextView view = new MaterialTextView(getContext());
        view.setText(value);
        view.setTextSize(size);
        view.setLineSpacing(dp(3), 1);
        view.setTextColor(
                color(
                        bold
                                ? com.google.android.material.R.attr.colorOnSurface
                                : com.google.android.material.R.attr.colorOnSurfaceVariant));
        if (bold) view.setTypeface(view.getTypeface(), android.graphics.Typeface.BOLD);
        return view;
    }

    private void gap(LinearLayout parent, int height) {
        parent.addView(new View(getContext()), new LinearLayout.LayoutParams(1, dp(height)));
    }

    private int color(int attr) {
        return MaterialColors.getColor(getContext(), attr, "Material theme required");
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}

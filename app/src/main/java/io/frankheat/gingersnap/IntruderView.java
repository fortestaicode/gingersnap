package io.frankheat.gingersnap;

import android.content.Context;
import android.net.Uri;
import android.os.*;
import android.text.*;
import android.text.style.BackgroundColorSpan;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.*;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton;
import com.google.android.material.tabs.TabLayout;
import com.google.android.material.textfield.*;
import com.google.android.material.textview.MaterialTextView;
import java.text.DateFormat;
import java.util.*;
import java.util.function.Consumer;
import static io.frankheat.gingersnap.HttpCodec.*;
import static io.frankheat.gingersnap.IntruderSpec.*;

/** Mobile workspace: numbered sessions, a focused request editor, configuration and paged results. */
@android.annotation.SuppressLint("ViewConstructor")
final class IntruderView extends LinearLayout {
    interface Actions {
        void error(String text);

        void importWordlist();

        void exchange(ProxyEngine.Exchange exchange);

        void editingChanged();
    }

    private final AppCompatActivity activity;
    private final Session session;
    private final IntruderManager manager;
    private final Actions actions;
    private final IntruderDialogs dialogs;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable saveTask = this::persist, queryTask = this::query;
    private final LinearLayout empty, workspace, requestPage, configuration, resultPage;
    private final FrameLayout pages;
    private final TabLayout steps;
    private final RequestDestinationView destination;
    private final NumberedMessageEditText raw;
    private final MaterialButton sessionPicker, runButton, resultOptions;
    private final ExtendedFloatingActionButton markButton;
    private int positionScroll;
    private final MaterialTextView progress, resultsEmpty;
    private final MaterialAutoCompleteTextView runPicker;
    private MessageFindBar requestFind;
    private EditorActionDock requestDock;
    private final TextInputEditText search;
    private final RecyclerView results;
    private final Adapter adapter = new Adapter();
    private String owner = "",
            tab = "",
            run = "",
            requestedTab = "",
            restoredOwner = "",
            restoredTab = "",
            restoredRun = "";
    private int restoredStep;
    private String importOwner = "", importTab = "";
    private int importPosition = -1;
    private List<IntruderStore.Tab> tabs = List.of();
    private IntruderSessionsSheet sessions;
    private List<IntruderStore.Run> runs = List.of();
    private IntruderSpec spec;
    private IntruderStore.Run currentRun;
    private boolean binding, disposed, starting, querying, more, dirty;
    private int payloadIndex, limit = 100;
    private long generation, queryGeneration, lastVersion = -1;
    private CancellationSignal cancellation;
    private IntruderStore.Sort sort = IntruderStore.Sort.ID;
    private boolean ascending;

    IntruderView(AppCompatActivity activity, Session session, Actions actions) {
        super(activity);
        this.activity = activity;
        this.session = session;
        manager = session.intruder;
        this.actions = actions;
        dialogs = new IntruderDialogs(activity, manager);
        setOrientation(VERTICAL);
        setId(R.id.intruder_screen);
        empty = column(0);
        ScrollView emptyScroll = new ScrollView(activity);
        emptyScroll.setFillViewport(true);
        empty.addView(emptyScroll, new LayoutParams(-1, -1));
        LinearLayout emptyContent = column(24);
        emptyContent.setGravity(Gravity.CENTER);
        emptyScroll.addView(emptyContent, new ScrollView.LayoutParams(-1, -2));
        MaterialTextView welcome = text("Automate requests", 28);
        welcome.setTextAppearance(R.style.TextAppearance_Gingersnap_HeadlineLarge_Emphasized);
        welcome.setGravity(Gravity.CENTER);
        welcome.setMaxWidth(dp(560));
        emptyContent.addView(welcome, new LayoutParams(-2, -2));
        MaterialTextView explanation =
                text(
                        "Send a request to Intruder, or create a session to configure payloads and compare responses.",
                        16);
        explanation.setGravity(Gravity.CENTER);
        explanation.setMaxWidth(dp(560));
        LayoutParams explanationParams = new LayoutParams(-2, -2);
        explanationParams.topMargin = dp(12);
        emptyContent.addView(explanation, explanationParams);
        MaterialButton create =
                new MaterialButton(
                        new androidx.appcompat.view.ContextThemeWrapper(
                                activity, R.style.ThemeOverlay_Gingersnap_Expressive_CreateButton));
        create.setText(R.string.intruder_new_session);
        create.setAllCaps(false);
        create.setIconResource(R.drawable.ic_add);
        create.setId(R.id.intruder_create);
        create.setOnClickListener(v -> create(IntruderSpec.empty()));
        create.setMinHeight(dp(56));
        create.setInsetTop(0);
        create.setInsetBottom(0);
        LayoutParams createParams = new LayoutParams(-2, -2);
        createParams.topMargin = dp(24);
        createParams.gravity = Gravity.CENTER_HORIZONTAL;
        emptyContent.addView(create, createParams);
        addView(empty, new LayoutParams(-1, 0, 1));
        workspace = column(0);
        addView(workspace, new LayoutParams(-1, 0, 1));
        var contextBar = new EditorContextBar(activity);
        contextBar.setId(R.id.intruder_context_bar);
        destination = new RequestDestinationView(activity);
        destination.setId(R.id.intruder_destination);
        contextBar.addView(destination, new LayoutParams(0, dp(48), 1));
        sessionPicker =
                EditorContextBar.picker(
                        activity, R.id.intruder_session_options, this::showSessions);
        contextBar.addView(sessionPicker, new LayoutParams(-2, dp(48)));
        workspace.addView(contextBar, new LayoutParams(-1, dp(48)));
        runButton =
                EditorActions.primary(
                        activity,
                        R.id.intruder_run,
                        R.string.intruder_run_action,
                        R.drawable.ic_play,
                        this::run);
        steps =
                new TabLayout(
                        new androidx.appcompat.view.ContextThemeWrapper(
                                activity, R.style.ThemeOverlay_Gingersnap_ToolSelector));
        steps.setId(R.id.intruder_steps);
        steps.setTabMode(TabLayout.MODE_FIXED);
        steps.setTabGravity(TabLayout.GRAVITY_FILL);
        ExpressiveUi.selector(steps, false);
        for (String title : List.of("Request", "Configure", "Results"))
            steps.addTab(steps.newTab().setText(title));
        var stepBar = new EditorContextBar(activity);
        stepBar.addView(steps, new LayoutParams(-1, dp(48)));
        workspace.addView(stepBar, new LayoutParams(-1, dp(48)));
        pages = new FrameLayout(activity);
        requestPage = column(0);
        raw = new NumberedMessageEditText(activity);
        raw.setId(R.id.intruder_raw);
        raw.setSaveEnabled(false);
        raw.setSaveFromParentEnabled(false);
        raw.setGravity(Gravity.TOP | Gravity.START);
        raw.setInputType(
                android.text.InputType.TYPE_CLASS_TEXT
                        | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                        | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        FontSizing.applyEditor(raw);
        raw.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        raw.setHorizontallyScrolling(false);
        ScreenWidgets.messageLineBreaks(raw);
        raw.setPadding(dp(12), dp(8), dp(12), dp(8));
        raw.setFilters(new InputFilter[] {new InputFilter.LengthFilter(RequestDraft.EDIT_LIMIT)});
        boolean dark =
                (getResources().getConfiguration().uiMode
                                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                        == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        raw.setBackgroundColor(
                new AppSettings(activity).messageTheme() == AppSettings.MessageTheme.PLAIN
                        ? color(com.google.android.material.R.attr.colorSurface)
                        : new HttpTheme(dark).background);
        TrafficHighlighter.attach(raw);
        raw.setOnFocusChangeListener((v, focus) -> actions.editingChanged());
        requestPage.addView(raw, new LayoutParams(-1, 0, 1));
        watch(
                raw,
                () -> {
                    if (!binding && spec != null) {
                        spec = spec.draft(destination.getText(), raw.getText().toString());
                        scheduleSave();
                        positions();
                    }
                });
        destination.onChanged(
                () -> {
                    if (!binding && spec != null) {
                        spec = spec.draft(destination.getText(), raw.getText().toString());
                        scheduleSave();
                    }
                });
        markButton =
                EditorActions.secondary(
                        activity,
                        R.id.intruder_add_position,
                        R.string.editor_add_position,
                        R.drawable.ic_target,
                        this::addPosition);
        markButton.setCollapsedSize(dp(48));
        raw.setOnScrollChangeListener(
                (view, x, y, oldX, oldY) -> {
                    if (binding || !raw.isShown()) return;
                    if (y == 0) {
                        positionScroll = 0;
                        markButton.extend();
                        return;
                    }
                    int delta = y - oldY;
                    if (delta == 0) return;
                    if (Integer.signum(delta) != Integer.signum(positionScroll)) positionScroll = 0;
                    positionScroll += delta;
                    // Accumulate small movements so a tiny reversal does not toggle the label.
                    if (Math.abs(positionScroll) >= dp(12)) {
                        if (positionScroll > 0) markButton.shrink();
                        else markButton.extend();
                        positionScroll = 0;
                    }
                });
        var editorOptions =
                EditorActions.options(
                        activity,
                        R.id.intruder_editor_options,
                        R.string.repeater_tab_options,
                        () -> {});
        LinearLayout editing = column(0);
        requestPage.removeView(raw);
        editing.addView(raw, new LayoutParams(-1, 0, 1));
        requestFind =
                new MessageFindBar(
                        activity,
                        new MessageFindBar.Target() {
                            public CharSequence snapshot() {
                                return raw.getText().toString();
                            }

                            public void highlight(MessageMatches matches, int at) {
                                MessageFindBar.highlight(raw, 0, matches, at);
                            }

                            public void reveal(int start, int length) {
                                MessageFindBar.scroll(raw, start);
                            }
                        });
        editing.addView(requestFind, new LayoutParams(-1, -2));
        requestPage.addView(editing, new LayoutParams(-1, 0, 1));
        watch(
                raw,
                () -> {
                    if (requestFind.active()) requestFind.changed();
                });
        raw.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, or, ob) -> {
                    if (b - t != ob - ot && requestFind.active())
                        raw.post(requestFind::revealCurrent);
                });
        editorOptions.setOnClickListener(
                v -> {
                    var menu = EditorMenu.popup(editorOptions);
                    androidx.core.view.MenuCompat.setGroupDividerEnabled(menu.getMenu(), true);
                    if (requestPage.isShown()) {
                        menu.getMenu()
                                .add(0, R.id.message_find_button, 0, R.string.message_find)
                                .setOnMenuItemClickListener(
                                        item -> {
                                            EditorMenu.afterPopup(requestPage, requestFind::open);
                                            return true;
                                        });
                        menu.getMenu()
                                .add(1, View.generateViewId(), 11, "Remove position")
                                .setOnMenuItemClickListener(
                                        item -> {
                                            removePosition();
                                            return true;
                                        });
                        menu.getMenu()
                                .add(1, View.generateViewId(), 12, "Clear positions")
                                .setOnMenuItemClickListener(
                                        item -> {
                                            clearPositions();
                                            return true;
                                        });
                    }
                    addSessionActions(menu.getMenu());
                    menu.show();
                });
        configuration = column(16);
        resultPage = column(12);
        pages.addView(requestPage, new FrameLayout.LayoutParams(-1, -1));
        ScrollView configScroll = new ScrollView(activity);
        LinearLayout configHost = column(0);
        configHost.addView(configuration, new LayoutParams(-1, -2));
        AdaptiveLayout.readable(configHost, configuration);
        configScroll.addView(configHost);
        configScroll.setTag("configuration");
        pages.addView(configScroll, new FrameLayout.LayoutParams(-1, -1));
        pages.addView(resultPage, new FrameLayout.LayoutParams(-1, -1));
        TextInputLayout picker =
                new TextInputLayout(
                        activity,
                        null,
                        com.google.android.material.R.attr
                                .textInputOutlinedExposedDropdownMenuStyle);
        picker.setHint("Run history");
        runPicker = new MaterialAutoCompleteTextView(picker.getContext());
        runPicker.setInputType(android.text.InputType.TYPE_NULL);
        picker.addView(runPicker);
        resultPage.addView(picker, new LayoutParams(-1, -2));
        runPicker.setOnItemClickListener(
                (p, v, index, id) -> {
                    if (index < runs.size()) selectRun(runs.get(index));
                });
        progress = text("", 13);
        progress.setPadding(0, dp(8), 0, dp(8));
        resultPage.addView(progress);
        LinearLayout resultSearch = row();
        ToolSearchBar searchBox =
                new ToolSearchBar(activity, R.id.intruder_search, R.string.intruder_search);
        search = searchBox.input;
        resultSearch.addView(searchBox, new LayoutParams(0, -2, 1));
        resultOptions = icon(R.drawable.ic_more, "Result options", this::resultMenu);
        resultSearch.addView(resultOptions, new LayoutParams(dp(48), dp(48)));
        resultPage.addView(resultSearch);
        watch(
                search,
                () -> {
                    if (!binding) resetResultSearch();
                });
        // Live layout updates (dy == 0) must not expand the result window without scrolling.
        FrameLayout listBody = new FrameLayout(activity);
        results = new RecyclerView(activity);
        results.setId(R.id.intruder_results);
        results.setLayoutManager(new LinearLayoutManager(activity));
        results.setAdapter(adapter);
        if (results.getItemAnimator() instanceof SimpleItemAnimator animation)
            animation.setSupportsChangeAnimations(false);
        results.addOnScrollListener(
                new RecyclerView.OnScrollListener() {
                    public void onScrolled(@NonNull RecyclerView view, int dx, int dy) {
                        if (dy > 0
                                && more
                                && !querying
                                && ((LinearLayoutManager) results.getLayoutManager())
                                                .findLastVisibleItemPosition()
                                        >= adapter.getItemCount() - 15) {
                            limit += 100;
                            query();
                        }
                    }
                });
        listBody.addView(results, new FrameLayout.LayoutParams(-1, -1));
        resultsEmpty = text("Run this session to compare responses.", 15);
        resultsEmpty.setGravity(Gravity.CENTER);
        listBody.addView(resultsEmpty, new FrameLayout.LayoutParams(-1, -1));
        resultPage.addView(listBody, new LayoutParams(-1, 0, 1));
        var panels =
                new MessagePaneLayout(
                        activity,
                        pages,
                        null,
                        new View(activity),
                        null,
                        new LinearLayout(activity),
                        View.NO_ID,
                        View.NO_ID,
                        View.NO_ID);
        panels.optionsVisible(false);
        requestDock =
                new EditorActionDock(
                        activity,
                        panels,
                        runButton,
                        editorOptions,
                        markButton,
                        () -> requestFind.isShown() ? requestFind.getHeight() : 0,
                        extra -> {
                            raw.editorBottomPadding(dp(8), extra);
                            configuration.setPadding(dp(16), dp(16), dp(16), dp(16) + extra);
                            results.setPadding(0, 0, 0, extra);
                            results.setClipToPadding(false);
                        });
        requestDock.ids(R.id.intruder_editor_surface, R.id.intruder_floating_actions);
        workspace.addView(requestDock, new LayoutParams(-1, 0, 1));
        requestFind.onActiveChanged(requestDock::refresh);
        steps.addOnTabSelectedListener(
                new TabLayout.OnTabSelectedListener() {
                    public void onTabSelected(TabLayout.Tab tab) {
                        finishEditing();
                        showPage();
                    }

                    public void onTabUnselected(TabLayout.Tab tab) {}

                    public void onTabReselected(TabLayout.Tab tab) {
                        scrollToTop();
                    }
                });
        showWorkspace();
        showPage();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private int color(int attr) {
        return MaterialColors.getColor(this, attr);
    }

    private LinearLayout column(int pad) {
        LinearLayout view = new LinearLayout(activity);
        view.setOrientation(VERTICAL);
        view.setPadding(dp(pad), dp(pad), dp(pad), dp(pad));
        return view;
    }

    private LinearLayout row() {
        LinearLayout view = new LinearLayout(activity);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    private MaterialTextView text(String value, int size) {
        MaterialTextView view = new MaterialTextView(activity);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color(com.google.android.material.R.attr.colorOnSurface));
        return view;
    }

    private MaterialCardView card() {
        MaterialCardView card = new MaterialCardView(activity);
        card.setRadius(dp(20));
        card.setCardElevation(0);
        card.setStrokeWidth(0);
        card.setCardBackgroundColor(
                color(com.google.android.material.R.attr.colorSurfaceContainerLow));
        return card;
    }

    private MaterialButton button(String label, Runnable action) {
        MaterialButton button = new MaterialButton(activity);
        button.setText(label);
        button.setAllCaps(false);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private MaterialButton icon(int drawable, String label, Runnable action) {
        MaterialButton button =
                new MaterialButton(
                        new androidx.appcompat.view.ContextThemeWrapper(
                                activity, R.style.ThemeOverlay_Gingersnap_TextButton));
        button.setText("");
        button.setIconResource(drawable);
        button.setIconPadding(0);
        button.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(dp(12), 0, dp(12), 0);
        button.setContentDescription(label);
        button.setTooltipText(label);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private void watch(EditText view, Runnable change) {
        view.addTextChangedListener(
                new TextWatcher() {
                    public void beforeTextChanged(
                            CharSequence s, int start, int count, int after) {}

                    public void onTextChanged(CharSequence s, int start, int before, int count) {
                        change.run();
                    }

                    public void afterTextChanged(Editable e) {}
                });
    }

    private <T> void result(java.util.concurrent.CompletableFuture<T> future, Consumer<T> success) {
        future.whenComplete(
                (value, error) ->
                        ui.post(
                                () -> {
                                    if (disposed) return;
                                    if (error != null) actions.error(IntruderRun.message(error));
                                    else success.accept(value);
                                }));
    }

    void refresh() {
        if (disposed) return;
        String current = session.projectId();
        if (!owner.equals(current)) {
            closeSessions();
            persist();
            owner = current;
            tab = "";
            run = "";
            spec = null;
            tabs = List.of();
            currentRun = null;
            generation++;
            showWorkspace();
            if (!owner.isEmpty()) reloadWorkspace();
        }
        if (isShown() && lastVersion != manager.version.get()) {
            lastVersion = manager.version.get();
            if (!run.isEmpty()) query();
        }
    }

    private void showWorkspace() {
        boolean has = spec != null && !tab.isEmpty();
        empty.setVisibility(has ? GONE : VISIBLE);
        workspace.setVisibility(has ? VISIBLE : GONE);
        runButton.setEnabled(has && !starting);
    }

    void open(String tab) {
        requestedTab = tab;
        reloadWorkspace();
    }

    private void reloadWorkspace() {
        closeSessions();
        String project = owner;
        if (project.isEmpty()) return;
        long ticket = ++generation;
        result(
                manager.workspace(project),
                state -> {
                    if (ticket != generation || !project.equals(owner)) return;
                    tabs = state.tabs();
                    String selected =
                            !requestedTab.isEmpty()
                                    ? requestedTab
                                    : owner.equals(restoredOwner)
                                                    && tabs.stream()
                                                            .anyMatch(
                                                                    t -> t.id().equals(restoredTab))
                                            ? restoredTab
                                            : state.selected();
                    requestedTab = "";
                    boolean found = false;
                    for (var entry : tabs) if (entry.id().equals(selected)) found = true;
                    if (!found) selected = tabs.isEmpty() ? "" : tabs.get(0).id();
                    if (selected.isEmpty()) {
                        tab = "";
                        spec = null;
                        showWorkspace();
                        return;
                    }
                    if (selected.equals(tab) && spec != null) {
                        renderSessions();
                        return;
                    }
                    selectSession(selected);
                });
    }

    private void selectSession(String selected) {
        persist();
        tab = selected;
        spec = null;
        run = "";
        currentRun = null;
        payloadIndex = 0;
        manager.select(owner, tab);
        long ticket = ++generation;
        String project = owner, id = tab;
        result(
                manager.draft(project, id),
                draft -> {
                    if (ticket != generation || !id.equals(tab) || !project.equals(owner)) return;
                    spec = draft;
                    binding = true;
                    destination.setText(spec.url());
                    raw.setText(spec.template());
                    binding = false;
                    positions();
                    renderSessions();
                    showWorkspace();
                    configure();
                    boolean restore = owner.equals(restoredOwner) && tab.equals(restoredTab);
                    steps.getTabAt(restore ? restoredStep : 0).select();
                    loadRuns(restore ? restoredRun : "");
                    restoredTab = "";
                });
    }

    private void renderSessions() {
        String label =
                tabs.stream()
                        .filter(entry -> entry.id().equals(tab))
                        .map(IntruderStore.Tab::label)
                        .findFirst()
                        .orElse("");
        sessionPicker.setText(label);
        sessionPicker.setContentDescription("Current session: " + label);
        controls();
    }

    private void controls() {
        boolean active =
                currentRun != null && currentRun.active() && manager.active(currentRun.id());
        runButton.setText(
                starting
                        ? "Starting…"
                        : active
                                ? (currentRun.state().equals("Paused") ? "Resume" : "Pause")
                                : "Run");
        runButton.setIconResource(
                active && !currentRun.state().equals("Paused")
                        ? R.drawable.ic_pause
                        : R.drawable.ic_play);
        runButton.setEnabled(spec != null && !starting);
        runButton.setContentDescription(runButton.getText());
    }

    private void showPage() {
        int page = steps.getSelectedTabPosition();
        markButton.setVisibility(page == 0 ? VISIBLE : GONE);
        requestDock.refresh();
        requestPage.setVisibility(page == 0 ? VISIBLE : GONE);
        if (page != 0 && requestFind.active()) requestFind.close();
        pages.findViewWithTag("configuration").setVisibility(page == 1 ? VISIBLE : GONE);
        resultPage.setVisibility(page == 2 ? VISIBLE : GONE);
        if (page == 1) configure();
        if (page == 2 && !run.isEmpty()) query();
    }

    private void setSpec(IntruderSpec next) {
        spec = next;
        binding = true;
        destination.setText(next.url());
        if (!raw.getText().toString().equals(next.template())) raw.setText(next.template());
        binding = false;
        scheduleSave();
        positions();
        configure();
    }

    private void scheduleSave() {
        dirty = true;
        ui.removeCallbacks(saveTask);
        ui.postDelayed(saveTask, 600);
    }

    void persist() {
        ui.removeCallbacks(saveTask);
        if (dirty && spec != null && !owner.isEmpty() && !tab.isEmpty()) {
            dirty = false;
            spec = spec.draft(destination.getText(), raw.getText().toString());
            String project = owner;
            manager.save(project, tab, spec)
                    .exceptionally(
                            error -> {
                                ui.post(
                                        () -> {
                                            if (!disposed && project.equals(owner))
                                                actions.error(IntruderRun.message(error));
                                        });
                                return null;
                            });
        }
    }

    private static final class MarkSpan extends BackgroundColorSpan {
        MarkSpan(int color) {
            super(color);
        }
    }

    private void positions() {
        Editable text = raw.getText();
        for (var span : text.getSpans(0, text.length(), MarkSpan.class)) text.removeSpan(span);
        try {
            var positions = IntruderPlan.positions(text.toString());
            for (var position : positions)
                text.setSpan(
                        new MarkSpan(
                                androidx.core.graphics.ColorUtils.setAlphaComponent(
                                        color(androidx.appcompat.R.attr.colorPrimary), 48)),
                        position.start(),
                        position.end(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        } catch (IllegalArgumentException ignored) {
            /* Incomplete markers are validated when starting the run. */
        }
    }

    private void removePosition() {
        try {
            int caret = raw.getSelectionStart();
            for (var p : IntruderPlan.positions(raw.getText().toString()))
                if (caret >= p.start() && caret <= p.end()) {
                    raw.getText().delete(p.end() - 1, p.end());
                    raw.getText().delete(p.start(), p.start() + 1);
                    return;
                }
            actions.error("Place the cursor inside a position");
        } catch (IllegalArgumentException e) {
            actions.error(e.getMessage());
        }
    }

    private void clearPositions() {
        raw.setText(IntruderPlan.strip(raw.getText().toString()));
    }

    private void addPosition() {
        if (spec == null) return;
        int start = Math.max(0, raw.getSelectionStart()),
                end = Math.max(start, raw.getSelectionEnd());
        try {
            for (var p : IntruderPlan.positions(raw.getText().toString()))
                if (start > p.start() && start < p.end()
                        || end > p.start() && end < p.end()
                        || start <= p.start() && end >= p.end())
                    throw new IllegalArgumentException("Select text outside an existing position");
            if (raw.getText().subSequence(start, end).toString().indexOf(IntruderPlan.MARK) >= 0)
                throw new IllegalArgumentException("Positions cannot overlap");
            String marked = "§" + raw.getText().subSequence(start, end) + "§";
            raw.getText().replace(start, end, marked);
            raw.setSelection(start + 1, start + marked.length() - 1);
        } catch (IllegalArgumentException e) {
            actions.error(e.getMessage());
        }
    }

    boolean editing() {
        return requestPage.isShown() && raw.hasFocus();
    }

    void finishEditing() {
        raw.clearFocus();
        ((InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(getWindowToken(), 0);
        actions.editingChanged();
    }

    private void configure() {
        if (spec == null) return;
        configuration.removeAllViews();
        TextInputLayout strategy =
                new TextInputLayout(
                        activity,
                        null,
                        com.google.android.material.R.attr
                                .textInputOutlinedExposedDropdownMenuStyle);
        strategy.setHint("Strategy");
        MaterialAutoCompleteTextView selector =
                new MaterialAutoCompleteTextView(strategy.getContext());
        selector.setInputType(android.text.InputType.TYPE_NULL);
        selector.setSimpleItems(
                Arrays.stream(Strategy.values()).map(IntruderDialogs::name).toArray(String[]::new));
        selector.setText(IntruderDialogs.name(spec.strategy()), false);
        strategy.addView(selector);
        configuration.addView(strategy);
        selector.setOnItemClickListener(
                (p, v, index, id) -> setSpec(spec.strategy(Strategy.values()[index])));
        MaterialTextView help =
                text(
                        switch (spec.strategy()) {
                            case ALL ->
                                    "One payload set replaces every position with the same value.";
                            case SEQUENTIAL ->
                                    "One payload set is applied to one position at a time; other values stay unchanged.";
                            case PARALLEL ->
                                    "Each position has its own set. Equal-length sets advance together.";
                            case MATRIX ->
                                    "Each position has its own set. All combinations are generated.";
                        },
                        13);
        help.setPadding(0, dp(8), 0, dp(16));
        configuration.addView(help);
        int positions;
        try {
            positions = IntruderPlan.positions(spec.template()).size();
        } catch (IllegalArgumentException e) {
            positions = 0;
        }
        boolean shared = spec.strategy() == Strategy.ALL || spec.strategy() == Strategy.SEQUENTIAL;
        int count = shared ? 1 : Math.max(1, positions);
        payloadIndex = Math.min(payloadIndex, count - 1);
        HorizontalScrollView picker = new HorizontalScrollView(activity);
        LinearLayout choices = row();
        for (int i = 0; i < count; i++) {
            int index = i;
            MaterialButton chip =
                    button(
                            shared ? "Payload set" : "Position " + (i + 1),
                            () -> {
                                payloadIndex = index;
                                configure();
                            });
            ExpressiveUi.workItem(chip, index == payloadIndex);
            choices.addView(chip, new LayoutParams(-2, dp(48)));
        }
        picker.addView(choices);
        if (count > 1) configuration.addView(picker);
        Payload payload =
                payloadIndex < spec.payloads().size()
                        ? spec.payloads().get(payloadIndex)
                        : Payload.defaults();
        entry("Payload", IntruderDialogs.name(payload.kind()), () -> editPayload(payload));
        entry(
                "Preprocessors",
                payload.processors().size() + " transformations",
                () ->
                        dialogs.processors(
                                payload.processors(),
                                next -> {
                                    Payload p =
                                            new Payload(
                                                    payload.kind(),
                                                    payload.text(),
                                                    payload.file(),
                                                    payload.start(),
                                                    payload.end(),
                                                    payload.step(),
                                                    payload.digits(),
                                                    payload.count(),
                                                    next);
                                    setSpec(spec.payload(payloadIndex, p));
                                }));
        entry(
                "Extractors",
                spec.extractors().size() + " result columns",
                () ->
                        dialogs.extractors(
                                spec.extractors(), next -> setSpec(spec.extractors(next))));
        entry(
                "Settings",
                spec.workers() + " workers · " + spec.delayMs() + " ms delay",
                () -> dialogs.settings(spec, this::setSpec));
    }

    private void entry(String title, String summary, Runnable action) {
        MaterialCardView box = card();
        box.setTag("intruder-config:" + title);
        LinearLayout line = row();
        line.setPadding(dp(16), dp(12), dp(8), dp(12));
        LinearLayout content = column(0);
        MaterialTextView label = text(title, 17);
        label.setTextAppearance(R.style.TextAppearance_Gingersnap_TitleMedium_Emphasized);
        content.addView(label);
        MaterialTextView sub = text(summary, 13);
        sub.setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant));
        content.addView(sub);
        line.addView(content, new LayoutParams(0, -2, 1));
        line.addView(icon(R.drawable.ic_forward, title, action), new LayoutParams(dp(48), dp(48)));
        box.addView(line);
        box.setOnClickListener(v -> action.run());
        LayoutParams params = new LayoutParams(-1, -2);
        params.topMargin = dp(8);
        configuration.addView(box, params);
    }

    private void editPayload(Payload payload) {
        int index = payloadIndex;
        String project = owner, id = tab;
        result(
                manager.wordlists(owner),
                files -> {
                    if (!project.equals(owner) || !id.equals(tab)) return;
                    dialogs.payload(
                            index,
                            payload,
                            files,
                            next -> setSpec(spec.payload(index, next)),
                            next -> {
                                importOwner = project;
                                importTab = id;
                                importPosition = index;
                                persist();
                                actions.importWordlist();
                            });
                });
    }

    void imported(Uri uri) {
        if (uri == null) {
            importOwner = "";
            importTab = "";
            importPosition = -1;
            return;
        }
        String project = importOwner, id = importTab;
        int index = importPosition;
        importOwner = "";
        importTab = "";
        importPosition = -1;
        if (project.isEmpty() || id.isEmpty() || index < 0) return;
        result(
                manager.importWordlist(project, uri)
                        .thenCompose(
                                file ->
                                        manager.draft(project, id)
                                                .thenCompose(
                                                        draft -> {
                                                            Payload p =
                                                                    index < draft.payloads().size()
                                                                            ? draft.payloads()
                                                                                    .get(index)
                                                                            : Payload.defaults();
                                                            IntruderSpec next =
                                                                    draft.payload(
                                                                            index,
                                                                            p.withFile(file.id()));
                                                            return manager.save(project, id, next)
                                                                    .thenApply(ignored -> next);
                                                        })),
                next -> {
                    if (project.equals(owner) && id.equals(tab)) setSpec(next);
                });
    }

    private void create(IntruderSpec input) {
        String project = session.projectId();
        if (project.isEmpty()) return;
        result(
                manager.create(project, input),
                created -> {
                    if (project.equals(owner)) {
                        requestedTab = created.id();
                        reloadWorkspace();
                    }
                });
    }

    private void showSessions() {
        if (sessions != null
                || disposed
                || spec == null
                || session.changingProject
                || !owner.equals(session.projectId())) return;
        long activation = session.projectVersion();
        var sheet =
                new IntruderSessionsSheet(
                        activity,
                        manager,
                        tabs,
                        tab,
                        spec,
                        this::reorderSessions,
                        (target, anchor) -> {
                            var menu = EditorMenu.popup(anchor);
                            androidx.core.view.MenuCompat.setGroupDividerEnabled(
                                    menu.getMenu(), true);
                            addSessionActions(menu.getMenu(), target);
                            menu.show();
                        },
                        selected -> {
                            if (disposed
                                    || session.changingProject
                                    || activation != session.projectVersion()
                                    || !owner.equals(session.projectId())) return;
                            if (selected == null) create(IntruderSpec.empty());
                            else if (!selected.equals(tab)) selectSession(selected);
                        });
        sessions = sheet;
        sheet.setOnDismissListener(
                d -> {
                    if (sessions == sheet) sessions = null;
                });
        sheet.show();
    }

    private void reorderSessions(List<IntruderStore.Tab> ordered) {
        if (sessions == null || !sessions.isShowing() || !available(ordered.get(0))) return;
        tabs = ordered;
        String project = owner;
        manager.reorder(project, ordered)
                .whenCompleteAsync(
                        (ignored, error) -> {
                            if (error != null && !disposed && project.equals(owner)) {
                                actions.error(IntruderRun.message(error));
                                reloadWorkspace();
                            }
                        },
                        ui::post);
    }

    private void closeSessions() {
        if (sessions != null) sessions.dismiss();
        sessions = null;
    }

    private void addSessionActions(Menu menu) {
        if (currentRun != null && currentRun.active() && manager.active(run))
            menu.add(2, R.id.intruder_stop, 19, "Stop run")
                    .setIcon(R.drawable.ic_stop)
                    .setOnMenuItemClickListener(
                            item -> {
                                manager.stop(run);
                                return true;
                            });
        menu.add(2, View.generateViewId(), 20, R.string.intruder_new_session)
                .setOnMenuItemClickListener(
                        item -> {
                            create(IntruderSpec.empty());
                            return true;
                        });
        if (spec != null)
            tabs.stream()
                    .filter(t -> t.id().equals(tab))
                    .findFirst()
                    .ifPresent(target -> addSessionActions(menu, target));
    }

    private boolean available(IntruderStore.Tab target) {
        return !disposed
                && !session.changingProject
                && owner.equals(session.projectId())
                && target.project().equals(owner)
                && tabs.contains(target);
    }

    private void addSessionActions(Menu menu, IntruderStore.Tab target) {
        menu.add(2, View.generateViewId(), 21, "Duplicate session")
                .setOnMenuItemClickListener(
                        item -> {
                            if (!available(target)) return true;
                            closeSessions();
                            if (target.id().equals(tab)) {
                                persist();
                                if (spec != null) create(spec);
                            } else {
                                long ticket = generation;
                                result(
                                        manager.draft(owner, target.id()),
                                        draft -> {
                                            if (ticket == generation && available(target))
                                                create(draft);
                                        });
                            }
                            return true;
                        });
        menu.add(2, View.generateViewId(), 22, "Rename session")
                .setOnMenuItemClickListener(
                        item -> {
                            if (available(target)) renameSession(target);
                            return true;
                        });
        int index = tabs.indexOf(target);
        if (index < 0) return;
        deleteAction(menu, 30, "Delete session", target, List.of(target));
        deleteAction(menu, 31, "Delete sessions above", target, tabs.subList(0, index));
        deleteAction(
                menu, 32, "Delete sessions below", target, tabs.subList(index + 1, tabs.size()));
        deleteAction(
                menu,
                33,
                "Delete other sessions",
                target,
                tabs.stream().filter(t -> !t.equals(target)).toList());
    }

    private void deleteAction(
            Menu menu,
            int order,
            String label,
            IntruderStore.Tab target,
            List<IntruderStore.Tab> affected) {
        var snapshot = tabs;
        menu.add(3, View.generateViewId(), order, label)
                .setEnabled(!affected.isEmpty())
                .setOnMenuItemClickListener(
                        item -> {
                            if (tabs == snapshot && available(target))
                                deleteSessions(target, affected);
                            return true;
                        });
    }

    private void renameSession(IntruderStore.Tab target) {
        TextInputLayout box =
                new TextInputLayout(
                        activity, null, com.google.android.material.R.attr.textInputOutlinedStyle);
        box.setHint("Session name");
        TextInputEditText name = new TextInputEditText(box.getContext());
        name.setSingleLine(true);
        name.setText(target.label());
        name.selectAll();
        box.addView(name);
        LinearLayout content = column(20);
        content.addView(box);
        var dialog =
                new MaterialAlertDialogBuilder(activity)
                        .setTitle("Rename session")
                        .setView(content)
                        .setNegativeButton(R.string.ui_cancel, null)
                        .setPositiveButton(
                                "Save",
                                (d, w) -> {
                                    if (!available(target)) return;
                                    result(
                                            manager.rename(
                                                    owner, target.id(), name.getText().toString()),
                                            ignored -> {
                                                if (target.project().equals(owner))
                                                    reloadWorkspace();
                                            });
                                })
                        .create();
        InputDialogs.show(dialog, name);
    }

    private void deleteSessions(IntruderStore.Tab target, List<IntruderStore.Tab> affected) {
        var snapshot = tabs;
        Set<String> ids = new HashSet<>();
        for (var entry : affected) ids.add(entry.id());
        String title =
                affected.size() == 1
                        ? "Delete session “" + affected.get(0).label() + "”?"
                        : "Delete " + affected.size() + " sessions?";
        String message =
                affected.size() == 1
                        ? "Delete its configuration and Intruder runs?"
                        : "Their configurations and runs will be deleted. Session “"
                                + target.label()
                                + "” will be kept.";
        new MaterialAlertDialogBuilder(activity)
                .setTitle(title)
                .setMessage(message + " Requests already captured in History are kept.")
                .setNegativeButton(R.string.ui_cancel, null)
                .setPositiveButton(
                        "Delete",
                        (d, w) -> {
                            if (tabs != snapshot || !available(target)) return;
                            closeSessions();
                            if (ids.contains(tab)) persist();
                            String fallback =
                                    ids.contains(tab) && !ids.contains(target.id())
                                            ? target.id()
                                            : null;
                            result(
                                    manager.delete(owner, ids, fallback),
                                    ignored -> {
                                        if (!target.project().equals(owner)) return;
                                        if (ids.contains(tab)) {
                                            spec = null;
                                            tab = "";
                                            run = "";
                                        }
                                        reloadWorkspace();
                                    });
                        })
                .show();
    }

    private void run() {
        if (spec == null) return;
        finishEditing();
        if (currentRun != null && currentRun.active() && manager.active(run)) {
            manager.pause(run, !currentRun.state().equals("Paused"));
            return;
        }
        persist();
        starting = true;
        controls();
        String project = owner, id = tab;
        manager.start(project, id, spec)
                .whenComplete(
                        (created, error) ->
                                ui.post(
                                        () -> {
                                            if (disposed) return;
                                            starting = false;
                                            controls();
                                            if (error != null) {
                                                actions.error(IntruderRun.message(error));
                                                return;
                                            }
                                            if (project.equals(owner) && id.equals(tab)) {
                                                run = created.id();
                                                currentRun = created;
                                                steps.getTabAt(2).select();
                                                loadRuns(run);
                                                controls();
                                            }
                                        }));
    }

    private void loadRuns(String preferred) {
        String project = owner, id = tab;
        long ticket = generation;
        result(
                manager.runs(project, id),
                records -> {
                    if (ticket != generation || !id.equals(tab) || !project.equals(owner)) return;
                    runs = records;
                    List<String> labels = new ArrayList<>();
                    DateFormat date =
                            DateFormat.getDateTimeInstance(
                                    DateFormat.SHORT, DateFormat.MEDIUM, Locale.ENGLISH);
                    for (int i = 0; i < runs.size(); i++)
                        labels.add(
                                "Run "
                                        + (runs.size() - i)
                                        + " · "
                                        + date.format(new Date(runs.get(i).created())));
                    runPicker.setSimpleItems(labels.toArray(String[]::new));
                    IntruderStore.Run selected =
                            records.stream()
                                    .filter(r -> r.id().equals(preferred))
                                    .findFirst()
                                    .orElse(records.isEmpty() ? null : records.get(0));
                    if (selected != null) selectRun(selected);
                    else {
                        run = "";
                        currentRun = null;
                        runPicker.setText("", false);
                        adapter.submitList(List.of());
                        progress.setText("");
                        resultsEmpty.setVisibility(VISIBLE);
                        controls();
                    }
                });
    }

    private void selectRun(IntruderStore.Run selected) {
        boolean changed = !run.equals(selected.id());
        run = selected.id();
        currentRun = selected;
        int index = runs.indexOf(selected);
        if (index >= 0) {
            DateFormat date =
                    DateFormat.getDateTimeInstance(
                            DateFormat.SHORT, DateFormat.MEDIUM, Locale.ENGLISH);
            runPicker.setText(
                    activity.getString(
                            R.string.intruder_run_name,
                            runs.size() - index,
                            date.format(new Date(selected.created()))),
                    false);
        }
        if (changed) {
            limit = 100;
            adapter.submitList(List.of());
            results.scrollToPosition(0);
        }
        controls();
        query();
    }

    private void resetResultSearch() {
        limit = 100;
        results.scrollToPosition(0);
        ui.removeCallbacks(queryTask);
        ui.postDelayed(queryTask, 120);
    }

    private void query() {
        ui.removeCallbacks(queryTask);
        if (disposed || owner.isEmpty() || run.isEmpty()) return;
        if (cancellation != null) cancellation.cancel();
        cancellation = new CancellationSignal();
        long ticket = ++queryGeneration;
        String project = owner, runId = run;
        querying = true;
        manager.page(
                        project,
                        runId,
                        sort,
                        ascending,
                        search.getText().toString(),
                        limit,
                        cancellation)
                .whenComplete(
                        (page, error) ->
                                ui.post(
                                        () -> {
                                            if (disposed
                                                    || ticket != queryGeneration
                                                    || !owner.equals(project)
                                                    || !run.equals(runId)) return;
                                            querying = false;
                                            if (error != null) {
                                                if (!(error
                                                        instanceof
                                                        android.os.OperationCanceledException))
                                                    actions.error(IntruderRun.message(error));
                                                return;
                                            }
                                            currentRun = page.run();
                                            more = page.more();
                                            adapter.submitList(page.rows());
                                            resultsEmpty.setVisibility(
                                                    page.rows().isEmpty() ? VISIBLE : GONE);
                                            resultsEmpty.setText(
                                                    search.length() > 0
                                                            ? "No matching results"
                                                            : "Run this session to compare responses.");
                                            if (currentRun != null)
                                                progress.setText(
                                                        activity.getString(
                                                                R.string.intruder_run_status,
                                                                currentRun.state(),
                                                                currentRun.completed(),
                                                                currentRun.total(),
                                                                getResources()
                                                                        .getQuantityString(
                                                                                R.plurals
                                                                                        .intruder_errors,
                                                                                (int)
                                                                                        Math.min(
                                                                                                currentRun
                                                                                                        .errors(),
                                                                                                Integer
                                                                                                        .MAX_VALUE),
                                                                                currentRun
                                                                                        .errors())));
                                            controls();
                                        }));
    }

    private void resultMenu() {
        MaterialButton anchor = resultOptions;
        androidx.appcompat.widget.PopupMenu menu =
                new androidx.appcompat.widget.PopupMenu(activity, anchor);
        android.view.SubMenu sorting =
                menu.getMenu().addSubMenu("Sort by: " + IntruderDialogs.name(sort));
        for (var key : IntruderStore.Sort.values())
            sorting.add(IntruderDialogs.name(key))
                    .setCheckable(true)
                    .setChecked(key == sort)
                    .setOnMenuItemClickListener(
                            item -> {
                                sort = key;
                                limit = 100;
                                results.scrollToPosition(0);
                                query();
                                return true;
                            });
        menu.getMenu()
                .add("Order: " + (ascending ? "Ascending" : "Descending"))
                .setOnMenuItemClickListener(
                        item -> {
                            ascending = !ascending;
                            limit = 100;
                            results.scrollToPosition(0);
                            query();
                            return true;
                        });
        if (!run.isEmpty())
            menu.getMenu()
                    .add("Use this run configuration")
                    .setOnMenuItemClickListener(
                            item -> {
                                String id = tab;
                                result(
                                        manager.spec(owner, run),
                                        next -> {
                                            if (id.equals(tab)) {
                                                setSpec(next);
                                                steps.getTabAt(1).select();
                                            }
                                        });
                                return true;
                            });
        menu.show();
    }

    void scrollToTop() {
        switch (steps.getSelectedTabPosition()) {
            case 0 -> raw.scrollTo(0, 0);
            case 1 -> ((ScrollView) pages.findViewWithTag("configuration")).smoothScrollTo(0, 0);
            case 2 -> {
                results.stopScroll();
                results.scrollToPosition(0);
            }
        }
    }

    void saveUi(Bundle state) {
        state.putString("intruder_owner", owner);
        state.putString("intruder_tab", tab);
        state.putString("intruder_selected_run", run);
        state.putInt("intruder_step", steps.getSelectedTabPosition());
        state.putString("intruder_import_owner", importOwner);
        state.putString("intruder_import_tab", importTab);
        state.putInt("intruder_import_position", importPosition);
    }

    void restoreUi(Bundle state) {
        if (state == null) return;
        restoredOwner = state.getString("intruder_owner", "");
        restoredTab = state.getString("intruder_tab", "");
        restoredRun = state.getString("intruder_selected_run", "");
        restoredStep = Math.max(0, Math.min(2, state.getInt("intruder_step", 0)));
        importOwner = state.getString("intruder_import_owner", "");
        importTab = state.getString("intruder_import_tab", "");
        importPosition = state.getInt("intruder_import_position", -1);
    }

    void dispose() {
        closeSessions();
        requestFind.dispose();
        persist();
        disposed = true;
        generation++;
        queryGeneration++;
        if (cancellation != null) cancellation.cancel();
        ui.removeCallbacks(saveTask);
        ui.removeCallbacks(queryTask);
        dialogs.dismiss();
    }

    private final class Adapter
            extends androidx.recyclerview.widget.ListAdapter<IntruderStore.Result, Holder> {
        Adapter() {
            super(
                    new DiffUtil.ItemCallback<>() {
                        public boolean areItemsTheSame(
                                @NonNull IntruderStore.Result a, @NonNull IntruderStore.Result b) {
                            return a.exchange().id().equals(b.exchange().id());
                        }

                        public boolean areContentsTheSame(
                                @NonNull IntruderStore.Result a, @NonNull IntruderStore.Result b) {
                            return a.equals(b);
                        }
                    });
        }

        @NonNull
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            MaterialCardView card = card();
            LinearLayout body = column(12);
            card.addView(body);
            RecyclerView.LayoutParams params = new RecyclerView.LayoutParams(-1, -2);
            params.topMargin = dp(8);
            card.setLayoutParams(params);
            return new Holder(card, body);
        }

        public void onBindViewHolder(@NonNull Holder holder, int position) {
            var row = getItem(position);
            holder.body.removeAllViews();
            var exchange = row.exchange();
            String status =
                    exchange.response() == null
                            ? "Error"
                            : Integer.toString(exchange.response().status());
            MaterialTextView stats =
                    text(
                            "#"
                                    + row.ordinal()
                                    + "   "
                                    + status
                                    + "   ·   "
                                    + (exchange.responseBytes() < 0
                                            ? "—"
                                            : exchange.responseBytes() + " B")
                                    + "   ·   "
                                    + exchange.durationMs()
                                    + " ms",
                            14);
            if (exchange.response() == null
                    || exchange.state().equals("Error")
                    || exchange.response().status() >= 400)
                stats.setTextColor(color(androidx.appcompat.R.attr.colorError));
            holder.body.addView(stats);
            MaterialTextView payload =
                    text(
                            row.payloads().isEmpty()
                                    ? "Original request"
                                    : String.join(" · ", row.payloads()),
                            15);
            payload.setMaxLines(2);
            payload.setEllipsize(android.text.TextUtils.TruncateAt.END);
            holder.body.addView(payload);
            List<String> columns = currentRun == null ? List.of() : currentRun.columns();
            for (int i = 0; i < row.extracts().size(); i++) {
                String title = i < columns.size() ? columns.get(i) : "Extractor " + (i + 1);
                MaterialTextView extract = text(title + ": " + row.extracts().get(i), 13);
                extract.setMaxLines(2);
                extract.setEllipsize(android.text.TextUtils.TruncateAt.END);
                holder.body.addView(extract);
            }
            if (!exchange.error().isEmpty()) {
                MaterialTextView error = text(exchange.error(), 12);
                error.setTextColor(color(androidx.appcompat.R.attr.colorError));
                error.setMaxLines(2);
                holder.body.addView(error);
            }
            String project = owner, runId = run;
            holder.itemView.setOnClickListener(
                    v ->
                            result(
                                    manager.exchange(project, runId, row.ordinal()),
                                    actions::exchange));
        }
    }

    private static final class Holder extends RecyclerView.ViewHolder {
        final LinearLayout body;

        Holder(View view, LinearLayout body) {
            super(view);
            this.body = body;
        }
    }
}

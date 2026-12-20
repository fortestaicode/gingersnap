package io.frankheat.gingersnap;

import android.content.*;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.*;
import androidx.recyclerview.widget.ListAdapter;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textview.MaterialTextView;
import java.text.SimpleDateFormat;
import java.util.*;
import static io.frankheat.gingersnap.BrowserConsoleStore.Level;

/** A native console for one browser tab. Its message list and completion popup are both virtualized. */
@android.annotation.SuppressLint("ViewConstructor")
final class BrowserConsoleView extends LinearLayout {
    private final BrowserConsolePage page;
    private final BrowserConsoleStore store;
    private final BrowserConsoleStore.Key key;
    private final BrowserPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable observer =
            () -> {
                if (Looper.myLooper() == Looper.getMainLooper()) scheduleRender();
                else main.post(this::scheduleRender);
            };
    private final BrowserFrameSelector contextPicker;
    private final RecyclerView list, suggestions;
    private final MaterialCardView suggestionBox;
    private final MaterialTextView status, empty;
    private final MaterialButton run;
    private final TextInputEditText search;
    private final ConsoleInput input;
    private final MessageAdapter adapter = new MessageAdapter();
    private final SuggestionAdapter suggestionAdapter = new SuggestionAdapter();
    private androidx.appcompat.app.AlertDialog auxiliary;
    private androidx.appcompat.widget.PopupMenu popup;
    private final Set<Level> levels = EnumSet.of(Level.ERROR, Level.WARNING, Level.LOG);
    private boolean disposed, ready, renderQueued, forceBottom;
    private long completionTicket;
    private int chosen = -1;

    BrowserConsoleView(Context context, BrowserConsolePage page) {
        super(context);
        this.page = page;
        store = page == null ? new BrowserConsoleStore() : page.store;
        key = page == null ? new BrowserConsoleStore.Key("", "") : page.key;
        prefs = new BrowserPreferences(context);
        setOrientation(VERTICAL);
        setId(R.id.console_screen);
        LinearLayout searchRow = new LinearLayout(context);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        searchRow.setPadding(dp(12), dp(4), dp(12), dp(4));
        MaterialCardView searchBox = card();
        searchBox.setRadius(dp(28));
        searchBox.setCardBackgroundColor(
                color(com.google.android.material.R.attr.colorSurfaceContainerHigh));
        search = new TextInputEditText(context);
        search.setId(R.id.console_search);
        search.setHint(R.string.console_search);
        search.setSingleLine(true);
        search.setTextSize(16);
        search.setBackground(null);
        search.setPadding(dp(16), 0, dp(16), 0);
        search.setFilters(new InputFilter[] {new InputFilter.LengthFilter(512)});
        searchBox.addView(search, new FrameLayout.LayoutParams(-1, -1));
        searchRow.addView(searchBox, new LayoutParams(0, dp(48), 1));
        MaterialButton filter = icon(R.drawable.ic_filter, R.string.console_filters, this::filters);
        filter.setId(R.id.console_filter);
        searchRow.addView(filter, new LayoutParams(dp(48), dp(48)));
        MaterialButton menu = icon(R.drawable.ic_more, R.string.console_options, () -> {});
        menu.setId(R.id.console_options);
        menu.setOnClickListener(v -> options(menu));
        searchRow.addView(menu, new LayoutParams(dp(48), dp(48)));
        addView(searchRow);
        contextPicker =
                new BrowserFrameSelector(
                        context,
                        page == null ? null : page.frames,
                        () -> page == null ? null : page.selectedFrame(),
                        () -> page == null ? "" : page.frames.mainUrl(),
                        frame -> {
                            hideSuggestions();
                            page.selectFrame(frame);
                            render();
                            scheduleCompletion();
                        });
        addView(contextPicker, new LayoutParams(-1, -2));
        status = text(12, false);
        status.setId(R.id.console_status);
        status.setSingleLine(true);
        status.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        status.setPadding(dp(16), dp(4), dp(16), dp(8));
        addView(status, new LayoutParams(-1, -2));
        FrameLayout body = new FrameLayout(context);
        addView(body, new LayoutParams(-1, 0, 1));
        list = new RecyclerView(context);
        list.setId(R.id.console_messages);
        LinearLayoutManager layout = new LinearLayoutManager(context);
        layout.setStackFromEnd(true);
        list.setLayoutManager(layout);
        list.setAdapter(adapter);
        list.setPadding(dp(12), 0, dp(12), dp(8));
        list.setClipToPadding(false);
        if (list.getItemAnimator() instanceof SimpleItemAnimator animator)
            animator.setSupportsChangeAnimations(false);
        body.addView(list, new FrameLayout.LayoutParams(-1, -1));
        empty = text(15, false);
        empty.setText(R.string.console_empty);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(24), dp(20), dp(24), dp(20));
        body.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        suggestionBox = card();
        suggestionBox.setId(R.id.console_suggestions);
        suggestionBox.setVisibility(GONE);
        suggestionBox.setCardBackgroundColor(
                color(com.google.android.material.R.attr.colorSurfaceContainerHigh));
        suggestions = new RecyclerView(context);
        suggestions.setLayoutManager(new LinearLayoutManager(context));
        suggestions.setAdapter(suggestionAdapter);
        suggestions.setItemAnimator(null);
        suggestionBox.addView(suggestions, new FrameLayout.LayoutParams(-1, -1));
        LayoutParams suggestionsParams = new LayoutParams(-1, dp(192));
        suggestionsParams.setMargins(dp(12), 0, dp(12), dp(4));
        addView(suggestionBox, suggestionsParams);
        LinearLayout entry = new LinearLayout(context);
        entry.setGravity(Gravity.BOTTOM);
        entry.setPadding(dp(12), dp(8), dp(12), dp(12));
        MaterialCardView editor = card();
        editor.setRadius(dp(16));
        input = new ConsoleInput(context);
        input.setId(R.id.console_input);
        input.setSaveEnabled(false);
        input.setHint(R.string.console_input);
        input.setBackground(null);
        input.setPadding(dp(14), dp(12), dp(14), dp(12));
        input.setMinLines(1);
        input.setMaxLines(4);
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setInputType(
                android.text.InputType.TYPE_CLASS_TEXT
                        | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                        | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(
                android.view.inputmethod.EditorInfo.IME_ACTION_SEND
                        | android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setFilters(
                new InputFilter[] {new InputFilter.LengthFilter(BrowserConsoleStore.MAX_COMMAND)});
        FontSizing.applyEditor(input);
        input.setText(store.draft(key));
        input.setSelection(input.length());
        editor.addView(input, new FrameLayout.LayoutParams(-1, -2));
        entry.addView(editor, new LayoutParams(0, -2, 1));
        run = icon(R.drawable.ic_play, R.string.console_run, this::execute);
        run.setId(R.id.console_run);
        entry.addView(run, new LayoutParams(dp(48), dp(48)));
        addView(entry);
        search.addTextChangedListener(
                watch(
                        () -> {
                            main.removeCallbacks(searchTask);
                            main.postDelayed(searchTask, 100);
                        }));
        input.addTextChangedListener(
                watch(
                        () -> {
                            store.draft(key, input.getText().toString());
                            run.setEnabled(canRun());
                            scheduleCompletion();
                        }));
        input.setOnFocusChangeListener(
                (v, focused) -> {
                    if (focused) scheduleCompletion();
                    else hideSuggestions();
                });
        input.setOnEditorActionListener(
                (v, action, event) -> {
                    if (action == android.view.inputmethod.EditorInfo.IME_ACTION_SEND
                            || action == android.view.inputmethod.EditorInfo.IME_ACTION_GO) {
                        execute();
                        return true;
                    }
                    return false;
                });
        input.setOnKeyListener(
                (v, code, event) -> {
                    if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                    boolean visible =
                            suggestionBox.getVisibility() == VISIBLE
                                    && suggestionAdapter.getItemCount() > 0;
                    if (visible
                            && (code == KeyEvent.KEYCODE_TAB
                                    || code == KeyEvent.KEYCODE_DPAD_RIGHT && chosen >= 0)) {
                        accept(Math.max(0, chosen));
                        return true;
                    }
                    if (visible
                            && (code == KeyEvent.KEYCODE_DPAD_DOWN
                                    || code == KeyEvent.KEYCODE_DPAD_UP)) {
                        chosen =
                                Math.max(
                                        0,
                                        Math.min(
                                                suggestionAdapter.getItemCount() - 1,
                                                chosen
                                                        + (code == KeyEvent.KEYCODE_DPAD_DOWN
                                                                ? 1
                                                                : -1)));
                        suggestionAdapter.notifyItemRangeChanged(
                                0, suggestionAdapter.getItemCount());
                        suggestions.scrollToPosition(chosen);
                        return true;
                    }
                    if (code == KeyEvent.KEYCODE_ENTER && !event.isShiftPressed()) {
                        if (visible && chosen >= 0) accept(chosen);
                        else execute();
                        return true;
                    }
                    return false;
                });
        ready = true;
        store.observe(observer);
        render();
    }

    private final Runnable searchTask = this::render,
            renderTask =
                    () -> {
                        renderQueued = false;
                        render();
                    },
            completionTask = this::complete;

    private void scheduleRender() {
        if (disposed || renderQueued) return;
        renderQueued = true;
        main.postDelayed(renderTask, 60);
    }

    void pageChanged() {
        if (!disposed) scheduleRender();
    }

    private void render() {
        if (disposed) return;
        String term = search.getText().toString();
        List<BrowserConsoleStore.Entry> rows =
                store.entries(key).stream()
                        .filter(e -> BrowserConsoleStore.matches(e, term, levels))
                        .toList();
        boolean follow = forceBottom || !list.canScrollVertically(1);
        forceBottom = false;
        adapter.submitList(
                rows,
                () -> {
                    if (!disposed && follow && !rows.isEmpty())
                        list.scrollToPosition(rows.size() - 1);
                });
        empty.setVisibility(rows.isEmpty() ? VISIBLE : GONE);
        empty.setText(term.isEmpty() ? R.string.console_empty : R.string.console_no_matches);
        boolean available = page != null && page.available();
        if (!available) hideSuggestions();
        status.setText(
                page == null
                        ? getContext().getString(R.string.console_unavailable)
                        : !available
                                ? getContext().getString(R.string.console_page_changed)
                                : page.busy()
                                        ? getContext().getString(R.string.console_running)
                                        : page.url());
        status.setVisibility(page != null && available && !page.busy() ? GONE : VISIBLE);
        run.setEnabled(canRun());
    }

    private boolean canRun() {
        return page != null
                && page.available()
                && !page.busy()
                && !input.getText().toString().isBlank();
    }

    private void execute() {
        if (!canRun()) return;
        String command = input.getText().toString();
        forceBottom = true;
        if (page.execute(command)) {
            input.setText("");
            hideSuggestions();
        }
        render();
    }

    private void scheduleCompletion() {
        if (!ready || disposed) return;
        main.removeCallbacks(completionTask);
        completionTicket++;
        if (!prefs.consoleAutocomplete() || !input.hasFocus()) {
            hideSuggestions();
            return;
        }
        main.postDelayed(completionTask, 180);
    }

    private void complete() {
        if (disposed || page == null || !prefs.consoleAutocomplete()) return;
        String text = input.getText().toString();
        int cursor = input.getSelectionStart();
        ConsoleCompletion.Query query =
                input.getSelectionStart() == input.getSelectionEnd()
                        ? ConsoleCompletion.query(text, cursor)
                        : null;
        long ticket = ++completionTicket;
        if (query == null) {
            hideSuggestions();
            return;
        }
        page.complete(query)
                .thenAccept(
                        values ->
                                main.post(
                                        () -> {
                                            if (disposed
                                                    || ticket != completionTicket
                                                    || !input.hasFocus()
                                                    || cursor != input.getSelectionStart()
                                                    || !text.equals(input.getText().toString()))
                                                return;
                                            chosen = -1;
                                            suggestionAdapter.submitList(values);
                                            suggestionBox.setVisibility(
                                                    values.isEmpty() ? GONE : VISIBLE);
                                            sizeSuggestions(values.size());
                                        }));
    }

    private void hideSuggestions() {
        completionTicket++;
        main.removeCallbacks(completionTask);
        if (suggestionBox != null) suggestionBox.setVisibility(GONE);
        chosen = -1;
    }

    private void accept(int position) {
        if (position < 0 || position >= suggestionAdapter.getItemCount()) return;
        String text = input.getText().toString();
        ConsoleCompletion.Query query = ConsoleCompletion.query(text, input.getSelectionStart());
        if (query == null) return;
        String name = suggestionAdapter.getCurrentList().get(position).name();
        input.setText(query.replace(text, name));
        input.setSelection(query.start() + name.length());
        input.requestFocus();
        hideSuggestions();
    }

    private void sizeSuggestions(int count) {
        LayoutParams params = (LayoutParams) suggestionBox.getLayoutParams();
        int max = getHeight() > 0 ? Math.max(dp(48), Math.min(dp(192), getHeight() / 3)) : dp(192);
        int height = Math.min(max, dp(48) * Math.min(4, count));
        if (params.height != height) {
            params.height = height;
            suggestionBox.setLayoutParams(params);
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (ready && suggestionBox.getVisibility() == VISIBLE)
            post(() -> sizeSuggestions(suggestionAdapter.getItemCount()));
    }

    private void filters() {
        Level[] values = {Level.ERROR, Level.WARNING, Level.LOG};
        String[] labels = {
            getContext().getString(R.string.console_errors),
            getContext().getString(R.string.console_warnings),
            getContext().getString(R.string.console_logs)
        };
        boolean[] selected = new boolean[values.length];
        for (int i = 0; i < values.length; i++) selected[i] = levels.contains(values[i]);
        showAux(
                new MaterialAlertDialogBuilder(getContext())
                        .setTitle(R.string.console_filters)
                        .setMultiChoiceItems(labels, selected, (d, i, value) -> selected[i] = value)
                        .setNegativeButton(R.string.ui_cancel, null)
                        .setNeutralButton(
                                R.string.history_reset_preferences,
                                (d, w) -> {
                                    levels.clear();
                                    levels.addAll(List.of(values));
                                    render();
                                })
                        .setPositiveButton(
                                R.string.history_apply,
                                (d, w) -> {
                                    levels.clear();
                                    for (int i = 0; i < values.length; i++)
                                        if (selected[i]) levels.add(values[i]);
                                    render();
                                }));
    }

    private void options(View anchor) {
        var menu = new androidx.appcompat.widget.PopupMenu(getContext(), anchor);
        popup = menu;
        menu.setOnDismissListener(
                closed -> {
                    if (popup == menu) popup = null;
                });
        menu.getMenu().add(0, 1, 0, R.string.console_clear);
        menu.getMenu()
                .add(0, 2, 1, R.string.console_preserve)
                .setCheckable(true)
                .setChecked(prefs.consolePreserveLog());
        menu.getMenu()
                .add(0, 3, 2, R.string.console_autocomplete)
                .setCheckable(true)
                .setChecked(prefs.consoleAutocomplete());
        menu.getMenu().add(0, 4, 3, R.string.console_history);
        menu.getMenu().add(0, 5, 4, R.string.console_help);
        menu.setOnMenuItemClickListener(
                item -> {
                    switch (item.getItemId()) {
                        case 1 -> store.clear(key);
                        case 2 -> prefs.setConsolePreserveLog(!prefs.consolePreserveLog());
                        case 3 -> {
                            prefs.setConsoleAutocomplete(!prefs.consoleAutocomplete());
                            hideSuggestions();
                        }
                        case 4 -> history();
                        case 5 ->
                                showAux(
                                        new MaterialAlertDialogBuilder(getContext())
                                                .setTitle(R.string.browser_console)
                                                .setMessage(R.string.console_help_text)
                                                .setPositiveButton(R.string.ui_close, null));
                        default -> {
                            return false;
                        }
                    }
                    return true;
                });
        menu.show();
    }

    private void history() {
        List<String> commands = store.history(key);
        if (commands.isEmpty()) {
            showAux(
                    new MaterialAlertDialogBuilder(getContext())
                            .setMessage(R.string.console_history_empty)
                            .setPositiveButton(R.string.ui_close, null));
            return;
        }
        List<String> newest = new ArrayList<>(commands);
        Collections.reverse(newest);
        String[] labels =
                newest.stream()
                        .map(v -> BrowserConsoleStore.clip(v.replace('\n', ' '), 100))
                        .toArray(String[]::new);
        showAux(
                new MaterialAlertDialogBuilder(getContext())
                        .setTitle(R.string.console_history)
                        .setItems(
                                labels,
                                (d, i) -> {
                                    input.setText(newest.get(i));
                                    input.setSelection(input.length());
                                    input.requestFocus();
                                    getContext()
                                            .getSystemService(
                                                    android.view.inputmethod.InputMethodManager
                                                            .class)
                                            .showSoftInput(
                                                    input,
                                                    android.view.inputmethod.InputMethodManager
                                                            .SHOW_IMPLICIT);
                                })
                        .setNeutralButton(R.string.console_clear, (d, w) -> store.clearHistory(key))
                        .setNegativeButton(R.string.ui_close, null));
    }

    private void details(BrowserConsoleStore.Entry entry) {
        MaterialTextView text = text(14, true);
        FontSizing.applyEditor(text);
        text.setTextIsSelectable(true);
        text.setText(
                entry.text()
                        + (entry.source().isEmpty()
                                ? ""
                                : "\n\n"
                                        + entry.source()
                                        + (entry.line() > 0 ? ":" + entry.line() : "")));
        text.setPadding(dp(20), dp(12), dp(20), dp(12));
        ScrollView scroll = new ScrollView(getContext());
        scroll.addView(text);
        showAux(
                new MaterialAlertDialogBuilder(getContext())
                        .setTitle(label(entry.level()))
                        .setView(scroll)
                        .setPositiveButton(android.R.string.copy, (d, w) -> copy(entry.text()))
                        .setNegativeButton(R.string.ui_close, null));
    }

    private void copy(String text) {
        getContext()
                .getSystemService(android.content.ClipboardManager.class)
                .setPrimaryClip(ClipData.newPlainText("Console", text));
    }

    private void showAux(MaterialAlertDialogBuilder builder) {
        if (auxiliary != null) auxiliary.dismiss();
        var dialog = builder.create();
        auxiliary = dialog;
        dialog.setOnDismissListener(
                closed -> {
                    if (auxiliary == dialog) auxiliary = null;
                });
        dialog.show();
    }

    String tab() {
        return key.tab();
    }

    void dispose() {
        disposed = true;
        contextPicker.dispose();
        if (auxiliary != null) auxiliary.dismiss();
        if (popup != null) popup.dismiss();
        store.remove(observer);
        main.removeCallbacksAndMessages(null);
        completionTicket++;
    }

    private class ConsoleInput extends TextInputEditText {
        ConsoleInput(Context context) {
            super(context);
        }

        @Override
        public android.view.inputmethod.InputConnection onCreateInputConnection(
                android.view.inputmethod.EditorInfo info) {
            var connection = super.onCreateInputConnection(info);
            info.imeOptions =
                    (info.imeOptions
                                    & ~android.view.inputmethod.EditorInfo.IME_MASK_ACTION
                                    & ~android.view.inputmethod.EditorInfo.IME_FLAG_NO_ENTER_ACTION)
                            | android.view.inputmethod.EditorInfo.IME_ACTION_SEND
                            | android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI;
            return connection;
        }

        @Override
        protected void onSelectionChanged(int start, int end) {
            super.onSelectionChanged(start, end);
            if (ready) scheduleCompletion();
        }
    }

    private TextWatcher watch(Runnable changed) {
        return new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            public void onTextChanged(CharSequence s, int start, int before, int count) {
                changed.run();
            }

            public void afterTextChanged(Editable e) {}
        };
    }

    private MaterialCardView card() {
        MaterialCardView card = new MaterialCardView(getContext());
        card.setRadius(dp(12));
        card.setCardElevation(0);
        card.setStrokeWidth(0);
        card.setCardBackgroundColor(
                color(com.google.android.material.R.attr.colorSurfaceContainerLow));
        return card;
    }

    private MaterialTextView text(int size, boolean strong) {
        MaterialTextView text = new MaterialTextView(getContext());
        text.setTextSize(size);
        text.setTextColor(
                color(
                        strong
                                ? com.google.android.material.R.attr.colorOnSurface
                                : com.google.android.material.R.attr.colorOnSurfaceVariant));
        return text;
    }

    private MaterialButton icon(int drawable, int label, Runnable action) {
        MaterialButton button =
                new MaterialButton(
                        new androidx.appcompat.view.ContextThemeWrapper(
                                getContext(), R.style.ThemeOverlay_Gingersnap_TextButton));
        button.setText("");
        button.setIconResource(drawable);
        button.setIconSize(dp(24));
        button.setIconPadding(0);
        button.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(dp(12), 0, dp(12), 0);
        button.setContentDescription(getContext().getString(label));
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private String label(Level level) {
        return getContext()
                .getString(
                        switch (level) {
                            case ERROR -> R.string.console_error;
                            case WARNING -> R.string.console_warning;
                            case DEBUG -> R.string.console_debug;
                            case INPUT -> R.string.console_command;
                            case RESULT -> R.string.console_result;
                            case NOTICE -> R.string.console_notice;
                            default -> R.string.console_log;
                        });
    }

    private final class MessageAdapter
            extends ListAdapter<BrowserConsoleStore.Entry, MessageHolder> {
        private final SimpleDateFormat time = new SimpleDateFormat("HH:mm:ss", Locale.ENGLISH);

        MessageAdapter() {
            super(
                    new DiffUtil.ItemCallback<>() {
                        public boolean areItemsTheSame(
                                @NonNull BrowserConsoleStore.Entry a,
                                @NonNull BrowserConsoleStore.Entry b) {
                            return a.id() == b.id();
                        }

                        public boolean areContentsTheSame(
                                @NonNull BrowserConsoleStore.Entry a,
                                @NonNull BrowserConsoleStore.Entry b) {
                            return a.equals(b);
                        }
                    });
        }

        @NonNull
        public MessageHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            LinearLayout row = new LinearLayout(getContext());
            row.setOrientation(VERTICAL);
            row.setPadding(dp(12), dp(10), dp(12), dp(10));
            MaterialTextView heading = text(12, false),
                    message = text(13, true),
                    source = text(11, false);
            FontSizing.applyEditor(message);
            message.setMaxLines(16);
            message.setEllipsize(TextUtils.TruncateAt.END);
            source.setSingleLine(true);
            source.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            row.addView(heading);
            LayoutParams body = new LayoutParams(-1, -2);
            body.topMargin = dp(4);
            row.addView(message, body);
            row.addView(source);
            row.setLayoutParams(new RecyclerView.LayoutParams(-1, -2));
            return new MessageHolder(row, heading, message, source);
        }

        public void onBindViewHolder(@NonNull MessageHolder holder, int position) {
            var entry = getItem(position);
            holder.itemView.setTag("console-entry:" + entry.id());
            holder.heading.setText(
                    getContext()
                            .getString(
                                    R.string.status_with_detail,
                                    label(entry.level()),
                                    time.format(new Date(entry.time()))));
            holder.heading.setTextColor(
                    color(
                            entry.level() == Level.ERROR
                                    ? androidx.appcompat.R.attr.colorError
                                    : entry.level() == Level.WARNING
                                            ? com.google.android.material.R.attr.colorTertiary
                                            : com.google.android.material.R.attr
                                                    .colorOnSurfaceVariant));
            holder.message.setText(
                    (entry.level() == Level.INPUT
                                    ? "> "
                                    : entry.level() == Level.RESULT ? "← " : "")
                            + entry.text());
            holder.source.setText(entry.source() + (entry.line() > 0 ? ":" + entry.line() : ""));
            holder.source.setVisibility(entry.source().isEmpty() ? GONE : VISIBLE);
            holder.itemView.setOnClickListener(v -> details(entry));
            holder.itemView.setOnLongClickListener(
                    v -> {
                        copy(entry.text());
                        return true;
                    });
        }
    }

    private static final class MessageHolder extends RecyclerView.ViewHolder {
        final MaterialTextView heading, message, source;

        MessageHolder(
                View view,
                MaterialTextView heading,
                MaterialTextView message,
                MaterialTextView source) {
            super(view);
            this.heading = heading;
            this.message = message;
            this.source = source;
        }
    }

    private final class SuggestionAdapter
            extends ListAdapter<ConsoleCompletion.Candidate, SuggestionHolder> {
        SuggestionAdapter() {
            super(
                    new DiffUtil.ItemCallback<>() {
                        public boolean areItemsTheSame(
                                @NonNull ConsoleCompletion.Candidate a,
                                @NonNull ConsoleCompletion.Candidate b) {
                            return a.name().equals(b.name());
                        }

                        public boolean areContentsTheSame(
                                @NonNull ConsoleCompletion.Candidate a,
                                @NonNull ConsoleCompletion.Candidate b) {
                            return a.equals(b);
                        }
                    });
        }

        @NonNull
        public SuggestionHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            MaterialTextView text = text(14, true);
            FontSizing.applyEditor(text);
            text.setSingleLine(true);
            text.setEllipsize(TextUtils.TruncateAt.END);
            text.setPadding(dp(16), 0, dp(16), 0);
            text.setGravity(Gravity.CENTER_VERTICAL);
            text.setLayoutParams(new RecyclerView.LayoutParams(-1, dp(48)));
            return new SuggestionHolder(text);
        }

        public void onBindViewHolder(@NonNull SuggestionHolder holder, int position) {
            var candidate = getItem(position);
            holder.text.setText(candidate.name() + (candidate.method() ? "(…)" : ""));
            holder.text.setBackground(
                    ExpressiveUi.rowRipple(
                            holder.text,
                            position == chosen
                                    ? color(
                                            com.google.android.material.R.attr
                                                    .colorSecondaryContainer)
                                    : android.graphics.Color.TRANSPARENT));
            holder.text.setContentDescription(
                    candidate.name()
                            + " · "
                            + getContext()
                                    .getString(
                                            candidate.method()
                                                    ? R.string.console_method
                                                    : R.string.console_property));
            holder.text.setTag("console-suggestion:" + candidate.name());
            holder.text.setOnClickListener(
                    v -> {
                        int index = holder.getBindingAdapterPosition();
                        if (index != RecyclerView.NO_POSITION) accept(index);
                    });
        }
    }

    private static final class SuggestionHolder extends RecyclerView.ViewHolder {
        final MaterialTextView text;

        SuggestionHolder(MaterialTextView text) {
            super(text);
            this.text = text;
        }
    }

    private int color(int attr) {
        return MaterialColors.getColor(this, attr);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}

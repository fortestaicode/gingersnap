package io.frankheat.gingersnap;

import android.content.Context;
import android.text.*;
import android.view.*;
import android.widget.*;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.PopupMenu;
import androidx.recyclerview.widget.*;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.tabs.TabLayout;
import com.google.android.material.textfield.*;
import com.google.android.material.textview.MaterialTextView;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/** Native, searchable storage inspector for the document that opened it. */
final class BrowserStorageView extends LinearLayout {
    private BrowserPageStorage storage;
    private final BrowserPageStorage rootStorage;
    private final BrowserFrameSelector contextPicker;
    private final Runnable frameObserver = this::frameChanged;
    private BrowserPageStorage.Kind kind = BrowserPageStorage.Kind.LOCAL;
    private final TabLayout tabs;
    private final TextInputEditText search;
    private final TextInputLayout searchBox;
    private final MaterialTextView state;
    private final MaterialButton add, options;
    private final RecyclerView list;
    private final Entries adapter = new Entries();
    private List<BrowserPageStorage.Entry> entries = List.of();
    private AlertDialog editor, confirmation;
    private boolean disposed, busy;
    private String loadError, contextState = "";
    private long generation;

    BrowserStorageView(Context context, BrowserPageStorage storage) {
        super(context);
        this.storage = storage;
        rootStorage = storage;
        setOrientation(VERTICAL);
        setId(R.id.browser_storage);
        LinearLayout body = column(16);
        addView(body, new LayoutParams(-1, -1));
        AdaptiveLayout.readable(this, body);
        contextPicker =
                new BrowserFrameSelector(
                        context,
                        storage == null ? null : storage.frames,
                        () -> this.storage == null ? null : this.storage.frame,
                        () -> rootStorage == null ? "" : rootStorage.url,
                        this::selectFrame);
        contextPicker.setId(R.id.browser_storage_origin);
        body.addView(contextPicker, new LayoutParams(-1, -2));
        gap(body, 4);
        tabs =
                new TabLayout(
                        new androidx.appcompat.view.ContextThemeWrapper(
                                context, R.style.ThemeOverlay_Gingersnap_StorageSelector));
        tabs.setId(R.id.browser_storage_tabs);
        tabs.setTabMode(TabLayout.MODE_FIXED);
        tabs.setTabGravity(TabLayout.GRAVITY_FILL);
        ExpressiveUi.selector(tabs, false, 8);
        for (int label :
                new int[] {
                    R.string.storage_local, R.string.storage_session, R.string.storage_cookies
                }) {
            var tab = tabs.newTab().setText(label);
            ExpressiveUi.selectorLabel(tabs, tab);
            tabs.addTab(tab);
        }
        body.addView(tabs, new LayoutParams(-1, dp(52)));
        gap(body, 12);
        LinearLayout controls = new LinearLayout(context);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        body.addView(controls, new LayoutParams(-1, -2));
        TextInputLayout box =
                new TextInputLayout(
                        context, null, com.google.android.material.R.attr.textInputOutlinedStyle);
        searchBox = box;
        box.setHint(R.string.storage_search);
        box.setBoxCornerRadii(dp(28), dp(28), dp(28), dp(28));
        search = new TextInputEditText(box.getContext());
        search.setId(R.id.browser_storage_search);
        search.setSingleLine(true);
        search.setTextSize(16);
        box.addView(search);
        controls.addView(box, new LayoutParams(0, -2, 1));
        add = icon(R.drawable.ic_add, R.string.storage_add, () -> edit(null));
        add.setId(R.id.browser_storage_add);
        controls.addView(add, new LayoutParams(dp(48), dp(48)));
        options = icon(R.drawable.ic_more, R.string.storage_options, this::options);
        options.setId(R.id.browser_storage_options);
        controls.addView(options, new LayoutParams(dp(48), dp(48)));
        gap(body, 8);
        state = text("", 14);
        state.setId(R.id.browser_storage_state);
        state.setPadding(0, dp(12), 0, dp(12));
        body.addView(state, new LayoutParams(-1, -2));
        list = new RecyclerView(context);
        list.setId(R.id.browser_storage_list);
        list.setLayoutManager(new LinearLayoutManager(context));
        list.setItemAnimator(null);
        list.setAdapter(adapter);
        body.addView(list, new LayoutParams(-1, 0, 1));
        search.addTextChangedListener(
                new TextWatcher() {
                    public void beforeTextChanged(CharSequence s, int a, int c, int f) {}

                    public void onTextChanged(CharSequence s, int a, int b, int c) {
                        if (!busy) filter();
                    }

                    public void afterTextChanged(Editable e) {}
                });
        tabs.addOnTabSelectedListener(
                new TabLayout.OnTabSelectedListener() {
                    public void onTabSelected(TabLayout.Tab tab) {
                        kind = BrowserPageStorage.Kind.values()[tab.getPosition()];
                        searchBox.setHint(
                                kind == BrowserPageStorage.Kind.COOKIES
                                        ? R.string.storage_search_cookies
                                        : R.string.storage_search);
                        load(true);
                    }

                    public void onTabUnselected(TabLayout.Tab t) {}

                    public void onTabReselected(TabLayout.Tab t) {
                        list.scrollToPosition(0);
                    }
                });
        if (storage != null && storage.frames != null) storage.frames.observe(frameObserver);
        contextState = contextState();
        load();
    }

    private void selectFrame(BrowserFrames.Frame frame) {
        if (editor != null) editor.dismiss();
        if (confirmation != null) confirmation.dismiss();
        storage = rootStorage.forFrame(frame);
        contextState = contextState();
        load(true);
    }

    private String contextState() {
        return storage == null
                ? ""
                : storage.available()
                        + ":"
                        + (storage.frame == null ? storage.url : storage.frame.url);
    }

    private void frameChanged() {
        if (disposed || storage == null || contextState.equals(contextState())) return;
        contextState = contextState();
        if (editor != null) editor.dismiss();
        if (confirmation != null) confirmation.dismiss();
        if (storage.frame != null && storage.frame.alive && !storage.url.equals(storage.frame.url))
            storage = rootStorage.forFrame(storage.frame);
        load();
    }

    private boolean writable() {
        return storage != null
                && storage.available()
                && (kind != BrowserPageStorage.Kind.COOKIES || storage.cookieDetails());
    }

    private void busy(boolean value) {
        busy = value;
        add.setEnabled(!value && writable());
        options.setEnabled(!value && storage != null);
        for (int i = 0; i < tabs.getTabCount(); i++) tabs.getTabAt(i).view.setEnabled(!value);
    }

    private void load() {
        load(false);
    }

    private void load(boolean clearSearch) {
        busy(true);
        if (clearSearch && search.length() != 0) search.setText("");
        long request = ++generation;
        loadError = null;
        entries = List.of();
        adapter.submit(entries);
        if (storage == null) {
            state.setText(R.string.storage_no_page);
            busy(false);
            return;
        }
        state.setText(R.string.storage_loading);
        state.setVisibility(VISIBLE);
        storage.read(kind)
                .whenComplete(
                        (result, error) ->
                                post(
                                        () -> {
                                            if (disposed || request != generation) return;
                                            busy(false);
                                            if (error != null) {
                                                loadError = errorMessage(error);
                                                state.setText(loadError);
                                                state.setVisibility(VISIBLE);
                                            } else {
                                                entries = result;
                                                filter();
                                            }
                                        }));
    }

    private void filter() {
        String query = search.getText().toString().toLowerCase(Locale.ROOT);
        List<BrowserPageStorage.Entry> found = entries;
        if (!query.isEmpty()) {
            found = new ArrayList<>();
            for (var entry : entries)
                if (entry.name().toLowerCase(Locale.ROOT).contains(query)
                        || entry.value().toLowerCase(Locale.ROOT).contains(query)
                        || entry.attributes().toLowerCase(Locale.ROOT).contains(query))
                    found.add(entry);
        }
        adapter.submit(found);
        if (storage == null) {
            state.setText(R.string.storage_no_page);
            state.setVisibility(VISIBLE);
            return;
        }
        if (loadError != null) {
            state.setText(loadError);
            state.setVisibility(VISIBLE);
            return;
        }
        if (kind == BrowserPageStorage.Kind.COOKIES && !storage.cookieDetails()) {
            state.setText(R.string.storage_cookie_read_only);
            state.setVisibility(VISIBLE);
        } else if (kind == BrowserPageStorage.Kind.COOKIES && storage.frame != null) {
            state.setText(R.string.storage_frame_cookies);
            state.setVisibility(VISIBLE);
        } else {
            state.setText(entries.isEmpty() ? R.string.storage_empty : R.string.browser_no_matches);
            state.setVisibility(found.isEmpty() ? VISIBLE : GONE);
        }
    }

    private void options() {
        PopupMenu menu = new PopupMenu(getContext(), options);
        menu.getMenu()
                .add(R.string.storage_refresh)
                .setOnMenuItemClickListener(
                        v -> {
                            load();
                            return true;
                        });
        menu.getMenu()
                .add(R.string.storage_clear)
                .setEnabled(writable() && !entries.isEmpty())
                .setOnMenuItemClickListener(
                        v -> {
                            confirm(null);
                            return true;
                        });
        menu.show();
    }

    private void confirm(BrowserPageStorage.Entry entry) {
        if (!writable() || busy || disposed) return;
        confirmation =
                new MaterialAlertDialogBuilder(getContext())
                        .setTitle(entry == null ? R.string.storage_clear : R.string.storage_delete)
                        .setMessage(
                                entry == null
                                        ? getContext()
                                                .getString(
                                                        R.string.storage_clear_message,
                                                        tabs.getTabAt(kind.ordinal()).getText(),
                                                        storage.origin)
                                        : getContext()
                                                .getString(
                                                        R.string.storage_delete_message,
                                                        entry.name()))
                        .setNegativeButton(R.string.ui_cancel, null)
                        .setPositiveButton(
                                entry == null ? R.string.ui_clear : R.string.storage_delete,
                                (d, w) ->
                                        change(
                                                entry == null
                                                        ? storage.clear(kind)
                                                        : storage.delete(kind, entry)))
                        .create();
        confirmation.setOnDismissListener(d -> confirmation = null);
        confirmation.show();
    }

    private void change(CompletableFuture<Void> future) {
        long request = generation;
        busy(true);
        future.whenComplete(
                (v, error) ->
                        post(
                                () -> {
                                    if (disposed || request != generation) return;
                                    busy(false);
                                    if (error != null) {
                                        loadError = errorMessage(error);
                                        filter();
                                    } else load();
                                }));
    }

    private void edit(BrowserPageStorage.Entry entry) {
        if (disposed || busy || editor != null) return;
        if (!writable()) {
            if (entry != null
                    && storage != null
                    && storage.available()
                    && kind == BrowserPageStorage.Kind.COOKIES) {
                LinearLayout detail = column(20);
                MaterialTextView name = text(entry.name(), 16), value = text(entry.value(), 14);
                name.setTextIsSelectable(true);
                value.setTextIsSelectable(true);
                value.setTypeface(AppFonts.editor(getContext()));
                detail.addView(name);
                gap(detail, 12);
                detail.addView(value);
                ScrollView scroll = new ScrollView(getContext());
                scroll.addView(detail);
                editor =
                        new MaterialAlertDialogBuilder(getContext())
                                .setTitle(R.string.storage_cookie_details)
                                .setView(scroll)
                                .setPositiveButton(R.string.ui_close, null)
                                .create();
                editor.setOnDismissListener(d -> editor = null);
                editor.show();
            }
            return;
        }
        boolean cookie = kind == BrowserPageStorage.Kind.COOKIES;
        LinearLayout fields = column(20);
        TextInputLayout nameBox = field(fields, R.string.storage_name);
        TextInputEditText name = (TextInputEditText) nameBox.getEditText();
        name.setId(R.id.browser_storage_name);
        name.setSingleLine(true);
        name.setText(entry == null ? "" : entry.name());
        if (cookie && entry != null) name.setEnabled(false);
        gap(fields, 12);
        TextInputLayout valueBox = field(fields, R.string.storage_value);
        TextInputEditText value = (TextInputEditText) valueBox.getEditText();
        value.setId(R.id.browser_storage_value);
        value.setMinLines(3);
        value.setMaxLines(8);
        value.setText(entry == null ? "" : entry.value());
        FontSizing.applyEditor(value);
        TextInputEditText attributes;
        TextInputLayout attributesBox;
        if (cookie) {
            gap(fields, 12);
            attributesBox = field(fields, R.string.storage_cookie_attributes);
            attributesBox.setHelperText(
                    getContext().getString(R.string.storage_cookie_attributes_help));
            attributes = (TextInputEditText) attributesBox.getEditText();
            attributes.setId(R.id.browser_storage_attributes);
            attributes.setMinLines(2);
            attributes.setMaxLines(5);
            attributes.setText(
                    entry == null
                            ? "Path=/" + (storage.url.startsWith("https:") ? "; Secure" : "")
                            : entry.attributes());
        } else {
            attributes = null;
            attributesBox = null;
        }
        ScrollView scroll = new ScrollView(getContext());
        scroll.addView(fields);
        editor =
                new MaterialAlertDialogBuilder(getContext())
                        .setTitle(entry == null ? R.string.storage_add : R.string.storage_edit)
                        .setView(scroll)
                        .setNegativeButton(R.string.ui_cancel, null)
                        .setPositiveButton(R.string.browser_save, null)
                        .create();
        AlertDialog opened = editor;
        opened.setOnDismissListener(
                d -> {
                    if (editor == opened) editor = null;
                });
        opened.show();
        boolean[] saving = {false};
        Runnable validate =
                () -> {
                    if (cookie) {
                        var result =
                                CookieSyntax.check(
                                        name.getText().toString(),
                                        value.getText().toString(),
                                        attributes.getText().toString(),
                                        entry != null);
                        nameBox.setError(result.nameError());
                        valueBox.setError(result.valueError());
                        String hint =
                                result.hint() == null
                                        ? getContext()
                                                .getString(R.string.storage_cookie_attributes_help)
                                        : result.hint();
                        if (!TextUtils.equals(attributesBox.getHelperText(), hint))
                            attributesBox.setHelperText(hint);
                        attributesBox.setError(result.attributesError());
                        opened.getButton(AlertDialog.BUTTON_POSITIVE)
                                .setEnabled(!saving[0] && result.valid());
                    } else opened.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(!saving[0]);
                };
        if (cookie) {
            TextWatcher watcher =
                    new TextWatcher() {
                        public void beforeTextChanged(
                                CharSequence s, int start, int count, int after) {}

                        public void onTextChanged(
                                CharSequence s, int start, int before, int count) {}

                        public void afterTextChanged(Editable text) {
                            validate.run();
                        }
                    };
            name.addTextChangedListener(watcher);
            value.addTextChangedListener(watcher);
            attributes.addTextChangedListener(watcher);
            validate.run();
        }
        opened.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(
                        v -> {
                            validate.run();
                            if (saving[0]
                                    || !opened.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled())
                                return;
                            if (!storage.available()) {
                                nameBox.setError(
                                        getContext().getString(R.string.storage_page_changed));
                                return;
                            }
                            BrowserPageStorage.Entry replacement =
                                    new BrowserPageStorage.Entry(
                                            name.getText().toString(),
                                            value.getText().toString(),
                                            attributes == null
                                                    ? ""
                                                    : attributes.getText().toString());
                            nameBox.setError(null);
                            valueBox.setError(null);
                            saving[0] = true;
                            opened.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
                            opened.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
                            opened.setCancelable(false);
                            name.setEnabled(false);
                            value.setEnabled(false);
                            if (attributes != null) attributes.setEnabled(false);
                            storage.save(kind, entry, replacement)
                                    .whenComplete(
                                            (done, error) ->
                                                    post(
                                                            () -> {
                                                                if (disposed || editor != opened)
                                                                    return;
                                                                saving[0] = false;
                                                                name.setEnabled(
                                                                        !cookie || entry == null);
                                                                value.setEnabled(true);
                                                                if (attributes != null)
                                                                    attributes.setEnabled(true);
                                                                opened.getButton(
                                                                                AlertDialog
                                                                                        .BUTTON_NEGATIVE)
                                                                        .setEnabled(true);
                                                                opened.setCancelable(true);
                                                                validate.run();
                                                                if (error != null) {
                                                                    Throwable cause = error;
                                                                    while (cause.getCause() != null)
                                                                        cause = cause.getCause();
                                                                    TextInputLayout box =
                                                                            cookie
                                                                                    ? attributesBox
                                                                                    : valueBox;
                                                                    if (cause
                                                                            instanceof
                                                                            CookieSyntax.Invalid
                                                                                    invalid)
                                                                        box =
                                                                                switch (invalid.field) {
                                                                                    case NAME ->
                                                                                            nameBox;
                                                                                    case VALUE ->
                                                                                            valueBox;
                                                                                    case ATTRIBUTES ->
                                                                                            attributesBox;
                                                                                };
                                                                    box.setError(
                                                                            errorMessage(error));
                                                                } else {
                                                                    opened.dismiss();
                                                                    load();
                                                                }
                                                            }));
                        });
        InputDialogs.show(opened, entry == null ? name : value);
    }

    void dispose() {
        disposed = true;
        contextPicker.dispose();
        if (rootStorage != null && rootStorage.frames != null)
            rootStorage.frames.remove(frameObserver);
        generation++;
        if (editor != null) editor.dismiss();
        if (confirmation != null) confirmation.dismiss();
    }

    private TextInputLayout field(LinearLayout parent, int hint) {
        TextInputLayout box =
                new TextInputLayout(
                        getContext(),
                        null,
                        com.google.android.material.R.attr.textInputOutlinedStyle);
        box.setHint(hint);
        TextInputEditText input = new TextInputEditText(box.getContext());
        input.setTextSize(16);
        input.setInputType(
                android.text.InputType.TYPE_CLASS_TEXT
                        | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                        | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        box.addView(input);
        parent.addView(box, new LayoutParams(-1, -2));
        return box;
    }

    private final class Entries extends RecyclerView.Adapter<Holder> {
        private List<BrowserPageStorage.Entry> values = List.of();

        void submit(List<BrowserPageStorage.Entry> next) {
            var previous = values;
            values = next;
            ScreenWidgets.updateRows(this, previous, next);
        }

        public Holder onCreateViewHolder(ViewGroup parent, int type) {
            return new Holder();
        }

        public int getItemCount() {
            return values.size();
        }

        public void onBindViewHolder(Holder holder, int position) {
            var entry = values.get(position);
            holder.name.setText(
                    entry.name().isEmpty()
                            ? getContext().getString(R.string.storage_empty_name)
                            : entry.name());
            holder.value.setText(
                    entry.value().isEmpty()
                            ? getContext().getString(R.string.storage_empty_value)
                            : preview(entry.value()));
            holder.attributes.setText(entry.attributes());
            holder.attributes.setVisibility(entry.attributes().isEmpty() ? GONE : VISIBLE);
            holder.itemView.setOnClickListener(v -> edit(entry));
            holder.more.setEnabled(writable());
            holder.more.setContentDescription(
                    getContext().getString(R.string.storage_item_options, entry.name()));
            holder.more.setOnClickListener(
                    v -> {
                        if (busy || disposed) return;
                        PopupMenu menu = new PopupMenu(getContext(), holder.more);
                        menu.getMenu()
                                .add(R.string.storage_edit)
                                .setOnMenuItemClickListener(
                                        i -> {
                                            edit(entry);
                                            return true;
                                        });
                        menu.getMenu()
                                .add(R.string.storage_delete)
                                .setOnMenuItemClickListener(
                                        i -> {
                                            confirm(entry);
                                            return true;
                                        });
                        menu.show();
                    });
        }
    }

    private final class Holder extends RecyclerView.ViewHolder {
        final MaterialTextView name, value, attributes;
        final MaterialButton more;

        Holder() {
            super(new LinearLayout(getContext()));
            LinearLayout row = (LinearLayout) itemView;
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(4), dp(14), 0, dp(14));
            row.setBackgroundResource(android.R.drawable.list_selector_background);
            row.setClickable(true);
            row.setFocusable(true);
            row.setLayoutParams(new RecyclerView.LayoutParams(-1, -2));
            LinearLayout text = column(0);
            row.addView(text, new LayoutParams(0, -2, 1));
            name = text("", 16);
            name.setTypeface(name.getTypeface(), android.graphics.Typeface.BOLD);
            name.setMaxLines(2);
            name.setEllipsize(TextUtils.TruncateAt.END);
            text.addView(name);
            value = text("", 13);
            value.setTypeface(AppFonts.editor(getContext()));
            value.setMaxLines(2);
            value.setEllipsize(TextUtils.TruncateAt.END);
            text.addView(value);
            attributes = text("", 12);
            attributes.setMaxLines(2);
            attributes.setEllipsize(TextUtils.TruncateAt.END);
            text.addView(attributes);
            more = icon(R.drawable.ic_more, R.string.storage_options, () -> {});
            row.addView(more, new LayoutParams(dp(48), dp(48)));
        }
    }

    private static String preview(String text) {
        return text.substring(0, Math.min(text.length(), 300));
    }

    private static String errorMessage(Throwable error) {
        while (error instanceof java.util.concurrent.CompletionException
                && error.getCause() != null) error = error.getCause();
        return error.getMessage() == null ? "Storage operation failed." : error.getMessage();
    }

    private MaterialButton icon(int drawable, int label, Runnable action) {
        MaterialButton button =
                new MaterialButton(
                        getContext(),
                        null,
                        com.google.android.material.R.attr.materialIconButtonStyle);
        button.setIconResource(drawable);
        button.setIconSize(dp(24));
        button.setIconPadding(0);
        button.setText("");
        button.setContentDescription(getContext().getString(label));
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(dp(12), 0, dp(12), 0);
        button.setInsetTop(0);
        button.setInsetBottom(0);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private MaterialTextView text(String content, int size) {
        MaterialTextView view = new MaterialTextView(getContext());
        view.setText(content);
        view.setTextSize(size);
        view.setTextColor(
                com.google.android.material.color.MaterialColors.getColor(
                        this, com.google.android.material.R.attr.colorOnSurface));
        return view;
    }

    private LinearLayout column(int padding) {
        LinearLayout layout = new LinearLayout(getContext());
        layout.setOrientation(VERTICAL);
        layout.setPadding(dp(padding), dp(padding), dp(padding), dp(padding));
        return layout;
    }

    private void gap(LinearLayout parent, int height) {
        parent.addView(new View(getContext()), new LayoutParams(1, dp(height)));
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}

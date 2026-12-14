package io.frankheat.gingersnap;

import android.content.*;
import android.os.*;
import android.text.*;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import androidx.annotation.NonNull;
import androidx.appcompat.widget.PopupMenu;
import androidx.recyclerview.widget.*;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textview.MaterialTextView;
import java.io.ByteArrayInputStream;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** The current note is the destination. Multiple-note management is an optional in-place sheet. */
@android.annotation.SuppressLint("ViewConstructor")
final class NotesView extends LinearLayout {
    private static final ExecutorService RENDER =
            Executors.newSingleThreadExecutor(
                    r -> {
                        Thread t = new Thread(r, "gingersnap-note-preview");
                        t.setDaemon(true);
                        return t;
                    });
    private final Session session;
    private final Consumer<String> error;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final EditText title, editor;
    private final MaterialTextView status;
    private final MessageFindBar findBar;
    private final FrameLayout content;
    private final MaterialButton options, previewAction;
    private WebView preview;
    private BottomSheetDialog sheet;
    private androidx.appcompat.app.AlertDialog deleteDialog;
    private Runnable refreshNotes;
    private String owner = "";
    private NotesStore.Note note;
    private boolean binding, dirty, disposed, previewing, loading;
    private int generation, saveVersion, previewVersion;
    private MessageMatches matches;
    private int selectedMatch = -1;
    private CompletableFuture<Void> lastSave = CompletableFuture.completedFuture(null);
    private final Runnable save = () -> flush();

    NotesView(Context context, Session session, Consumer<String> error) {
        super(context);
        this.session = session;
        this.error = error;
        setId(R.id.notes_screen);
        setOrientation(VERTICAL);
        setSaveFromParentEnabled(false);
        int inset = getResources().getDimensionPixelSize(R.dimen.tool_content_inset);
        LinearLayout bar = new LinearLayout(context);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(inset, dp(4), inset, dp(4));
        addView(bar, new LayoutParams(-1, dp(64)));
        LinearLayout labels = new LinearLayout(context);
        labels.setOrientation(VERTICAL);
        bar.addView(labels, new LayoutParams(0, -2, 1));
        title = new EditText(context);
        title.setId(R.id.notes_title);
        title.setSaveEnabled(false);
        title.setSingleLine(true);
        title.setTextSize(18);
        title.setTextColor(color(com.google.android.material.R.attr.colorOnSurface));
        title.setBackground(null);
        title.setPadding(0, 0, dp(8), 0);
        title.setHint("Note title");
        title.setContentDescription("Note title");
        title.setFilters(new InputFilter[] {new InputFilter.LengthFilter(80)});
        labels.addView(title, new LayoutParams(-1, -2));
        status = new MaterialTextView(context);
        status.setTextSize(11);
        status.setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant));
        labels.addView(status, new LayoutParams(-1, -2));
        status.setOnClickListener(
                v -> {
                    if (note == null) refresh();
                    else flush();
                });
        MaterialButton picker = icon(R.drawable.ic_document, "Choose note", v -> showNotes());
        picker.setId(R.id.notes_picker);
        bar.addView(picker, new LayoutParams(dp(48), dp(48)));
        previewAction =
                icon(
                        R.drawable.ic_preview,
                        "Preview",
                        v -> {
                            if (ready()) setPreview(!previewing);
                        });
        previewAction.setId(R.id.notes_preview_toggle);
        previewAction.setEnabled(false);
        previewAction.setTooltipText("Preview");
        bar.addView(previewAction, new LayoutParams(dp(48), dp(48)));
        options = icon(R.drawable.ic_more, "Note options", v -> menu());
        options.setId(R.id.notes_options);
        bar.addView(options, new LayoutParams(dp(48), dp(48)));
        content = new FrameLayout(context);
        addView(content, new LayoutParams(-1, 0, 1));
        editor = new EditText(context);
        editor.setId(R.id.notes_editor);
        editor.setSaveEnabled(false);
        editor.setGravity(Gravity.TOP | Gravity.START);
        editor.setBackground(null);
        editor.setPadding(inset, dp(12), inset, dp(24));
        editor.setTextColor(color(com.google.android.material.R.attr.colorOnSurface));
        editor.setHintTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant));
        editor.setHint("Write a note…\n\nMarkdown is supported.");
        FontSizing.applyEditor(editor);
        editor.setInputType(
                android.text.InputType.TYPE_CLASS_TEXT
                        | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                        | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        editor.setHorizontallyScrolling(false);
        editor.setFilters(new InputFilter[] {new InputFilter.LengthFilter(NotesStore.TEXT_LIMIT)});
        content.addView(editor, new FrameLayout.LayoutParams(-1, -1));
        findBar =
                new MessageFindBar(
                        context,
                        new MessageFindBar.Target() {
                            public CharSequence snapshot() {
                                return editor.getText().toString();
                            }

                            public void highlight(MessageMatches result, int current) {
                                matches = result;
                                selectedMatch = current;
                                paintMatches();
                            }

                            public void reveal(int start, int length) {
                                MessageFindBar.scroll(editor, start);
                            }
                        });
        findBar.setId(R.id.notes_find_bar);
        var query = (EditText) findBar.findViewById(R.id.message_find_query);
        query.setHint("Find in note");
        query.setContentDescription("Find in note");
        addView(findBar, new LayoutParams(-1, -2));
        editor.getViewTreeObserver().addOnScrollChangedListener(this::paintMatches);
        TextWatcher edits =
                new TextWatcher() {
                    public void beforeTextChanged(CharSequence s, int a, int n, int after) {}

                    public void onTextChanged(CharSequence s, int a, int before, int n) {
                        if (!binding && note != null) {
                            dirty = true;
                            status.setText(R.string.notes_unsaved);
                            main.removeCallbacks(save);
                            main.postDelayed(save, 500);
                            if (findBar.active()) findBar.changed();
                        }
                    }

                    public void afterTextChanged(Editable text) {}
                };
        title.addTextChangedListener(edits);
        editor.addTextChangedListener(edits);

        title.setEnabled(false);
        editor.setEnabled(false);
    }

    void refresh() {
        if (disposed) return;
        String next = session.projectId();
        if (next.equals(owner)) {
            if (note == null && !loading && !next.isEmpty() && isShown()) load(null, false);
            return;
        }
        flush();
        findBar.close();
        generation++;
        if (sheet != null) sheet.dismiss();
        if (deleteDialog != null) deleteDialog.dismiss();
        owner = next;
        note = null;
        loading = false;
        lastSave = CompletableFuture.completedFuture(null);
        dirty = false;
        binding = true;
        title.setText("");
        editor.setText("");
        binding = false;
        setPreview(false);
        status.setText("");
        title.setEnabled(false);
        editor.setEnabled(false);
        if (!owner.isEmpty() && isShown()) load(null, false);
    }

    private void load(String id, boolean create) {
        if (owner.isEmpty() || disposed || loading) return;
        findBar.close();
        loading = true;
        int token = ++generation;
        String project = owner;
        title.setEnabled(false);
        editor.setEnabled(false);
        status.setText(R.string.notes_opening);
        previewAction.setEnabled(false);
        flush().thenCompose(v -> create ? session.addNote(project) : session.openNote(project, id))
                .whenComplete(
                        (loaded, failure) ->
                                main.post(
                                        () -> {
                                            if (disposed
                                                    || token != generation
                                                    || !owner.equals(project)) return;
                                            loading = false;
                                            if (failure != null) {
                                                previewAction.setEnabled(note != null);
                                                title.setEnabled(note != null);
                                                editor.setEnabled(note != null);
                                                status.setText(R.string.notes_open_failed);
                                                error.accept(message(failure));
                                                return;
                                            }
                                            note = loaded;
                                            dirty = session.noteUnsaved(project, loaded.id());
                                            lastSave = CompletableFuture.completedFuture(null);
                                            binding = true;
                                            title.setText(loaded.title());
                                            editor.setText(loaded.body());
                                            editor.setSelection(
                                                    Math.min(loaded.cursor(), editor.length()),
                                                    Math.min(loaded.end(), editor.length()));
                                            binding = false;
                                            title.setEnabled(true);
                                            editor.setEnabled(true);
                                            status.setText(
                                                    dirty
                                                            ? R.string.notes_retry
                                                            : R.string.notes_saved);
                                            setPreview(false);
                                            editor.post(
                                                    () -> {
                                                        if (!disposed && token == generation)
                                                            editor.scrollTo(0, loaded.scroll());
                                                    });
                                            if (refreshNotes != null
                                                    && sheet != null
                                                    && sheet.isShowing()) refreshNotes.run();
                                        }));
    }

    CompletableFuture<Void> flush() {
        main.removeCallbacks(save);
        if (note == null) return lastSave;
        NotesStore.Note snapshot =
                new NotesStore.Note(
                        note.id(),
                        title.getText().toString(),
                        editor.getText().toString(),
                        Math.max(0, editor.getSelectionStart()),
                        Math.max(0, editor.getSelectionEnd()),
                        editor.getScrollY(),
                        dirty ? System.currentTimeMillis() : note.updated());
        if (!dirty && snapshot.equals(note) && !lastSave.isCompletedExceptionally())
            return lastSave;
        note = snapshot;
        dirty = false;
        int version = ++saveVersion, token = generation;
        String project = owner;
        status.setText(R.string.notes_saving);
        lastSave = session.saveNote(project, snapshot);
        lastSave.whenComplete(
                (v, failure) ->
                        main.post(
                                () -> {
                                    if (disposed || token != generation || version != saveVersion)
                                        return;
                                    if (failure != null) {
                                        dirty = true;
                                        status.setText(R.string.notes_retry);
                                        error.accept(message(failure));
                                    } else if (!dirty) status.setText(R.string.notes_saved);
                                }));
        return lastSave;
    }

    private void menu() {
        if (loading) return;
        if (note == null) {
            refresh();
            return;
        }
        PopupMenu menu = EditorMenu.popup(options);
        menu.getMenu().add(0, 2, 1, "Find in note");
        menu.setOnMenuItemClickListener(
                item -> {
                    if (item.getItemId() == 2) {
                        setPreview(false);
                        EditorMenu.afterPopup(this, findBar::open);
                    }
                    return true;
                });
        menu.show();
    }

    private void confirmDelete(String project, String id, String name) {
        if (disposed || loading || !project.equals(owner) || deleteDialog != null) return;
        long activation = session.projectVersion();
        var opened =
                new MaterialAlertDialogBuilder(getContext())
                        .setTitle("Delete note?")
                        .setMessage("Delete “" + name + "”? This cannot be undone.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton(
                                "Delete",
                                (d, w) -> {
                                    if (disposed
                                            || loading
                                            || !project.equals(owner)
                                            || !project.equals(session.projectId())
                                            || activation != session.projectVersion()
                                            || deleteDialog != d
                                            || !deleteDialog.isShowing()) return;
                                    boolean current = note != null && id.equals(note.id());
                                    loading = true;
                                    previewAction.setEnabled(false);
                                    title.setEnabled(false);
                                    editor.setEnabled(false);
                                    int token = ++generation;
                                    flush().thenCompose(v -> session.deleteNote(project, id))
                                            .whenComplete(
                                                    (next, failure) ->
                                                            main.post(
                                                                    () -> {
                                                                        if (disposed
                                                                                || token
                                                                                        != generation
                                                                                || !owner.equals(
                                                                                        project))
                                                                            return;
                                                                        loading = false;
                                                                        previewAction.setEnabled(
                                                                                note != null);
                                                                        title.setEnabled(
                                                                                note != null);
                                                                        editor.setEnabled(
                                                                                note != null);
                                                                        if (failure != null) {
                                                                            status.setText(
                                                                                    R.string
                                                                                            .notes_delete_failed);
                                                                            error.accept(
                                                                                    message(
                                                                                            failure));
                                                                            return;
                                                                        }
                                                                        if (current) {
                                                                            note = null;
                                                                            dirty = false;
                                                                            load(next.id(), false);
                                                                        } else if (refreshNotes
                                                                                != null)
                                                                            refreshNotes.run();
                                                                    }));
                                })
                        .create();
        deleteDialog = opened;
        opened.setOnDismissListener(
                d -> {
                    if (deleteDialog == opened) deleteDialog = null;
                });
        opened.show();
    }

    private void setPreview(boolean show) {
        int renderVersion = ++previewVersion;
        previewing = show;
        previewAction.setIconResource(show ? R.drawable.ic_edit : R.drawable.ic_preview);
        previewAction.setContentDescription(show ? "Edit Markdown" : "Preview");
        previewAction.setTooltipText(show ? "Edit Markdown" : "Preview");
        previewAction.setEnabled(note != null && !loading);
        editor.setVisibility(show ? GONE : VISIBLE);
        if (!show) {
            if (preview != null) preview.setVisibility(GONE);
            return;
        }
        findBar.close();
        flush();
        ((android.view.inputmethod.InputMethodManager)
                        getContext().getSystemService(Context.INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(getWindowToken(), 0);
        if (preview == null) {
            preview = new WebView(getContext());
            preview.setId(R.id.notes_preview);
            preview.setBackgroundColor(color(com.google.android.material.R.attr.colorSurface));
            var settings = preview.getSettings();
            settings.setJavaScriptEnabled(false);
            settings.setTextZoom(100);
            settings.setAllowFileAccess(false);
            settings.setAllowContentAccess(false);
            settings.setBlockNetworkLoads(true);
            settings.setBlockNetworkImage(true);
            preview.setWebViewClient(
                    new WebViewClient() {
                        @Override
                        public WebResourceResponse shouldInterceptRequest(
                                WebView view, WebResourceRequest request) {
                            if (request.getUrl().toString().startsWith("data:font/ttf;base64,"))
                                return null;
                            return new WebResourceResponse(
                                    "text/plain", "UTF-8", new ByteArrayInputStream(new byte[0]));
                        }

                        @Override
                        public boolean shouldOverrideUrlLoading(
                                WebView view, WebResourceRequest request) {
                            String scheme = request.getUrl().getScheme();
                            if (request.hasGesture()
                                    && ("https".equals(scheme) || "http".equals(scheme)))
                                new MaterialAlertDialogBuilder(getContext())
                                        .setTitle("Open link in browser?")
                                        .setMessage(request.getUrl().toString())
                                        .setNegativeButton("Cancel", null)
                                        .setPositiveButton(
                                                "Open",
                                                (d, w) -> {
                                                    try {
                                                        getContext()
                                                                .startActivity(
                                                                        new Intent(
                                                                                        Intent
                                                                                                .ACTION_VIEW,
                                                                                        request
                                                                                                .getUrl())
                                                                                .addCategory(
                                                                                        Intent
                                                                                                .CATEGORY_BROWSABLE));
                                                    } catch (ActivityNotFoundException absent) {
                                                        error.accept("No browser is available");
                                                    }
                                                })
                                        .show();
                            return true;
                        }
                    });
            content.addView(preview, new FrameLayout.LayoutParams(-1, -1));
        }
        preview.loadDataWithBaseURL("https://notes.invalid/", "", "text/html", "UTF-8", null);
        preview.setVisibility(VISIBLE);
        int token = generation;
        String text = editor.getText().toString();
        int bg = color(com.google.android.material.R.attr.colorSurface),
                fg = color(com.google.android.material.R.attr.colorOnSurface),
                accent = color(androidx.appcompat.R.attr.colorPrimary),
                muted = color(com.google.android.material.R.attr.colorSurfaceContainerLow);
        var preferences = new AppSettings(getContext());
        int uiFont = NotesPreviewFonts.ui(preferences.uiFont()),
                codeFont =
                        NotesPreviewFonts.editor(
                                preferences.editorFont(), preferences.editorWeight()),
                weight = preferences.editorWeight().weight;
        float size =
                FontSizing.editorPixels(getContext(), preferences.editorFontSize())
                        / getResources().getDisplayMetrics().density;
        Context fontContext = getContext().getApplicationContext();
        RENDER.execute(
                () -> {
                    try {
                        String html =
                                NotesMarkdown.page(
                                        NotesMarkdown.render(text),
                                        bg,
                                        fg,
                                        accent,
                                        muted,
                                        size,
                                        NotesPreviewFonts.read(fontContext, uiFont),
                                        NotesPreviewFonts.read(fontContext, codeFont),
                                        weight);
                        main.post(
                                () -> {
                                    if (!disposed
                                            && previewing
                                            && token == generation
                                            && renderVersion == previewVersion)
                                        preview.loadDataWithBaseURL(
                                                "https://notes.invalid/",
                                                html,
                                                "text/html",
                                                "UTF-8",
                                                null);
                                });
                    } catch (Exception failed) {
                        main.post(
                                () -> {
                                    if (!disposed
                                            && token == generation
                                            && renderVersion == previewVersion) {
                                        setPreview(false);
                                        error.accept("Could not render this note");
                                    }
                                });
                    }
                });
    }

    private void paintMatches() {
        MessageFindBar.highlight(editor, 0, matches, selectedMatch);
    }

    private void showNotes() {
        if (disposed || owner.isEmpty() || loading || sheet != null) return;
        flush();
        String project = owner;
        long activation = session.projectVersion();
        BottomSheetDialog opened = new BottomSheetDialog(getContext());
        sheet = opened;
        java.util.function.BooleanSupplier valid =
                () ->
                        !disposed
                                && sheet == opened
                                && opened.isShowing()
                                && project.equals(owner)
                                && project.equals(session.projectId())
                                && activation == session.projectVersion();
        OrderedSheetPanel panel =
                new OrderedSheetPanel(
                        getContext(), "Notes", "Close notes", opened::dismiss, R.id.notes_list);
        var bar = panel.toolbar;
        bar.getMenu()
                .add(0, R.id.notes_new, 0, "New note")
                .setIcon(R.drawable.ic_add)
                .setIconTintList(
                        android.content.res.ColorStateList.valueOf(
                                color(com.google.android.material.R.attr.colorOnSurface)))
                .setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS);
        bar.setOnMenuItemClickListener(
                item -> {
                    if (item.getItemId() != R.id.notes_new) return false;
                    if (!valid.getAsBoolean() || loading) return true;
                    opened.dismiss();
                    load(null, true);
                    return true;
                });
        RecyclerView list = panel.list;
        boolean[] reveal = {true};
        List<NotesStore.Entry> entries = new ArrayList<>();
        final class Ordering extends ItemTouchHelper.SimpleCallback {
            boolean moving, cancelled, saving;
            String id;
            List<NotesStore.Entry> before = List.of();

            Ordering() {
                super(ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0);
            }

            @Override
            public int getMovementFlags(
                    @NonNull RecyclerView view, @NonNull RecyclerView.ViewHolder holder) {
                return !valid.getAsBoolean() || loading || saving
                        ? 0
                        : super.getMovementFlags(view, holder);
            }

            // AndroidX supplies the haptic; clear pressed state to avoid a click on release.
            @Override
            public void onSelectedChanged(RecyclerView.ViewHolder holder, int state) {
                if (state == ItemTouchHelper.ACTION_STATE_DRAG && holder != null) {
                    int at = holder.getBindingAdapterPosition();
                    if (at >= 0 && at < entries.size()) {
                        moving = true;
                        cancelled = false;
                        holder.itemView.setPressed(false);
                        id = entries.get(at).id();
                        before = List.copyOf(entries);
                    }
                }
                super.onSelectedChanged(holder, state);
            }

            @Override
            public boolean onMove(
                    @NonNull RecyclerView view,
                    @NonNull RecyclerView.ViewHolder source,
                    @NonNull RecyclerView.ViewHolder target) {
                return move(source.getBindingAdapterPosition(), target.getBindingAdapterPosition());
            }

            boolean move(int from, int to) {
                if (!valid.getAsBoolean()
                        || loading
                        || saving
                        || from < 0
                        || to < 0
                        || from >= entries.size()
                        || to >= entries.size()
                        || from == to) return false;
                entries.add(to, entries.remove(from));
                list.getAdapter().notifyItemMoved(from, to);
                return true;
            }

            void persist(String noteId, int position) {
                if (!valid.getAsBoolean() || loading) return;
                saving = true;
                session.moveNote(project, noteId, position)
                        .whenComplete(
                                (v, failure) ->
                                        main.post(
                                                () -> {
                                                    saving = false;
                                                    if (!valid.getAsBoolean()) return;
                                                    if (failure != null)
                                                        error.accept(message(failure));
                                                    if (refreshNotes != null) refreshNotes.run();
                                                }));
            }

            @Override
            public void onSwiped(@NonNull RecyclerView.ViewHolder holder, int direction) {}

            @Override
            public void clearView(
                    @NonNull RecyclerView view, @NonNull RecyclerView.ViewHolder holder) {
                super.clearView(view, holder);
                if (!moving) return;
                moving = false;
                if (cancelled) {
                    entries.clear();
                    entries.addAll(before);
                    list.getAdapter().notifyDataSetChanged();
                    return;
                }
                for (int i = 0; i < entries.size(); i++)
                    if (entries.get(i).id().equals(id)) {
                        persist(id, i);
                        break;
                    }
            }
        }
        Ordering ordering = new Ordering();
        ItemTouchHelper drag = new ItemTouchHelper(ordering);
        drag.attachToRecyclerView(list);
        list.setOnTouchListener(
                (view, event) -> {
                    if (ordering.moving
                            && (event.getActionMasked() == MotionEvent.ACTION_CANCEL
                                    || event.getActionMasked() == MotionEvent.ACTION_UP
                                            && (event.getX() < 0
                                                    || event.getX() > list.getWidth()
                                                    || event.getY() < 0
                                                    || event.getY() > list.getHeight())))
                        ordering.cancelled = true;
                    return false;
                });
        RecyclerView.Adapter<NoteHolder> adapter =
                new RecyclerView.Adapter<>() {
                    public int getItemCount() {
                        return entries.size();
                    }

                    @NonNull
                    public NoteHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
                        var row = new OrderedSheetRow(getContext());
                        row.handle.setId(R.id.notes_drag);
                        return new NoteHolder(row);
                    }

                    public void onBindViewHolder(@NonNull NoteHolder holder, int position) {
                        var item = entries.get(position);
                        holder.row.bind(
                                item.title(), null, note != null && item.id().equals(note.id()));
                        holder.row.setContentDescription(
                                getContext()
                                        .getString(R.string.notes_title_description, item.title()));
                        androidx.core.view.ViewCompat.setStateDescription(
                                holder.row,
                                note != null && item.id().equals(note.id())
                                        ? getContext().getString(R.string.notes_current)
                                        : null);
                        holder.row.setOnClickListener(
                                v -> {
                                    if (!valid.getAsBoolean()
                                            || loading
                                            || ordering.moving
                                            || ordering.saving) return;
                                    opened.dismiss();
                                    if (note == null || !note.id().equals(item.id()))
                                        load(item.id(), false);
                                });
                        holder.handle.setContentDescription(
                                getContext().getString(R.string.notes_reorder, item.title()));
                        holder.handle.setTooltipText(holder.handle.getContentDescription());
                        holder.handle.setOnTouchListener(
                                (v, event) -> {
                                    if (valid.getAsBoolean()
                                            && !loading
                                            && !ordering.saving
                                            && event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                                        list.getParent().requestDisallowInterceptTouchEvent(true);
                                        drag.startDrag(holder);
                                    }
                                    return false;
                                });
                        androidx.core.view.ViewCompat.removeAccessibilityAction(
                                holder.row, R.id.notes_move_up);
                        androidx.core.view.ViewCompat.removeAccessibilityAction(
                                holder.row, R.id.notes_move_down);
                        if (position > 0)
                            androidx.core.view.ViewCompat.replaceAccessibilityAction(
                                    holder.row,
                                    new androidx.core.view.accessibility.AccessibilityNodeInfoCompat
                                            .AccessibilityActionCompat(
                                            R.id.notes_move_up,
                                            getContext().getString(R.string.notes_move_up)),
                                    null,
                                    (v, args) -> {
                                        int from = holder.getBindingAdapterPosition();
                                        if (ordering.move(from, from - 1)) {
                                            ordering.persist(item.id(), from - 1);
                                            return true;
                                        }
                                        return false;
                                    });
                        if (position < entries.size() - 1)
                            androidx.core.view.ViewCompat.replaceAccessibilityAction(
                                    holder.row,
                                    new androidx.core.view.accessibility.AccessibilityNodeInfoCompat
                                            .AccessibilityActionCompat(
                                            R.id.notes_move_down,
                                            getContext().getString(R.string.notes_move_down)),
                                    null,
                                    (v, args) -> {
                                        int from = holder.getBindingAdapterPosition();
                                        if (ordering.move(from, from + 1)) {
                                            ordering.persist(item.id(), from + 1);
                                            return true;
                                        }
                                        return false;
                                    });
                        holder.more.setContentDescription(
                                getContext().getString(R.string.notes_options, item.title()));
                        holder.more.setTooltipText(holder.more.getContentDescription());
                        holder.more.setOnClickListener(
                                v -> {
                                    if (!valid.getAsBoolean()
                                            || loading
                                            || ordering.moving
                                            || ordering.saving) return;
                                    PopupMenu popup = EditorMenu.popup(holder.more);
                                    popup.getMenu()
                                            .add("Delete note")
                                            .setOnMenuItemClickListener(
                                                    action -> {
                                                        if (valid.getAsBoolean())
                                                            confirmDelete(
                                                                    project,
                                                                    item.id(),
                                                                    item.title());
                                                        return true;
                                                    });
                                    popup.show();
                                });
                    }
                };
        list.setAdapter(adapter);
        Runnable refresh =
                () ->
                        session.notes(project)
                                .whenComplete(
                                        (loaded, failure) ->
                                                main.post(
                                                        () -> {
                                                            if (!valid.getAsBoolean()
                                                                    || ordering.moving
                                                                    || ordering.saving) return;
                                                            if (failure != null) {
                                                                error.accept(message(failure));
                                                                return;
                                                            }
                                                            entries.clear();
                                                            entries.addAll(loaded);
                                                            list.getAdapter()
                                                                    .notifyDataSetChanged();
                                                            if (reveal[0]) {
                                                                reveal[0] = false;
                                                                if (note != null)
                                                                    for (int i = 0;
                                                                            i < entries.size();
                                                                            i++)
                                                                        if (entries.get(i)
                                                                                .id()
                                                                                .equals(
                                                                                        note
                                                                                                .id())) {
                                                                            panel.revealSelection(
                                                                                    i);
                                                                            break;
                                                                        }
                                                            }
                                                        }));
        refreshNotes = refresh;
        opened.setOnDismissListener(
                d -> {
                    ordering.cancelled = true;
                    drag.attachToRecyclerView(null);
                    if (sheet == opened) {
                        sheet = null;
                        refreshNotes = null;
                    }
                });
        panel.install(opened);
        opened.show();
        panel.expand(opened);
        refresh.run();
    }

    private static final class NoteHolder extends RecyclerView.ViewHolder {
        final OrderedSheetRow row;
        final MaterialButton more, handle;

        NoteHolder(OrderedSheetRow row) {
            super(row);
            this.row = row;
            more = row.more;
            handle = row.handle;
        }
    }

    boolean ready() {
        return !loading && note != null && owner.equals(session.projectId());
    }

    boolean back() {
        if (previewing) {
            setPreview(false);
            return true;
        }
        if (findBar.active()) {
            findBar.close();
            return true;
        }
        return false;
    }

    void scrollToTop() {
        editor.scrollTo(0, 0);
        if (preview != null) preview.scrollTo(0, 0);
    }

    void dispose() {
        flush();
        findBar.dispose();
        disposed = true;
        generation++;
        main.removeCallbacks(save);
        if (sheet != null) sheet.dismiss();
        if (deleteDialog != null) deleteDialog.dismiss();
        if (preview != null) {
            content.removeView(preview);
            preview.destroy();
            preview = null;
        }
    }

    private String message(Throwable failure) {
        while (failure.getCause() != null) failure = failure.getCause();
        return failure.getMessage() == null ? "Could not save note" : failure.getMessage();
    }

    private MaterialButton icon(int resource, String label, OnClickListener action) {
        MaterialButton button =
                new MaterialButton(
                        new androidx.appcompat.view.ContextThemeWrapper(
                                getContext(), R.style.ThemeOverlay_Gingersnap_TextButton));
        button.setText("");
        button.setIconResource(resource);
        button.setIconSize(dp(24));
        button.setIconPadding(0);
        button.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
        button.setContentDescription(label);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(dp(12), 0, dp(12), 0);
        button.setOnClickListener(action);
        return button;
    }

    private int color(int attr) {
        return MaterialColors.getColor(this, attr);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}

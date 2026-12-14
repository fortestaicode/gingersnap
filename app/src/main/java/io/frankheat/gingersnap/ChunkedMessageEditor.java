package io.frankheat.gingersnap;

import android.content.Context;
import android.text.*;
import android.view.*;
import androidx.recyclerview.widget.*;
import com.google.android.material.textfield.TextInputEditText;
import java.util.*;

/** Virtualized editing of large HTTP messages. Row boundaries never insert text or newlines. */
@android.annotation.SuppressLint("ViewConstructor")
final class ChunkedMessageEditor extends RecyclerView {
    static final int THRESHOLD = 64 * 1024, CHUNK = 4096;
    private final TextInputEditText source;
    private final List<Part> parts = new ArrayList<>();
    private final Rows rows = new Rows();
    private boolean binding, syncing, writingSource;
    private int totalLines = 1, pendingCaret = -1, restoredStart = -1, restoredEnd = -1;
    private Runnable focusChanged = () -> {};
    private MessageMatches found;
    private int foundAt = -1;
    private long findScroll;
    private final TextWatcher watcher =
            new TextWatcher() {
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

                public void onTextChanged(CharSequence s, int start, int before, int count) {}

                public void afterTextChanged(Editable value) {
                    if (!syncing) rebuild();
                }
            };

    private static final class Part {
        String text;
        int offset, line;
        boolean startsLine;

        Part(String text) {
            this.text = text;
        }
    }

    ChunkedMessageEditor(Context context, TextInputEditText source) {
        super(context);
        this.source = source;
        setLayoutManager(new LinearLayoutManager(context));
        setAdapter(rows);
        setItemAnimator(null);
        setPadding(0, dp(8), 0, dp(8));
        setClipToPadding(false);
        boolean dark =
                (getResources().getConfiguration().uiMode
                                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                        == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        setBackgroundColor(
                new AppSettings(context).messageTheme() == AppSettings.MessageTheme.PLAIN
                        ? com.google.android.material.color.MaterialColors.getColor(
                                context,
                                com.google.android.material.R.attr.colorSurface,
                                "Material theme required")
                        : new HttpTheme(dark).background);
        addItemDecoration(
                new RecyclerView.ItemDecoration() {
                    @Override
                    public void onDraw(
                            android.graphics.Canvas canvas,
                            RecyclerView parent,
                            RecyclerView.State state) {
                        if (parent.getChildCount() > 0
                                && parent.getChildAt(0) instanceof NumberedMessageEditText field)
                            field.drawGutterBackground(canvas, parent.getHeight());
                    }
                });
        addOnScrollListener(
                new RecyclerView.OnScrollListener() {
                    public void onScrolled(RecyclerView view, int dx, int dy) {
                        if (found != null) findHighlight(found, foundAt);
                    }
                });
        source.addTextChangedListener(watcher);
        rebuild();
    }

    void findHighlight(MessageMatches matches, int current) {
        if (matches == null) findScroll++;
        found = matches;
        foundAt = current;
        for (int i = 0; i < getChildCount(); i++) {
            Cell cell = (Cell) getChildViewHolder(getChildAt(i));
            if (cell.part != null)
                MessageFindBar.highlight(cell.field, cell.part.offset, found, foundAt);
        }
    }

    void revealMatch(int offset) {
        int index = parts.size() - 1;
        for (int i = 0; i < parts.size(); i++)
            if (offset < parts.get(i).offset + parts.get(i).text.length()) {
                index = i;
                break;
            }
        long ticket = ++findScroll;
        MessageFindBar.scroll(
                this,
                index,
                Math.max(0, offset - parts.get(index).offset),
                () -> ticket == findScroll);
    }

    void onFocusChanged(Runnable callback) {
        focusChanged = callback;
    }

    private void rebuild() {
        restoredStart = restoredEnd = -1;
        parts.clear();
        String text = source.getText().toString();
        for (int start = 0; start < text.length(); ) {
            int end = Math.min(text.length(), start + CHUNK);
            if (end < text.length()
                    && Character.isLowSurrogate(text.charAt(end))
                    && Character.isHighSurrogate(text.charAt(end - 1))) end--;
            int newline = text.lastIndexOf('\n', end - 1);
            if (end < text.length() && newline >= end - 512 && newline >= start) end = newline + 1;
            parts.add(new Part(text.substring(start, end)));
            start = end;
        }
        if (parts.isEmpty()) parts.add(new Part(""));
        renumber();
        rows.notifyDataSetChanged();
    }

    private void renumber() {
        int offset = 0, line = 1;
        boolean start = true;
        for (Part part : parts) {
            part.offset = offset;
            part.line = line;
            part.startsLine = start;
            for (int i = 0; i < part.text.length(); i++) if (part.text.charAt(i) == '\n') line++;
            offset += part.text.length();
            if (!part.text.isEmpty()) start = part.text.charAt(part.text.length() - 1) == '\n';
        }
        totalLines = line;
    }

    private void edited(Cell cell) {
        if (binding || syncing || cell.part == null) return;
        Part part = cell.part;
        int index = parts.indexOf(part);
        if (index < 0) return;
        String next = cell.field.getText().toString();
        if (next.equals(part.text)) return;
        int expected = source.length() - part.text.length() + next.length(),
                previousLines = totalLines;
        syncing = true;
        writingSource = true;
        try {
            source.getText().replace(part.offset, part.offset + part.text.length(), next);
        } finally {
            syncing = false;
            writingSource = false;
        }
        if (source.length() != expected) {
            rebuild();
            return;
        }
        part.text = next;
        renumber();
        cell.field.numbering(part.line, part.startsLine, totalLines, index < parts.size() - 1);
        if (previousLines != totalLines)
            post(
                    () -> {
                        for (int i = 0; i < getChildCount(); i++) {
                            View child = getChildAt(i);
                            Cell visible = (Cell) getChildViewHolder(child);
                            if (visible.part != null) {
                                int at = parts.indexOf(visible.part);
                                if (at >= 0)
                                    visible.field.numbering(
                                            visible.part.line,
                                            visible.part.startsLine,
                                            totalLines,
                                            at < parts.size() - 1);
                            }
                        }
                    });
    }

    private void replaceLarge(Part part, int start, int end, String text) {
        if (!parts.contains(part)) return;
        int at = part.offset + start;
        pendingCaret = at + text.length();
        writingSource = true;
        try {
            source.getText().replace(at, part.offset + end, text);
        } finally {
            writingSource = false;
        }
        pendingCaret = Math.min(pendingCaret, source.length());
        scrollToCaret();
    }

    private void scrollToCaret() {
        if (pendingCaret < 0) return;
        int index = parts.size() - 1;
        for (int i = 0; i < parts.size(); i++)
            if (pendingCaret <= parts.get(i).offset + parts.get(i).text.length()) {
                index = i;
                break;
            }
        scrollToPosition(index);
    }

    boolean writingSource() {
        return writingSource;
    }

    void focusAt(int offset) {
        restoredStart = restoredEnd = -1;
        pendingCaret = Math.max(0, Math.min(source.length(), offset));
        scrollToCaret();
        post(
                () -> {
                    if (pendingCaret < 0) return;
                    for (int i = 0; i < getChildCount(); i++) {
                        Cell cell = (Cell) getChildViewHolder(getChildAt(i));
                        if (cell.part != null
                                && pendingCaret >= cell.part.offset
                                && pendingCaret <= cell.part.offset + cell.part.text.length()) {
                            int at = pendingCaret - cell.part.offset;
                            pendingCaret = -1;
                            cell.field.requestFocus();
                            cell.field.setSelection(at);
                            break;
                        }
                    }
                });
    }

    int selection() {
        View focus = findFocus();
        if (focus instanceof NumberedMessageEditText field) {
            Cell cell = (Cell) findContainingViewHolder(field);
            if (cell != null && cell.part != null)
                return cell.part.offset + Math.max(0, field.getSelectionStart());
        }
        return Math.max(0, source.getSelectionStart());
    }

    int selectionEnd() {
        View focus = findFocus();
        if (focus instanceof NumberedMessageEditText field) {
            Cell cell = (Cell) findContainingViewHolder(field);
            if (cell != null && cell.part != null)
                return cell.part.offset + Math.max(0, field.getSelectionEnd());
        }
        return Math.max(0, source.getSelectionEnd());
    }

    boolean editing() {
        return isShown() && findFocus() instanceof NumberedMessageEditText;
    }

    HttpMessageView.Scroll scrollState() {
        var layout = (LinearLayoutManager) getLayoutManager();
        int position = Math.max(0, layout.findFirstVisibleItemPosition());
        View first = layout.findViewByPosition(position);
        return new HttpMessageView.Scroll(
                position, first == null ? 0 : first.getTop() - getPaddingTop());
    }

    void restore(HttpMessageView.Scroll scroll, int selection, int selectionEnd) {
        pendingCaret = -1;
        if (scroll != null)
            ((LinearLayoutManager) getLayoutManager())
                    .scrollToPositionWithOffset(
                            Math.min(scroll.position(), parts.size() - 1), scroll.offset());
        source.setSelection(
                Math.max(0, Math.min(source.length(), selection)),
                Math.max(0, Math.min(source.length(), selectionEnd)));
        restoredStart = source.getSelectionStart();
        restoredEnd = source.getSelectionEnd();
        for (int i = 0; i < getChildCount(); i++)
            restoreSelection((Cell) getChildViewHolder(getChildAt(i)));
    }

    private void restoreSelection(Cell cell) {
        if (cell.part != null
                && parts.contains(cell.part)
                && restoredStart >= cell.part.offset
                && restoredEnd >= cell.part.offset
                && restoredStart <= cell.part.offset + cell.field.length()
                && restoredEnd <= cell.part.offset + cell.field.length()) {
            cell.field.setSelection(
                    restoredStart - cell.part.offset, restoredEnd - cell.part.offset);
            restoredStart = restoredEnd = -1;
        }
    }

    void scrollToTop() {
        pendingCaret = -1;
        stopScroll();
        ((LinearLayoutManager) getLayoutManager()).scrollToPositionWithOffset(0, 0);
    }

    void dispose() {
        source.removeTextChangedListener(watcher);
    }

    private final class Rows extends RecyclerView.Adapter<Cell> {
        public int getItemCount() {
            return parts.size();
        }

        public Cell onCreateViewHolder(ViewGroup parent, int type) {
            return new Cell();
        }

        public void onBindViewHolder(Cell cell, int position) {
            Part part = parts.get(position);
            cell.part = part;
            binding = true;
            try {
                if (!cell.field.getText().toString().equals(part.text))
                    cell.field.setText(part.text);
            } finally {
                binding = false;
            }
            cell.field.numbering(
                    part.line, part.startsLine, totalLines, position < parts.size() - 1);
            MessageFindBar.highlight(cell.field, part.offset, found, foundAt);
            restoreSelection(cell);
            if (pendingCaret >= part.offset && pendingCaret <= part.offset + part.text.length()) {
                int caret = pendingCaret - part.offset;
                pendingCaret = -1;
                cell.field.requestFocus();
                cell.field.setSelection(caret);
            }
        }
    }

    private final class Cell extends RecyclerView.ViewHolder {
        final NumberedMessageEditText field;
        Part part;

        Cell() {
            super(new NumberedMessageEditText(getContext()));
            field = (NumberedMessageEditText) itemView;
            field.setSaveEnabled(false);
            field.setSaveFromParentEnabled(false);
            field.setGravity(Gravity.TOP | Gravity.START);
            field.setInputType(
                    android.text.InputType.TYPE_CLASS_TEXT
                            | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                            | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            FontSizing.applyEditor(field);
            field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
            field.setHorizontallyScrolling(!new EditorPreferences(getContext()).wrap());
            ScreenWidgets.messageLineBreaks(field);
            field.setImeOptions(
                    android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
                            | android.view.inputmethod.EditorInfo.IME_FLAG_NO_FULLSCREEN);
            field.setBackground(null);
            field.setPadding(dp(12), 0, dp(12), 0);
            field.setLayoutParams(new RecyclerView.LayoutParams(-1, -2));
            field.setContentDescription(getContext().getString(R.string.message_editable_chunk));
            TrafficHighlighter.attach(field);
            field.setFilters(
                    new InputFilter[] {
                        (input, start, end, dest, dstart, dend) -> {
                            if (binding
                                    || part == null
                                    || dest.length() - dend + dstart + end - start <= CHUNK * 2)
                                return null;
                            Part target = part;
                            String replacement = input.subSequence(start, end).toString();
                            post(() -> replaceLarge(target, dstart, dend, replacement));
                            return dest.subSequence(dstart, dend);
                        }
                    });
            field.addTextChangedListener(
                    new TextWatcher() {
                        public void beforeTextChanged(
                                CharSequence s, int start, int count, int after) {}

                        public void onTextChanged(
                                CharSequence s, int start, int before, int count) {}

                        public void afterTextChanged(Editable value) {
                            edited(Cell.this);
                        }
                    });
            field.setOnFocusChangeListener((v, focus) -> focusChanged.run());
            field.jsonContext(
                    new NumberedMessageEditText.JsonContext() {
                        public CharSequence text() {
                            return source.getText();
                        }

                        public int offset() {
                            return part == null ? 0 : part.offset;
                        }

                        public void outside(JsonEditorInput.Edit edit) {
                            String expected = source.getText().toString();
                            post(
                                    () -> {
                                        if (part == null
                                                || !expected.contentEquals(source.getText()))
                                            return;
                                        pendingCaret = edit.caret();
                                        writingSource = true;
                                        try {
                                            source.getText()
                                                    .replace(edit.start(), edit.end(), edit.text());
                                        } finally {
                                            writingSource = false;
                                        }
                                        focusAt(Math.min(pendingCaret, source.length()));
                                    });
                        }
                    });
            field.boundaryInput(
                    new NumberedMessageEditText.BoundaryInput() {
                        public boolean key(int code) {
                            if (part == null
                                    || field.getSelectionStart() != field.getSelectionEnd())
                                return false;
                            int caret = field.getSelectionStart(), global = part.offset + caret;
                            if (code == android.view.KeyEvent.KEYCODE_DEL && caret == 0)
                                return delete(1, 0, true);
                            if (code == android.view.KeyEvent.KEYCODE_FORWARD_DEL
                                    && caret == field.length()) return delete(0, 1, true);
                            if (code == android.view.KeyEvent.KEYCODE_DPAD_LEFT
                                    && caret == 0
                                    && global > 0) {
                                focusAt(Character.offsetByCodePoints(source.getText(), global, -1));
                                return true;
                            }
                            if (code == android.view.KeyEvent.KEYCODE_DPAD_RIGHT
                                    && caret == field.length()
                                    && global < source.length()) {
                                focusAt(Character.offsetByCodePoints(source.getText(), global, 1));
                                return true;
                            }
                            return false;
                        }

                        public boolean delete(int before, int after, boolean codePoints) {
                            if (part == null
                                    || before < 0
                                    || after < 0
                                    || field.getSelectionStart() != field.getSelectionEnd())
                                return false;
                            int caret = field.getSelectionStart();
                            if (caret < 0) return false;
                            int
                                    localBefore =
                                            codePoints
                                                    ? Character.codePointCount(
                                                            field.getText(), 0, caret)
                                                    : caret,
                                    localAfter =
                                            codePoints
                                                    ? Character.codePointCount(
                                                            field.getText(), caret, field.length())
                                                    : field.length() - caret;
                            if (before <= localBefore && after <= localAfter) return false;
                            int global = part.offset + caret, start, end;
                            CharSequence text = source.getText();
                            if (codePoints) {
                                start =
                                        Character.offsetByCodePoints(
                                                text,
                                                global,
                                                -Math.min(
                                                        before,
                                                        Character.codePointCount(text, 0, global)));
                                end =
                                        Character.offsetByCodePoints(
                                                text,
                                                global,
                                                Math.min(
                                                        after,
                                                        Character.codePointCount(
                                                                text, global, text.length())));
                            } else {
                                start = (int) Math.max(0, (long) global - before);
                                end = (int) Math.min(text.length(), (long) global + after);
                            }
                            Part target = part;
                            int from = start - part.offset, to = end - part.offset;
                            post(() -> replaceLarge(target, from, to, ""));
                            return true;
                        }
                    });
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}

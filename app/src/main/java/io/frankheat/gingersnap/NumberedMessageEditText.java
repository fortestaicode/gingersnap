package io.frankheat.gingersnap;

import android.content.Context;
import android.graphics.Canvas;
import com.google.android.material.textfield.TextInputEditText;

/** Native editing, selection and IME behavior; gutter numbering follows actual newline offsets. */
final class NumberedMessageEditText extends TextInputEditText {
    interface BoundaryInput {
        boolean key(int code);

        boolean delete(int before, int after, boolean codePoints);
    }

    interface JsonContext {
        CharSequence text();

        int offset();

        void outside(JsonEditorInput.Edit edit);
    }

    private JsonContext jsonContext;

    void jsonContext(JsonContext value) {
        jsonContext = value;
    }

    private boolean jsonInput(String input, boolean backspace) {
        if (!new EditorPreferences(getContext()).json()
                || !isEnabled()
                || getKeyListener() == null
                || getSelectionStart() < 0) return false;
        var editable = getText();
        if (editable == null
                || android.view.inputmethod.BaseInputConnection.getComposingSpanStart(editable)
                        >= 0) return false;
        int offset = jsonContext == null ? 0 : jsonContext.offset();
        CharSequence document = jsonContext == null ? editable : jsonContext.text();
        int start = offset + getSelectionStart(), end = offset + getSelectionEnd();
        JsonEditorInput.Edit edit =
                backspace
                        ? JsonEditorInput.backspace(document, start, end)
                        : JsonEditorInput.type(
                                document,
                                start,
                                end,
                                input,
                                new EditorPreferences(getContext()).indent());
        if (edit == null) return false;
        if (edit.start() < offset
                || edit.end() > offset + length()
                || edit.caret() < offset
                || edit.caret()
                        > offset + length() + edit.text().length() - (edit.end() - edit.start())) {
            if (jsonContext == null) return false;
            jsonContext.outside(edit);
            return true;
        }
        beginBatchEdit();
        try {
            editable.replace(edit.start() - offset, edit.end() - offset, edit.text());
            setSelection(Math.max(0, Math.min(length(), edit.caret() - offset)));
        } finally {
            endBatchEdit();
        }
        return true;
    }

    private BoundaryInput boundaryInput;
    private boolean resizingChrome;
    private int chromeSelection, chromeSelectionEnd;

    void resizingChrome(boolean value) {
        resizingChrome = value;
        chromeSelection = getSelectionStart();
        chromeSelectionEnd = getSelectionEnd();
    }

    @Override
    public boolean bringPointIntoView(int offset) {
        return !resizingChrome && super.bringPointIntoView(offset);
    }

    @Override
    protected void onSelectionChanged(int start, int end) {
        if (start != chromeSelection || end != chromeSelectionEnd) resizingChrome = false;
        super.onSelectionChanged(start, end);
        if (start == end && pendingBottomBase >= 0 && gutter != null)
            post(this::applyPendingBottomPadding);
    }

    private int floatingInset, pendingBottomBase = -1, pendingBottomExtra;
    private boolean drawing;

    private void applyPendingBottomPadding() {
        if (pendingBottomBase >= 0 && !hasSelection())
            editorBottomPadding(pendingBottomBase, pendingBottomExtra);
    }

    // Keep native scrolling/caret clearance, while allowing text to draw behind floating actions.
    void editorBottomPadding(int base, int extra) {
        // Changing TextView padding destroys Android's selection action mode. IME/dock
        // resizing must wait until selection ends, rather than collapsing the user's range.
        if (hasSelection()) {
            pendingBottomBase = base;
            pendingBottomExtra = extra;
            return;
        }
        pendingBottomBase = -1;
        floatingInset = extra;
        int value = base + extra;
        if (getPaddingBottom() != value)
            super.setPadding(getPaddingLeft(), getPaddingTop(), getPaddingRight(), value);
        invalidate();
    }

    @Override
    public int getExtendedPaddingBottom() {
        return Math.max(0, super.getExtendedPaddingBottom() - (drawing ? floatingInset : 0));
    }

    void boundaryInput(BoundaryInput value) {
        boundaryInput = value;
    }

    @Override
    public boolean onKeyDown(int code, android.view.KeyEvent event) {
        resizingChrome = false;
        if (event.getRepeatCount() == 0
                && !event.isCtrlPressed()
                && !event.isAltPressed()
                && !event.isMetaPressed()) {
            if (code == android.view.KeyEvent.KEYCODE_DEL && jsonInput("", true)) return true;
            int character =
                    code == android.view.KeyEvent.KEYCODE_ENTER ? '\n' : event.getUnicodeChar();
            if (character > 0
                    && character < 128
                    && jsonInput(String.valueOf((char) character), false)) return true;
        }
        return boundaryInput != null && boundaryInput.key(code) || super.onKeyDown(code, event);
    }

    @Override
    public android.view.inputmethod.InputConnection onCreateInputConnection(
            android.view.inputmethod.EditorInfo info) {
        var base = super.onCreateInputConnection(info);
        if (base == null) return null;
        return new android.view.inputmethod.InputConnectionWrapper(base, false) {
            @Override
            public boolean commitText(CharSequence text, int newCursorPosition) {
                if (text != null && newCursorPosition == 1) {
                    if (text.length() == 1 && jsonInput(text.toString(), false)) return true;
                    // Some IMEs commit the composed word together with its punctuation. Reuse
                    // an existing closing quote without duplicating the word or touching pastes.
                    var editable = getText();
                    int
                            first =
                                    android.view.inputmethod.BaseInputConnection
                                            .getComposingSpanStart(editable),
                            last =
                                    android.view.inputmethod.BaseInputConnection
                                            .getComposingSpanEnd(editable);
                    if (new EditorPreferences(getContext()).json()
                            && isEnabled()
                            && getKeyListener() != null
                            && first >= 0
                            && last == getSelectionStart()
                            && last == getSelectionEnd()
                            && text.length() == last - first + 1
                            && text.subSequence(0, text.length() - 1)
                                    .toString()
                                    .contentEquals(editable.subSequence(first, last))) {
                        String punctuation =
                                text.subSequence(text.length() - 1, text.length()).toString();
                        int offset = jsonContext == null ? 0 : jsonContext.offset();
                        CharSequence document = jsonContext == null ? editable : jsonContext.text();
                        if (JsonEditorInput.type(
                                        document,
                                        offset + last,
                                        offset + last,
                                        punctuation,
                                        new EditorPreferences(getContext()).indent())
                                != null) {
                            super.finishComposingText();
                            if (jsonInput(punctuation, false)) return true;
                            return super.commitText(punctuation, 1);
                        }
                    }
                }
                return super.commitText(text, newCursorPosition);
            }

            @Override
            public boolean deleteSurroundingText(int before, int after) {
                return before == 1 && after == 0 && jsonInput("", true)
                        || boundaryInput != null && boundaryInput.delete(before, after, false)
                        || super.deleteSurroundingText(before, after);
            }

            @Override
            public boolean deleteSurroundingTextInCodePoints(int before, int after) {
                return before == 1 && after == 0 && jsonInput("", true)
                        || boundaryInput != null && boundaryInput.delete(before, after, true)
                        || super.deleteSurroundingTextInCodePoints(before, after);
            }
        };
    }

    private final MessageLineGutter gutter;
    private int contentLeft;

    NumberedMessageEditText(Context context) {
        super(context);
        FontSizing.applyEditor(this);
        contentLeft = getPaddingLeft();
        gutter = new MessageLineGutter(this);
        setTextDirection(TEXT_DIRECTION_LTR);
    }

    void numbering(int first, boolean startsLine, int total, boolean omitLastEmpty) {
        gutter.configure(true, first, startsLine, total, omitLastEmpty);
    }

    void omitLastEmptyNumber(boolean omit) {
        gutter.omitLastEmpty(omit);
    }

    void drawGutterBackground(Canvas canvas, int height) {
        gutter.drawBackground(canvas, 0, 0, height);
    }

    int numberForVisualLine(int line) {
        return gutter.numberForVisualLine(line);
    }

    @Override
    public void setPadding(int left, int top, int right, int bottom) {
        contentLeft = left;
        super.setPadding(left + (gutter == null ? 0 : gutter.width()), top, right, bottom);
    }

    @Override
    protected void onTextChanged(CharSequence text, int start, int before, int after) {
        resizingChrome = false;
        super.onTextChanged(text, start, before, after);
        if (gutter != null) gutter.update(text);
    }

    @Override
    protected void onMeasure(int width, int height) {
        int left = contentLeft + gutter.width();
        if (getPaddingLeft() != left)
            super.setPadding(left, getPaddingTop(), getPaddingRight(), getPaddingBottom());
        super.onMeasure(width, height);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        drawing = true;
        try {
            super.onDraw(canvas);
            gutter.draw(canvas);
        } finally {
            drawing = false;
        }
    }
}

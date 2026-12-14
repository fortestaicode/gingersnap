package io.frankheat.gingersnap;

import android.content.Context;
import android.graphics.Canvas;
import com.google.android.material.textview.MaterialTextView;

/** Native selectable message text with a separate logical-line gutter. */
final class NumberedMessageTextView extends MaterialTextView {
    private final MessageLineGutter gutter;
    private int contentLeft;

    NumberedMessageTextView(Context context) {
        super(context);
        FontSizing.applyEditor(this);
        contentLeft = getPaddingLeft();
        gutter = new MessageLineGutter(this);
        setTextDirection(TEXT_DIRECTION_LTR);
        setHorizontallyScrolling(!new EditorPreferences(context).wrap());
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        // RecyclerView can measure a row before it belongs to a Window. Android disables
        // selection handles in that state; rebind after attachment to refresh its controllers.
        if (isTextSelectable()) setTextKeepState(getText(), BufferType.SPANNABLE);
    }

    void numbering(
            boolean enabled, int first, boolean startsLine, int total, boolean omitLastEmpty) {
        gutter.configure(enabled, first, startsLine, total, omitLastEmpty);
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
        super.onDraw(canvas);
        gutter.draw(canvas);
    }
}

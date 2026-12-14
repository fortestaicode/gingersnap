package io.frankheat.gingersnap;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.text.Spanned;
import android.text.style.ReplacementSpan;
import android.widget.EditText;

/** Hide only the scheme visually; the editable URL and saved/navigation values stay intact. */
final class BrowserAddressPresentation {
    private BrowserAddressPresentation() {}

    static void update(EditText address, boolean editing) {
        var text = address.getText();
        var spans = text.getSpans(0, text.length(), SchemeSpan.class);
        String value = text.toString();
        int prefix =
                value.regionMatches(true, 0, "https://", 0, 8)
                        ? 8
                        : value.regionMatches(true, 0, "http://", 0, 7) ? 7 : 0;
        if (!editing
                && prefix > 0
                && spans.length == 1
                && text.getSpanStart(spans[0]) == 0
                && text.getSpanEnd(spans[0]) == prefix) return;
        for (var span : spans) text.removeSpan(span);
        if (!editing && prefix > 0)
            text.setSpan(new SchemeSpan(), 0, prefix, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    static final class SchemeSpan extends ReplacementSpan {
        @Override
        public int getSize(
                Paint paint, CharSequence text, int start, int end, Paint.FontMetricsInt fm) {
            return 0;
        }

        @Override
        public void draw(
                Canvas canvas,
                CharSequence text,
                int start,
                int end,
                float x,
                int top,
                int y,
                int bottom,
                Paint paint) {}
    }
}

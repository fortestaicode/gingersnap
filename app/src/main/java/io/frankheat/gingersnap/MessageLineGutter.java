package io.frankheat.gingersnap;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.text.Layout;
import android.widget.TextView;
import androidx.core.graphics.ColorUtils;
import com.google.android.material.color.MaterialColors;

/** Draws only visible logical line numbers; it never inserts characters or spans into the message. */
final class MessageLineGutter {
    private final TextView view;
    private final MessageLines lines = new MessageLines();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int foreground, background, divider;
    private boolean enabled = true, startsLine = true, omitLastEmpty;
    private int first = 1, total = 1;

    MessageLineGutter(TextView view) {
        this.view = view;
        enabled = new EditorPreferences(view.getContext()).numbers();
        paint.setTypeface(view.getTypeface());
        paint.setTextAlign(Paint.Align.RIGHT);
        foreground =
                MaterialColors.getColor(
                        view, com.google.android.material.R.attr.colorOnSurfaceVariant);
        boolean dark =
                (view.getResources().getConfiguration().uiMode
                                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                        == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        int surface =
                new AppSettings(view.getContext()).messageTheme() == AppSettings.MessageTheme.PLAIN
                        ? MaterialColors.getColor(
                                view, com.google.android.material.R.attr.colorSurface)
                        : new HttpTheme(dark).background;
        background = ColorUtils.blendARGB(surface, foreground, .055f);
        divider = ColorUtils.blendARGB(surface, foreground, .18f);
        update(view.getText());
    }

    void update(CharSequence text) {
        lines.update(text);
    }

    void configure(
            boolean enabled, int first, boolean startsLine, int total, boolean omitLastEmpty) {
        this.enabled = enabled && new EditorPreferences(view.getContext()).numbers();
        this.first = first;
        this.startsLine = startsLine;
        this.total = total;
        this.omitLastEmpty = omitLastEmpty;
        view.requestLayout();
        view.invalidate();
    }

    void omitLastEmpty(boolean omit) {
        omitLastEmpty = omit;
        view.invalidate();
    }

    int width() {
        if (!enabled) return 0;
        paint.setTypeface(view.getTypeface());
        paint.setTextSize(view.getTextSize());
        int last = Math.max(total, first + lines.count() - 1);
        return Math.max(
                dp(28), (int) Math.ceil(paint.measureText(Integer.toString(last))) + dp(12));
    }

    int numberForVisualLine(int visualLine) {
        Layout layout = view.getLayout();
        if (!enabled || layout == null) return 0;
        int offset = layout.getLineStart(visualLine);
        int local = lines.numberAtStart(offset);
        if (local == 0
                || offset == 0 && !startsLine
                || omitLastEmpty && offset == lines.length() && offset > 0) return 0;
        return first + local - 1;
    }

    void drawBackground(Canvas canvas, int x, int y, int height) {
        if (!enabled) return;
        int width = width();
        paint.setColor(background);
        canvas.drawRect(x, y, x + width, y + height, paint);
        paint.setColor(divider);
        canvas.drawRect(x + width - dp(1), y, x + width, y + height, paint);
    }

    void draw(Canvas canvas) {
        Layout layout = view.getLayout();
        if (!enabled || layout == null) return;
        int width = width(), x = view.getScrollX(), y = view.getScrollY();
        int save = canvas.save();
        canvas.clipRect(x, y, x + width, y + view.getHeight());
        drawBackground(canvas, x, y, view.getHeight());
        paint.setColor(foreground);
        paint.setTypeface(view.getTypeface());
        paint.setTextSize(view.getTextSize());
        int origin = view.getTotalPaddingTop();
        int top = Math.max(0, y - origin),
                bottom =
                        Math.min(
                                layout.getHeight(),
                                y + view.getHeight() - view.getTotalPaddingBottom() - origin);
        if (bottom >= top) {
            int firstVisible = layout.getLineForVertical(top),
                    lastVisible = layout.getLineForVertical(bottom);
            for (int row = firstVisible; row <= lastVisible; row++) {
                int number = numberForVisualLine(row);
                if (number > 0)
                    canvas.drawText(
                            Integer.toString(number),
                            x + width - dp(6),
                            origin + layout.getLineBaseline(row),
                            paint);
            }
        }
        canvas.restoreToCount(save);
    }

    private int dp(int value) {
        return Math.round(value * view.getResources().getDisplayMetrics().density);
    }
}

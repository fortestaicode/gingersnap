package io.frankheat.gingersnap;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import android.view.*;
import androidx.appcompat.content.res.AppCompatResources;
import androidx.dynamicanimation.animation.*;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.motion.MotionUtils;
import java.util.*;
import java.util.function.Consumer;
import static io.frankheat.gingersnap.ToolLayout.Tool;

/** Continuous touch shortcut; keyboard and accessibility use the ordinary native menu. */
@android.annotation.SuppressLint("ViewConstructor")
final class QuickToolsListView extends View {
    private final View anchor;
    private final boolean rail;
    private final List<Tool> tools;
    private final Tool current;
    private final Consumer<Tool> completed;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final android.text.TextPaint text = new android.text.TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Map<Tool, Drawable> icons = new EnumMap<>(Tool.class);
    private final SpringAnimation reveal, selection;
    private final int surface, selectedSurface, ink, selectedInk;
    private float progress, selectionY;
    private boolean closed, hasSelection;
    private int selected = -1;
    private QuickToolsListGeometry geometry;
    private final RectF panel = new RectF();
    private final Path clip = new Path();
    private final List<String> labels = new ArrayList<>();
    private float baselineOffset;

    QuickToolsListView(
            Context context,
            View anchor,
            boolean rail,
            List<Tool> tools,
            Tool current,
            Consumer<Tool> completed) {
        super(context);
        setId(R.id.tools_quick_list);
        this.anchor = anchor;
        this.rail = rail;
        this.tools = List.copyOf(tools);
        this.current = current;
        this.completed = completed;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        surface = color(com.google.android.material.R.attr.colorSurfaceContainerHigh);
        selectedSurface = color(com.google.android.material.R.attr.colorPrimaryContainer);
        ink = color(com.google.android.material.R.attr.colorOnSurfaceVariant);
        selectedInk = color(com.google.android.material.R.attr.colorOnPrimaryContainer);
        text.setTextSize(14 * getResources().getDisplayMetrics().scaledDensity);
        text.setTypeface(
                android.graphics.Typeface.create(
                        AppFonts.load(context, new AppSettings(context).uiFont().resource),
                        android.graphics.Typeface.NORMAL));
        for (Tool tool : tools) {
            int resource =
                    switch (tool) {
                        case HISTORY -> R.drawable.ic_history;
                        case INTERCEPT -> R.drawable.ic_pause;
                        case REPEATER -> R.drawable.ic_send;
                        case INTRUDER -> R.drawable.ic_target;
                        case SITEMAP -> R.drawable.ic_folder;
                        case RULES -> R.drawable.ic_filter;
                        case NOTES -> R.drawable.ic_document;
                    };
            icons.put(tool, AppCompatResources.getDrawable(context, resource).mutate());
        }
        reveal = spring();
        reveal.addUpdateListener(
                (a, value, velocity) -> {
                    progress = Math.max(0, Math.min(1.1f, value));
                    setAlpha(Math.min(1, progress));
                    invalidate();
                });
        selection = spring();
        selection.addUpdateListener(
                (a, value, velocity) -> {
                    selectionY = value;
                    invalidate();
                });
    }

    private SpringAnimation spring() {
        var animation = new SpringAnimation(new FloatValueHolder());
        animation.setSpring(
                MotionUtils.resolveThemeSpringForce(
                        getContext(),
                        com.google.android.material.R.attr.motionSpringFastSpatial,
                        R.style.GingersnapSpringFastSpatial));
        animation.setMinimumVisibleChange(.005f);
        return animation;
    }

    void open() {
        if (ValueAnimator.areAnimatorsEnabled()) {
            setAlpha(0);
            reveal.setStartValue(0).setStartVelocity(0).animateToFinalPosition(1);
        } else {
            progress = 1;
            setAlpha(1);
            invalidate();
        }
    }

    boolean rail() {
        return rail;
    }

    int selectedIndex() {
        return selected;
    }

    List<Tool> tools() {
        return tools;
    }

    PointF target(Tool tool) {
        int index = tools.indexOf(tool);
        return geometry == null || index < 0
                ? null
                : new PointF(geometry.centerX(), geometry.centerY(index));
    }

    private float pointerX, pointerY, scrollSpeed;
    private long scrollTime;
    private boolean scrolling;
    private final Runnable scrollFrame =
            new Runnable() {
                public void run() {
                    if (closed || geometry == null || scrollSpeed == 0) {
                        scrolling = false;
                        return;
                    }
                    long now = android.os.SystemClock.uptimeMillis();
                    float elapsed = scrollTime == 0 ? 16 : Math.min(32, now - scrollTime);
                    scrollTime = now;
                    if (!geometry.scrollBy(scrollSpeed * elapsed / 1000f)) {
                        scrolling = false;
                        return;
                    }
                    updateSelection(pointerX, pointerY, false);
                    invalidate();
                    postOnAnimation(this);
                }
            };

    private void updateSelection(float x, float y, boolean animate) {
        int next = geometry.pick(x, y, dp(16));
        if (animate
                && next >= 0
                && selected >= 0
                && next != selected
                && geometry.retains(selected, x, y, dp(3))) next = selected;
        if (next != selected) {
            selected = next;
            if (next >= 0) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
        if (next < 0) {
            selection.cancel();
            hasSelection = false;
        } else {
            float target = geometry.centerY(next);
            if (!animate || !hasSelection || !ValueAnimator.areAnimatorsEnabled()) {
                selection.cancel();
                selectionY = target;
            } else if (selectionY != target) {
                if (!selection.isRunning()) selection.setStartValue(selectionY);
                selection.animateToFinalPosition(target);
            }
            hasSelection = true;
        }
        invalidate();
    }

    private void updateScrolling() {
        float edge = Math.min(dp(40), Math.max(0, (geometry.height - 2 * geometry.padding) / 3)),
                top = geometry.top + geometry.padding,
                bottom = geometry.top + geometry.height - geometry.padding;
        scrollSpeed = 0;
        if (edge > 0 && geometry.pick(pointerX, pointerY, dp(16)) >= 0) {
            if (pointerY < top + edge) scrollSpeed = -dp(240) * (top + edge - pointerY) / edge;
            else if (pointerY > bottom - edge)
                scrollSpeed = dp(240) * (pointerY - bottom + edge) / edge;
        }
        if (scrollSpeed != 0 && !scrolling) {
            scrolling = true;
            scrollTime = 0;
            postOnAnimation(scrollFrame);
        } else if (scrollSpeed == 0) {
            removeCallbacks(scrollFrame);
            scrolling = false;
        }
    }

    void dismiss() {
        finish(null);
    }

    private void finish(Tool tool) {
        if (closed) return;
        closed = true;
        removeCallbacks(scrollFrame);
        reveal.cancel();
        selection.cancel();
        if (getParent() instanceof ViewGroup parent) parent.removeView(this);
        completed.accept(tool);
    }

    void gesture(MotionEvent event) {
        if (closed) return;
        if (event.getPointerCount() != 1
                || event.getActionMasked() == MotionEvent.ACTION_CANCEL
                || event.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN) {
            dismiss();
            return;
        }
        if (geometry == null || geometry.height < geometry.padding * 2 + dp(44)) {
            if (event.getActionMasked() == MotionEvent.ACTION_UP) dismiss();
            return;
        }
        int[] location = new int[2];
        getLocationOnScreen(location);
        float x = event.getRawX() - location[0], y = event.getRawY() - location[1];
        pointerX = x;
        pointerY = y;
        updateSelection(x, y, true);
        if (event.getActionMasked() == MotionEvent.ACTION_UP) {
            finish(selected < 0 ? null : tools.get(selected));
            return;
        }
        updateScrolling();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (oldw != 0 && (w != oldw || h != oldh)) {
            post(this::dismiss);
            return;
        }
        Rect visible = new Rect(), button = new Rect();
        getWindowVisibleDisplayFrame(visible);
        int[] location = new int[2];
        getLocationOnScreen(location);
        if (!anchor.getLocalVisibleRect(button)) {
            post(this::dismiss);
            return;
        }
        int[] anchorLocation = new int[2];
        anchor.getLocationOnScreen(anchorLocation);
        Paint.FontMetrics metrics = text.getFontMetrics();
        baselineOffset = -(metrics.ascent + metrics.descent) / 2;
        float row = Math.max(dp(56), metrics.bottom - metrics.top + dp(24));
        geometry =
                new QuickToolsListGeometry(
                        w,
                        Math.max(0, visible.top - location[1]),
                        Math.min(h, visible.bottom - location[1]),
                        button.exactCenterX() + anchorLocation[0] - location[0],
                        button.exactCenterY() + anchorLocation[1] - location[1],
                        rail,
                        tools.size(),
                        getResources().getDisplayMetrics().density,
                        row);
        panel.set(
                geometry.left,
                geometry.top,
                geometry.left + geometry.width,
                geometry.top + geometry.height);
        clip.rewind();
        clip.addRoundRect(panel, dp(28), dp(28), Path.Direction.CW);
        labels.clear();
        for (Tool tool : tools) {
            labels.add(
                    TextUtils.ellipsize(
                                    getContext().getString(tool.label),
                                    text,
                                    geometry.width - dp(84),
                                    TextUtils.TruncateAt.END)
                            .toString());
        }
        if (geometry.height < geometry.padding * 2 + dp(44)) post(this::dismiss);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (geometry == null || geometry.height < geometry.padding * 2 + dp(44) || tools.isEmpty())
            return;
        canvas.drawColor(Color.argb(Math.round(24 * Math.min(1, progress)), 0, 0, 0));
        canvas.save();
        canvas.translate(0, dp(8) * (1 - progress));
        // A single surface and a sliding selection keep the list visually quiet.
        fill.setColor(surface);
        canvas.drawRoundRect(panel, dp(28), dp(28), fill);
        canvas.save();
        canvas.clipPath(clip);
        canvas.clipRect(
                panel.left,
                panel.top + geometry.padding,
                panel.right,
                panel.bottom - geometry.padding);
        if (hasSelection) {
            fill.setColor(selectedSurface);
            canvas.drawRoundRect(
                    panel.left + dp(8),
                    selectionY - geometry.row / 2 + dp(2),
                    panel.right - dp(8),
                    selectionY + geometry.row / 2 - dp(2),
                    dp(24),
                    dp(24),
                    fill);
        }
        for (int i = 0; i < tools.size(); i++) {
            float y = geometry.centerY(i), x = panel.left + dp(28);
            int color = i == selected ? selectedInk : ink;
            Drawable icon = icons.get(tools.get(i));
            icon.setTint(color);
            icon.setBounds(
                    Math.round(x - dp(12)),
                    Math.round(y - dp(12)),
                    Math.round(x + dp(12)),
                    Math.round(y + dp(12)));
            icon.draw(canvas);
            text.setColor(color);
            float labelX = panel.left + dp(52);
            canvas.drawText(labels.get(i), labelX, y + baselineOffset, text);
            if (tools.get(i) == current) {
                fill.setColor(color);
                canvas.drawCircle(panel.right - dp(22), y, dp(2.5f), fill);
            }
        }
        canvas.restore();
        if (geometry.maxScroll() > 0) {
            float viewport = geometry.height - 2 * geometry.padding,
                    thumb = Math.max(dp(24), viewport * viewport / (tools.size() * geometry.row)),
                    y =
                            panel.top
                                    + geometry.padding
                                    + (viewport - thumb)
                                            * geometry.scrollOffset()
                                            / geometry.maxScroll();
            fill.setColor(ink);
            fill.setAlpha(100);
            canvas.drawRoundRect(
                    panel.right - dp(5), y, panel.right - dp(3), y + thumb, dp(1), dp(1), fill);
            fill.setAlpha(255);
        }
        canvas.restore();
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(scrollFrame);
        reveal.cancel();
        selection.cancel();
        super.onDetachedFromWindow();
    }

    private int color(int attribute) {
        return MaterialColors.getColor(this, attribute);
    }

    private float dp(float value) {
        return value * getResources().getDisplayMetrics().density;
    }
}

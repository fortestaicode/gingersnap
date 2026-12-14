package io.frankheat.gingersnap;

import android.content.Context;
import android.view.*;
import android.widget.FrameLayout;

/** Clips a full-size bar while progressively returning its occupied height to the content. */
@android.annotation.SuppressLint("ViewConstructor")
final class ScrollChromeBar extends FrameLayout {
    private final boolean top;
    private float hidden;
    private int fullHeight;

    ScrollChromeBar(Context context, View bar, boolean top, LayoutParams params) {
        super(context);
        this.top = top;
        setClipChildren(true);
        setClipToPadding(true);
        addView(bar, params);
    }

    int fullHeight() {
        return fullHeight;
    }

    float hidden() {
        return hidden;
    }

    void hidden(float value) {
        value = Math.max(0, Math.min(1, value));
        if (Math.abs(hidden - value) < .0001f) return;
        hidden = value;
        setImportantForAccessibility(
                hidden == 1
                        ? IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                        : IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        setDescendantFocusability(hidden == 1 ? FOCUS_BLOCK_DESCENDANTS : FOCUS_AFTER_DESCENDANTS);
        requestLayout();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        View child = getChildAt(0);
        int width = MeasureSpec.getSize(widthSpec);
        if (child.getVisibility() == GONE) {
            fullHeight = 0;
            setMeasuredDimension(width, 0);
            return;
        }
        var params = (LayoutParams) child.getLayoutParams();
        int availableWidth = Math.max(0, width - params.leftMargin - params.rightMargin),
                availableHeight =
                        Math.max(
                                0,
                                MeasureSpec.getSize(heightSpec)
                                        - params.topMargin
                                        - params.bottomMargin);
        child.measure(
                MeasureSpec.makeMeasureSpec(availableWidth, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(
                        params.height >= 0 ? params.height : availableHeight,
                        params.height >= 0 ? MeasureSpec.EXACTLY : MeasureSpec.AT_MOST));
        fullHeight = child.getMeasuredHeight() + params.topMargin + params.bottomMargin;
        setMeasuredDimension(width, Math.round(fullHeight * (1 - hidden)));
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        View child = getChildAt(0);
        if (child.getVisibility() == GONE) return;
        var params = (LayoutParams) child.getLayoutParams();
        int y = params.topMargin - (this.top ? Math.round(fullHeight * hidden) : 0);
        child.layout(
                params.leftMargin,
                y,
                params.leftMargin + child.getMeasuredWidth(),
                y + child.getMeasuredHeight());
    }
}

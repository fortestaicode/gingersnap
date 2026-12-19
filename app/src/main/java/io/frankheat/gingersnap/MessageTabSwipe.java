package io.frankheat.gingersnap;

import android.animation.ValueAnimator;
import android.view.*;
import android.widget.TextView;
import androidx.dynamicanimation.animation.*;
import com.google.android.material.motion.MotionUtils;
import com.google.android.material.tabs.TabLayout;

/** One gesture and indicator animation for the tabs and the visible message. */
final class MessageTabSwipe {
    private final TabLayout tabs;
    private final int slop;
    private float x, y, progress, distance;
    private int start, target;
    private boolean dragging, blocked;
    private final SpringAnimation spring;

    MessageTabSwipe(TabLayout tabs) {
        var context = tabs.getContext();
        this.tabs = tabs;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        spring = new SpringAnimation(new FloatValueHolder());
        spring.setSpring(
                MotionUtils.resolveThemeSpringForce(
                        context,
                        com.google.android.material.R.attr.motionSpringFastSpatial,
                        R.style.GingersnapSpringFastSpatial));
        spring.setMinimumVisibleChange(.005f);
        spring.addUpdateListener((a, value, velocity) -> drawProgress(value));
        spring.addEndListener(
                (a, cancelled, value, velocity) -> {
                    if (!cancelled) finish();
                });
    }

    private void drawProgress(float value) {
        progress = Math.max(0, Math.min(1, value));
        tabs.setScrollPosition(0, start == 0 ? progress : 1 - progress, false, true);
    }

    private void finish() {
        if (tabs.getSelectedTabPosition() != target) tabs.selectTab(tabs.getTabAt(target), false);
        tabs.setScrollPosition(target, 0, true, true);
    }

    // Decide once at touch-down. Reaching the end of a long line must not turn
    // an ongoing text scroll into a tab change.
    private static boolean reserved(View view, float x, float y) {
        if (view.canScrollHorizontally(-1)
                || view.canScrollHorizontally(1)
                || view instanceof TextView text && text.hasSelection()) return true;
        if (view instanceof ViewGroup group) {
            for (int i = group.getChildCount() - 1; i >= 0; i--) {
                View child = group.getChildAt(i);
                float cx = x + group.getScrollX() - child.getX();
                float cy = y + group.getScrollY() - child.getY();
                if (child.getVisibility() == View.VISIBLE
                        && cx >= 0
                        && cy >= 0
                        && cx < child.getWidth()
                        && cy < child.getHeight()) return reserved(child, cx, cy);
            }
        }
        return false;
    }

    boolean intercept(MotionEvent event, View bar, View pane) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            if (spring.isRunning()) {
                spring.cancel();
                finish();
            }
            x = event.getX();
            y = event.getY();
            start = tabs.getSelectedTabPosition();
            dragging = false;
            progress = 0;
            boolean toolbar = y < bar.getBottom();
            float left = bar.getX() + tabs.getX();
            blocked =
                    toolbar
                            ? x < left || x >= left + tabs.getWidth()
                            : reserved(pane, x - pane.getX(), y - pane.getY());
            distance = (toolbar ? tabs : pane).getWidth() / 2f;
        }
        return tryDrag(event);
    }

    private boolean tryDrag(MotionEvent event) {
        if (event.getPointerCount() > 1
                || event.getEventTime() - event.getDownTime()
                        >= ViewConfiguration.getLongPressTimeout()) blocked = true;
        if (event.getActionMasked() != MotionEvent.ACTION_MOVE || blocked) return false;
        float dx = event.getX() - x, dy = event.getY() - y;
        if (Math.max(Math.abs(dx), Math.abs(dy)) <= slop) return false;
        blocked = Math.abs(dx) <= 1.5f * Math.abs(dy) || !toward(dx);
        if (!blocked) {
            dragging = true;
            tabs.getParent().requestDisallowInterceptTouchEvent(true);
            drawProgress(Math.abs(dx) / Math.max(1, distance));
        }
        return dragging;
    }

    private boolean toward(float dx) {
        return (start == 0) != (tabs.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL)
                ? dx < 0
                : dx > 0;
    }

    boolean touch(MotionEvent event) {
        if (!dragging) {
            tryDrag(event);
            return !blocked;
        }
        float dx = event.getX() - x;
        if (event.getActionMasked() == MotionEvent.ACTION_MOVE && event.getPointerCount() == 1) {
            drawProgress(toward(dx) ? Math.abs(dx) / Math.max(1, distance) : 0);
            return true;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_UP
                || event.getActionMasked() == MotionEvent.ACTION_CANCEL
                || event.getPointerCount() > 1) {
            boolean commit =
                    event.getActionMasked() == MotionEvent.ACTION_UP
                            && toward(dx)
                            && Math.abs(dx) >= 48 * tabs.getResources().getDisplayMetrics().density;
            blocked = true;
            target = commit ? 1 - start : start;
            dragging = false;
            if (!ValueAnimator.areAnimatorsEnabled()) {
                finish();
                return true;
            }
            spring.setStartValue(progress)
                    .setStartVelocity(0)
                    .animateToFinalPosition(commit ? 1 : 0);
            return true;
        }
        return true;
    }

    void cancel() {
        spring.cancel();
        dragging = false;
        blocked = true;
        tabs.setScrollPosition(tabs.getSelectedTabPosition(), 0, true, true);
    }
}

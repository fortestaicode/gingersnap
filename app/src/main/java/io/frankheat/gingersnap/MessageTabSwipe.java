package io.frankheat.gingersnap;

import android.animation.ValueAnimator;
import android.content.Context;
import android.view.*;
import android.widget.FrameLayout;
import androidx.dynamicanimation.animation.*;
import com.google.android.material.motion.MotionUtils;
import com.google.android.material.tabs.TabLayout;

/** Horizontal gestures belong to the selector only; message selection and editing stay native. */
@android.annotation.SuppressLint("ViewConstructor")
final class MessageTabSwipe extends FrameLayout {
    private final TabLayout tabs;
    private final int slop;
    private float x, y, progress;
    private int start, target;
    private boolean dragging, blocked;
    private final SpringAnimation spring;

    MessageTabSwipe(Context context, TabLayout tabs) {
        super(context);
        this.tabs = tabs;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        addView(tabs, new LayoutParams(-1, -1));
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

    @Override
    public boolean onInterceptTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            if (spring.isRunning()) {
                spring.cancel();
                finish();
            }
            x = event.getX();
            y = event.getY();
            start = tabs.getSelectedTabPosition();
            dragging = blocked = false;
            progress = 0;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_MOVE && !blocked) {
            float dx = event.getX() - x, dy = event.getY() - y;
            if (Math.abs(dy) > slop && Math.abs(dy) >= Math.abs(dx)) {
                blocked = true;
                return false;
            }
            if (Math.abs(dx) > slop && Math.abs(dx) > 1.5f * Math.abs(dy)) {
                dragging = true;
                getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            }
        }
        return dragging;
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        float dx = event.getX() - x;
        boolean toward = start == 0 ? dx < 0 : dx > 0;
        if (event.getActionMasked() == MotionEvent.ACTION_MOVE) {
            drawProgress(toward ? Math.abs(dx) / Math.max(1, getWidth() / 2f) : 0);
            return true;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_UP
                || event.getActionMasked() == MotionEvent.ACTION_CANCEL
                || event.getPointerCount() > 1) {
            boolean commit =
                    event.getActionMasked() == MotionEvent.ACTION_UP
                            && toward
                            && Math.abs(dx) >= 48 * getResources().getDisplayMetrics().density;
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

    @Override
    protected void onDetachedFromWindow() {
        spring.cancel();
        super.onDetachedFromWindow();
    }
}

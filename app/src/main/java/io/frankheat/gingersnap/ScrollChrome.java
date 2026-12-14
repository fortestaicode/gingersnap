package io.frankheat.gingersnap;

import android.animation.ValueAnimator;
import android.graphics.Rect;
import android.view.*;
import android.view.accessibility.AccessibilityManager;
import androidx.core.view.*;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.motion.MotionUtils;
import java.util.function.Supplier;

/** Observes vertical reading gestures without intercepting the editor's native touch handling. */
final class ScrollChrome {
    private final View root;
    private final ScrollChromeBar top, bottom;
    private final Supplier<View> scope;
    private final ScrollChromeState state = new ScrollChromeState();
    private final int slop;
    private final ValueAnimator settle = new ValueAnimator();
    private View target, activeScope;
    private RecyclerView recycler;
    private boolean vertical, blocked, dragging, flinging;
    private float downX, downY, lastY, direction, pending;
    private long downTime;
    private int rootWidth;
    private android.view.ViewTreeObserver.OnPreDrawListener restore;
    private NumberedMessageEditText guarded;
    private int scrollX, scrollY, guardedLength, guardedSelection, guardedSelectionEnd;
    private CharSequence guardedText;
    private final RecyclerView.OnScrollListener listener =
            new RecyclerView.OnScrollListener() {
                @Override
                public void onScrolled(RecyclerView view, int dx, int dy) {
                    if (flinging
                            && !dragging
                            && dy != 0
                            && Math.signum(dy) == Math.signum(direction)
                            && enabled()) move(dy);
                }

                @Override
                public void onScrollStateChanged(RecyclerView view, int status) {
                    if (status == RecyclerView.SCROLL_STATE_IDLE && flinging) {
                        flinging = false;
                        finish();
                    }
                }
            };

    ScrollChrome(View root, ScrollChromeBar top, ScrollChromeBar bottom, Supplier<View> scope) {
        this.root = root;
        this.top = top;
        this.bottom = bottom;
        this.scope = scope;
        slop = ViewConfiguration.get(root.getContext()).getScaledTouchSlop();
        settle.setInterpolator(new android.view.animation.PathInterpolator(.4f, 0, .2f, 1));
        settle.setDuration(
                MotionUtils.resolveThemeDuration(
                        root.getContext(),
                        com.google.android.material.R.attr.motionDurationShort3,
                        200));
        settle.addUpdateListener(animation -> apply((float) animation.getAnimatedValue()));
    }

    private boolean enabled() {
        var area = scope.get();
        var accessibility =
                (AccessibilityManager)
                        root.getContext()
                                .getSystemService(android.content.Context.ACCESSIBILITY_SERVICE);
        return area != null && area.isShown() && !accessibility.isTouchExplorationEnabled();
    }

    private boolean keyboardVisible() {
        var insets = ViewCompat.getRootWindowInsets(root);
        return insets != null && insets.isVisible(WindowInsetsCompat.Type.ime());
    }

    // IME resizing changes viewport height, not the user's chosen chrome visibility.
    void sync() {
        View next = scope.get();
        boolean changed = activeScope != next || rootWidth != root.getWidth();
        activeScope = next;
        rootWidth = root.getWidth();
        if (changed || !enabled() || target != null && !target.isShown()) reset();
        else if (keyboardVisible()) pause();
    }

    private void pause() {
        settle.cancel();
        detach();
        clearGuard();
    }

    void reset() {
        settle.cancel();
        detach();
        clearGuard();
        if (state.hidden() != 0) apply(0);
    }

    private final Runnable wheelFinish = this::finish;

    private void detach() {
        root.removeCallbacks(wheelFinish);
        if (target instanceof NumberedMessageEditText field) field.resizingChrome(false);
        if (recycler != null) recycler.removeOnScrollListener(listener);
        recycler = null;
        target = null;
        dragging = vertical = flinging = false;
        pending = 0;
    }

    void beforeTouch(MotionEvent event) {
        pending = 0;
        if (!enabled()) {
            reset();
            return;
        }
        if (keyboardVisible()) {
            pause();
            return;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            settle.cancel();
            detach();
            clearGuard();
            blocked = false;
            View area = scope.get();
            target = hit(area, event.getRawX(), event.getRawY());
            if (target == null) return;
            dragging = true;
            downX = event.getRawX();
            downY = lastY = event.getRawY();
            downTime = event.getEventTime();
            direction = 0;
            if (target instanceof RecyclerView list) {
                recycler = list;
                list.addOnScrollListener(listener);
            }
            return;
        }
        if (target == null) return;
        if (event.getPointerCount() > 1 || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
            reset();
            return;
        }
        if (event.getActionMasked() != MotionEvent.ACTION_MOVE) return;
        float dx = event.getRawX() - downX, dy = event.getRawY() - downY;
        if (!vertical && !blocked) {
            if (event.getEventTime() - downTime >= ViewConfiguration.getLongPressTimeout())
                blocked = true;
            else if (Math.abs(dx) > slop && Math.abs(dx) >= Math.abs(dy)) blocked = true;
            else if (Math.abs(dy) > slop && Math.abs(dy) > Math.abs(dx) * 1.2f) vertical = true;
        }
        float delta = lastY - event.getRawY();
        lastY = event.getRawY();
        if (vertical && !blocked) {
            direction = delta == 0 ? direction : delta;
            if (delta < 0 || target.canScrollVertically(1) || target.canScrollVertically(-1))
                pending = delta;
        }
    }

    void afterTouch(MotionEvent event) {
        if (pending != 0) {
            float delta = pending;
            pending = 0;
            move(delta);
        }
        if (event.getActionMasked() == MotionEvent.ACTION_UP && target != null) {
            dragging = false;
            if (vertical && !blocked) {
                flinging =
                        recycler != null
                                && recycler.getScrollState() == RecyclerView.SCROLL_STATE_SETTLING;
                if (!flinging) finish();
            } else detach();
        }
    }

    boolean genericMotion(MotionEvent event) {
        if (event.getActionMasked() != MotionEvent.ACTION_SCROLL || !enabled() || keyboardVisible())
            return false;
        float axis = event.getAxisValue(MotionEvent.AXIS_VSCROLL);
        if (axis == 0) return false;
        View next = hit(scope.get(), event.getRawX(), event.getRawY());
        if (next == null
                || !next.canScrollVertically(1)
                        && !next.canScrollVertically(-1)
                        && !(axis > 0 && state.hidden() > 0)) return false;
        settle.cancel();
        detach();
        clearGuard();
        target = next;
        vertical = true;
        blocked = false;
        direction = -axis;
        float delta =
                -axis
                        * ViewConfigurationCompat.getScaledVerticalScrollFactor(
                                ViewConfiguration.get(root.getContext()), root.getContext());
        if (delta < 0 || target.canScrollVertically(1) || target.canScrollVertically(-1))
            move(delta);
        root.postDelayed(wheelFinish, 150);
        return true;
    }

    private void move(float delta) {
        if (!enabled() || keyboardVisible()) return;
        float travel = Math.max(dp(64), Math.max(top.fullHeight(), bottom.fullHeight()));
        float previous = state.hidden();
        state.scroll(delta, travel);
        if (previous != state.hidden()) apply(state.hidden());
    }

    private void finish() {
        if (blocked || !vertical) return;
        float end = direction < 0 ? 0 : state.hidden() > 0 ? 1 : 0;
        if (state.hidden() == end) return;
        settle.cancel();
        if (!ValueAnimator.areAnimatorsEnabled()) {
            apply(end);
            return;
        }
        settle.setFloatValues(state.hidden(), end);
        settle.start();
    }

    private void apply(float value) {
        if (top.hidden() != value || bottom.hidden() != value) guardViewport();
        state.hidden(value);
        top.hidden(state.hidden());
        bottom.hidden(state.hidden());
    }

    private void guardViewport() {
        if (!(target instanceof NumberedMessageEditText field)
                || !field.isShown()
                || restore != null) return;
        guarded = field;
        scrollX = field.getScrollX();
        scrollY = field.getScrollY();
        guardedText = field.getText();
        guardedLength = field.length();
        guardedSelection = field.getSelectionStart();
        guardedSelectionEnd = field.getSelectionEnd();
        field.resizingChrome(true);
        restore =
                () -> {
                    NumberedMessageEditText view = guarded;
                    boolean valid =
                            view != null
                                    && view.isShown()
                                    && view.getText() == guardedText
                                    && view.length() == guardedLength
                                    && view.getSelectionStart() == guardedSelection
                                    && view.getSelectionEnd() == guardedSelectionEnd;
                    clearGuard();
                    if (valid) {
                        int max =
                                view.getLayout() == null
                                        ? scrollY
                                        : Math.max(
                                                0,
                                                view.getLayout().getHeight()
                                                        + view.getTotalPaddingTop()
                                                        + view.getTotalPaddingBottom()
                                                        - view.getHeight());
                        view.scrollTo(scrollX, Math.min(scrollY, max));
                    }
                    return true;
                };
        root.getViewTreeObserver().addOnPreDrawListener(restore);
    }

    private void clearGuard() {
        if (restore != null && root.getViewTreeObserver().isAlive())
            root.getViewTreeObserver().removeOnPreDrawListener(restore);
        restore = null;
        guarded = null;
        guardedText = null;
    }

    private View hit(View area, float x, float y) {
        View view = deepestHit(area, x, y), fallback = null;
        while (view != null) {
            if (view instanceof RecyclerView list
                    && list.getLayoutManager() != null
                    && list.getLayoutManager().canScrollVertically()) return view;
            if (view instanceof NumberedMessageEditText) {
                if (view.canScrollVertically(1) || view.canScrollVertically(-1)) return view;
                if (view.getId() == R.id.repeater_raw
                        || view.getId() == R.id.intercept_raw
                        || view.getId() == R.id.intruder_raw) fallback = view;
            }
            if (view == area) break;
            view = view.getParent() instanceof View parent ? parent : null;
        }
        return fallback;
    }

    private View deepestHit(View view, float x, float y) {
        if (view == null || !view.isShown()) return null;
        Rect rect = new Rect();
        if (!view.getGlobalVisibleRect(rect) || !rect.contains((int) x, (int) y)) return null;
        if (view instanceof ViewGroup group)
            for (int i = group.getChildCount() - 1; i >= 0; i--) {
                View found = deepestHit(group.getChildAt(i), x, y);
                if (found != null) return found;
            }
        return view;
    }

    void dispose() {
        settle.cancel();
        detach();
        clearGuard();
    }

    private int dp(int value) {
        return Math.round(value * root.getResources().getDisplayMetrics().density);
    }
}
